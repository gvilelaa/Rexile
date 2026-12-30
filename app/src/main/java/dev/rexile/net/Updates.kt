package dev.rexile.net

import android.os.SystemClock
import dev.rexile.core.RexJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** A version as docs/releasing.md names them, in the order in which they come out. */
data class Version(val major: Int, val minor: Int, val patch: Int, val stage: Stage = Stage.Stable, val number: Int = 0) : Comparable<Version> {
    enum class Stage { Alpha, Beta, Rc, Stable }

    val preview get() = stage != Stage.Stable

    override fun compareTo(other: Version) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.stage }, { it.number })
    override fun toString() = "$major.$minor.$patch" + if (preview) "-${stage.name.lowercase()}.$number" else ""

    companion object {
        private const val N = "(0|[1-9][0-9]{0,3})"
        private val shape = Regex("$N\\.$N\\.$N(?:-(alpha|beta|rc)\\.$N)?")

        /** Null for anything else. The result goes into addresses, so there's no leeway. */
        fun of(name: String): Version? {
            val (major, minor, patch, stage, number) = shape.matchEntire(name)?.destructured ?: return null
            return Version(major.toInt(), minor.toInt(), patch.toInt(), Stage.entries.firstOrNull { it.name.lowercase() == stage } ?: Stage.Stable, number.toIntOrNull() ?: 0)
        }
    }
}

/** Its addresses are made from the version. The ones in GitHub's answer are never opened. */
data class Release(val version: Version, val preview: Boolean, val notes: String, val hasApk: Boolean) {
    val page get() = "$RELEASES/tag/v$version"
    val apk get() = apkOf(version)
    val download get() = "$RELEASES/download/v$version/$apk"
}

const val RELEASES = "https://github.com/gvilelaa/Rexile/releases"
private fun apkOf(v: Version) = "rexile-$v-arm64-v8a.apk"

sealed interface Advice {
    data class Update(val release: Release) : Advice
    data class Latest(val version: Version) : Advice

    /** What's installed is ahead of everything in the channel, such as a candidate for someone who wants only stable versions. */
    data class Ahead(val newest: Version) : Advice
    data object NoRelease : Advice
}

/** Android can't install an older version over a newer one, so what's behind [installed] is never an update. */
fun advise(installed: Version, releases: List<Release>, previews: Boolean): Advice {
    val newest = releases.filter { previews || !it.preview }.maxByOrNull { it.version } ?: return Advice.NoRelease
    return when {
        newest.version > installed -> Advice.Update(newest)
        newest.version < installed -> Advice.Ahead(newest.version)
        else -> Advice.Latest(installed)
    }
}

/**
 * Asks GitHub for the list of releases when someone taps, and never by itself. Both channels ask the same question, and
 * the answer stays in memory. It's the one connection to something that the person didn't add, so docs/privacy.md
 * lists all that the request carries.
 */
