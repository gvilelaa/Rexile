package dev.rexile.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rexile.BuildConfig
import dev.rexile.data.Settings
import dev.rexile.net.Advice
import dev.rexile.net.RELEASES
import dev.rexile.net.Release
import dev.rexile.net.Updates.Answer
import dev.rexile.net.Updates.Failure
import dev.rexile.net.Version
import dev.rexile.net.advise
import java.util.Date

/** What a check came to. [release] is only there to be recommended. */
internal class Verdict(val title: String, val text: String, val kind: Kind, val release: Release? = null) {
    enum class Kind { New, Fine, Trouble }
}

internal fun verdict(answer: Answer, installed: Version, previews: Boolean, clock: (Long) -> String): Verdict = when (answer) {
    is Answer.Listed -> when (val a = advise(installed, answer.releases, previews)) {
        is Advice.Update -> Verdict(
            "Version ${a.release.version} is available",
            "You have $installed." + if (a.release.preview) " This one is a preview and can have bugs. Going back to an older version means uninstalling, which removes your hosts and settings." else "",
            Verdict.Kind.New, a.release,
        )
        is Advice.Latest -> Verdict("You’re up to date", if (previews) "$installed is the latest version, previews included." else "$installed is the latest stable version.", Verdict.Kind.Fine)
        is Advice.Ahead -> Verdict(
            "You’re up to date",
            if (previews) "$installed is newer than the latest release, ${a.newest}." else "$installed is newer than the latest stable version, ${a.newest}." + if (installed.preview) " Turn on Include Previews to look for newer previews." else "",
            Verdict.Kind.Fine,
        )
        Advice.NoRelease -> Verdict(if (previews) "No releases yet" else "No stable release yet", "GitHub lists none for Rexile.", Verdict.Kind.Fine)
    }
    is Answer.Failed -> when (val why = answer.why) {
        Failure.Offline -> Verdict("Couldn’t reach GitHub", "Check the phone’s connection and try again.", Verdict.Kind.Trouble)
        Failure.Slow -> Verdict("GitHub took too long to answer", "Check the phone’s connection and try again.", Verdict.Kind.Trouble)
        is Failure.Limited -> Verdict("Too many checks from this network", "GitHub limits them for each network. Try again after ${clock(why.until)}.", Verdict.Kind.Trouble)
        is Failure.Refused -> Verdict("GitHub couldn’t list the releases", "It answered with error ${why.code}. Try again later.", Verdict.Kind.Trouble)
        Failure.Invalid -> Verdict("Couldn’t read GitHub’s answer", "Look for a newer version on the releases page.", Verdict.Kind.Trouble)
    }
}

@Composable
internal fun UpdatesGroup(c: Controller, s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val installed = remember { Version.of(BuildConfig.VERSION_NAME) } ?: return
    val state by c.graph.updates.state.collectAsStateWithLifecycle()
    val clock = remember(c) { { at: Long -> DateFormat.getTimeFormat(c.context).format(Date(at)) } }
    val answer = state.answer
    val found = remember(answer, s.updatePreviews) { answer?.let { verdict(it, installed, s.updatePreviews, clock) } }
    var reading by remember { mutableStateOf<Release?>(null) }
    Group("Updates", "Rexile checks only when you tap, and sends nothing about your hosts or settings. You download and install updates yourself.", fluid = true) {
        SettingRow(
            "Check for updates", if (state.checking) "Asking GitHub…" else if (answer != null) "${if (answer is Answer.Failed) "Tried" else "Checked"} at ${clock(answer.at)}" else "Gets the list of releases from GitHub", chevron = false,
            onClick = {
                if (!c.graph.updates.check()) {
                    val limit = (answer as? Answer.Failed)?.why as? Failure.Limited
                    c.say(if (limit != null) "GitHub takes no more checks until ${clock(limit.until)}." else "Rexile checked less than a minute ago.")
                }
            },
        ) {
            Box(Modifier.padding(start = 12.dp).size(19.dp)) {
                if (state.checking) Spinner(Modifier.matchParentSize(), rx.secondary, 2.dp) else SwapIcon(Glyphs.Refresh, rx.secondary, Modifier.matchParentSize())
            }
        }
        // Above the result, which it changes at once.
        RowDivider()
        ToggleRow("Include Previews", s.updatePreviews, "Also look for alphas, betas and release candidates") { v -> set { it.copy(updatePreviews = v) } }
        if (found != null) {
            RowDivider()
            Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                SettingRow(found.title, found.text, { ResultTile(found.kind) })
            }
            val release = found.release
            if (release != null) {
                if (release.notes.isNotEmpty()) {
                    RowDivider()
                    SettingRow("What’s new", onClick = { reading = release })
                }
                if (release.hasApk) {
                    RowDivider()
                    // Builds from source have a name or a key of their own, so the download can't replace them.
                    SettingRow("Download APK", if (BuildConfig.APPLICATION_ID == "dev.rexile") "Opens in your browser" else "Installs next to this development build", onClick = { c.visit(release.download) })
                }
                RowDivider()
                SettingRow("Release page", "Notes and checksums on GitHub", onClick = { c.visit(release.page) })
            } else if (found.kind == Verdict.Kind.Trouble) {
                RowDivider()
                SettingRow("Releases page", "All versions on GitHub", onClick = { c.visit(RELEASES) })
            }
        }
    }
    reading?.let { r ->
        RexSheet({ reading = null }, "What’s new", "Rexile ${r.version}") {
            Text(r.notes, Modifier.fillMaxWidth().padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ResultTile(kind: Verdict.Kind) {
    val icon: ImageVector = when (kind) {
        Verdict.Kind.New -> Glyphs.ArrowDown
        Verdict.Kind.Fine -> Glyphs.Check
        Verdict.Kind.Trouble -> Glyphs.TriangleAlert
    }
    IconTile(icon, tint = when (kind) {
        Verdict.Kind.New -> rx.accent
        Verdict.Kind.Fine -> rx.success
        Verdict.Kind.Trouble -> rx.warning
    })
}