class Updates(
    private val scope: CoroutineScope, private val source: HttpUrl = "https://api.github.com/repos/gvilelaa/Rexile/releases?per_page=30".toHttpUrl(),
    private val timeoutMs: Long = 20_000, private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    sealed interface Answer {
        /** On the phone's clock, to show. */
        val at: Long

        data class Listed(val releases: List<Release>, override val at: Long) : Answer
        data class Failed(val why: Failure, override val at: Long) : Answer
    }

    sealed interface Failure {
        data object Offline : Failure
        data object Slow : Failure
        data class Limited(val until: Long) : Failure
        data class Refused(val code: Int) : Failure
        data object Invalid : Failure
    }

    data class State(val checking: Boolean = false, val answer: Answer? = null)

    private val current = MutableStateFlow(State())
    val state: StateFlow<State> = current

    /** Until when asking again would be useless, on the clock of [now]. */
    @Volatile private var quietUntil = Long.MIN_VALUE

    // The connection closes after the answer, since the next check may be months away.
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
    }

    /** Returns false when the last answer still stands and nothing was sent. */
    fun check(): Boolean {
        if (current.value.checking) return true
        if (now() < quietUntil) return false
        current.update { it.copy(checking = true) }
        scope.launch(Dispatchers.IO) {
            val answer = try {
                ask()
            } catch (_: InterruptedIOException) {
                failed(Failure.Slow)
            } catch (_: IOException) {
                failed(Failure.Offline)
            }
            current.value = State(answer = answer)
        }
        return true
    }

    private fun failed(why: Failure) = Answer.Failed(why, System.currentTimeMillis())

    private fun ask(): Answer {
        var url = source
        repeat(3) {
            // No version, token, cookie or ETag, which would tell one phone's checks from another's.
            val request = Request.Builder().url(url).header("User-Agent", "Rexile")
                .header("Accept", "application/vnd.github+json").header("X-GitHub-Api-Version", "2022-11-28").build()
            http.newCall(request).execute().use { r ->
                if (!r.isRedirect) return read(r)
                // GitHub redirects within its API after a rename. Anywhere else isn't the official channel.
                val next = r.header("Location")?.let(url::resolve)
                if (next == null || next.scheme != source.scheme || next.host != source.host || next.port != source.port) return failed(Failure.Invalid)
                url = next
            }
        }
        return failed(Failure.Invalid)
    }

    private fun read(r: Response): Answer {
        val limited = r.code == 429 || r.code == 403 && (r.header("X-RateLimit-Remaining") == "0" || r.header("Retry-After") != null)
        if (limited) {
            // Counted from GitHub's own clock, because the phone's can be wrong.
            val sent = (r.headers.getDate("Date")?.time ?: System.currentTimeMillis()) / 1000
            val wait = (r.header("Retry-After")?.toLongOrNull() ?: r.header("X-RateLimit-Reset")?.toLongOrNull()?.minus(sent) ?: 60).coerceIn(60, 3_600) * 1000
            quietUntil = now() + wait
            return failed(Failure.Limited(System.currentTimeMillis() + wait))
        }
        if (r.code != 200) return failed(Failure.Refused(r.code))
        val source = r.body.source()
        // Counts what's unpacked, so a small compressed answer can't fill the memory either.
        if (source.request(MAX_BYTES + 1)) return failed(Failure.Invalid)
        val releases = parseReleases(source.readUtf8()) ?: return failed(Failure.Invalid)
        // GitHub lets caches keep its answer for a minute, so asking sooner brings the same one.
        quietUntil = now() + 60_000
        return Answer.Listed(releases, System.currentTimeMillis())
    }

    private companion object {
        const val MAX_BYTES = 1L shl 20
    }
}

@Serializable
private class ReleaseJson(
    @SerialName("tag_name") val tag: String, val draft: Boolean = false, val prerelease: Boolean = false, val body: String? = null, val assets: List<AssetJson> = emptyList(),
)

@Serializable
private class AssetJson(val name: String = "", val state: String = "")

/** Leaves out releases it can't read. Null if that's all of them, or if [json] is something else. */
internal fun parseReleases(json: String): List<Release>? {
    val list = runCatching { RexJson.parseToJsonElement(json) }.getOrNull() as? JsonArray ?: return null
    val releases = list.mapNotNull { e ->
        val r = runCatching { RexJson.decodeFromJsonElement(ReleaseJson.serializer(), e) }.getOrNull() ?: return@mapNotNull null
        val version = r.tag.takeIf { it.startsWith("v") }?.let { Version.of(it.drop(1)) }
        if (version == null || r.draft) null
        else Release(version, r.prerelease || version.preview, plainNotes(r.body.orEmpty()), r.assets.any { it.name == apkOf(version) && it.state == "uploaded" })
    }
    return releases.takeIf { it.isNotEmpty() || list.isEmpty() }
}

private const val MAX_NOTES = 20_000
private val link = Regex("!?\\[([^\\]\\n]{0,300})\\]\\([^)\\n]{0,1000}\\)")
private val heading = Regex("^#{1,6} +", RegexOption.MULTILINE)
private val bullet = Regex("^( *)[-*] ", RegexOption.MULTILINE)

/** Markdown as text to read. Nothing in it can become a link, a picture or a style. */
internal fun plainNotes(markdown: String): String {
    val short = if (markdown.length > MAX_NOTES) markdown.take(MAX_NOTES) + "…" else markdown
    // Hidden characters can reverse the text around them. The joiner holds emoji together.
    return short.filter { it == '\n' || it == '\u200D' || it.category != CharCategory.CONTROL && it.category != CharCategory.FORMAT }
        .replace(link, "$1").replace(heading, "").replace(bullet, "$1• ").replace("**", "").replace("`", "").trim()
}
