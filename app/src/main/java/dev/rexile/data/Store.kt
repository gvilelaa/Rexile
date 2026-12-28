package dev.rexile.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import dev.rexile.core.RexJson
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A value kept in memory and written to its own JSON file shortly after it changes. */
@OptIn(FlowPreview::class)
class JsonStore<T>(private val file: File, private val serializer: KSerializer<T>, default: T, scope: CoroutineScope) {
    private val atomic = AtomicFile(file)
    private val state = MutableStateFlow(load() ?: default)
    val flow: StateFlow<T> = state
    val value: T get() = state.value

    init {
        state.drop(1).debounce(150).onEach { save(it) }.launchIn(scope)
    }

    private fun load(): T? = try {
        if (file.exists()) RexJson.decodeFromString(serializer, atomic.readFully().decodeToString()) else null
    } catch (e: Exception) {
        // Keep a file we can't read, so that a bad update doesn't destroy someone's setup.
        file.copyTo(File(file.path + ".bad"), overwrite = true)
        null
    }

    private fun save(v: T) {
        val out = atomic.startWrite()
        try {
            out.write(RexJson.encodeToString(serializer, v).encodeToByteArray())
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
        }
    }

    fun update(f: (T) -> T) = state.update(f)
}

class AppStore(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(context.filesDir, "store").apply { mkdirs() }

    val hosts = JsonStore(File(dir, "hosts.json"), ListSerializer(Host.serializer()), emptyList(), scope)
    val settings = JsonStore(File(dir, "settings.json"), Settings.serializer(), Settings(), scope)
    val themes = JsonStore(File(dir, "themes.json"), ListSerializer(TermTheme.serializer()), emptyList(), scope)
    // Only SSH needs these, so most starts don't read them.
    val knownHosts by lazy { JsonStore(File(dir, "known_hosts.json"), MapSerializer(String.serializer(), String.serializer()), emptyMap(), scope) }
    private val sealed by lazy { JsonStore(File(dir, "secrets.json"), MapSerializer(String.serializer(), String.serializer()), emptyMap(), scope) }

    init {
        // Saved settings hold every value, so a changed default has to be applied to them once.
        settings.update { s ->
            var n = s
            if (n.defaults < 1) n = n.copy(autocorrect = true, barKeys = if (n.barKeys == Settings.firstBarKeys) Settings.defaultBarKeys else n.barKeys)
            if (n.defaults < 2) {
                // Whoever chose a theme by hand keeps it. The others go on with the one from their computer.
                val names = listOf(n.darkTheme to "Rexile Dark", n.lightTheme to "Rexile Light")
                n = n.copy(
                    improveContrast = true, followRex = names.all { (now, first) -> now == first || now.startsWith("Rex · ") },
                    darkTheme = Themes.renamed[n.darkTheme] ?: n.darkTheme, lightTheme = Themes.renamed[n.lightTheme] ?: n.lightTheme,
                )
            }
            // Whoever was here before the setup asked about more than alerts knows their way around.
            if (n.defaults < 3 && (n.onboardingComplete || hosts.value.isNotEmpty())) n = n.copy(onboardingComplete = true, setupFinished = true, tipsRead = Int.MAX_VALUE)
            n.copy(defaults = 3)
        }
    }

    /** The names under which a host's SSH servers are trusted, jump hosts included. */
    private fun sshNames(h: Host): List<String> = (h.addresses.filter { it.trim().startsWith("ssh://") } + h.ssh.jumps.filter { it.isNotBlank() }.map { "ssh://" + it.trim().removePrefix("ssh://") })
        .mapNotNull { runCatching { dev.rexile.net.Address.parseSsh(it.trim()) }.getOrNull() }.map { if (it.port == 22) it.host else "[${it.host}]:${it.port}" }

    val fontDir = File(context.filesDir, "fonts").apply { mkdirs() }

    fun secret(name: String): String? = sealed.value[name]?.let { runCatching { SecretBox.open(it) }.getOrNull() }
    fun setSecret(name: String, value: String?) = sealed.update {
        if (value.isNullOrEmpty()) it - name else it + (name to SecretBox.seal(value))
    }

    fun updateSettings(f: (Settings) -> Settings) = settings.update(f)
    fun putHost(h: Host) = hosts.update { list -> if (list.any { it.id == h.id }) list.map { if (it.id == h.id) h else it } else list + h }
    fun removeHost(id: String) {
        val gone = hosts.value.firstOrNull { it.id == id }
        hosts.update { l -> l.filterNot { it.id == id } }
        // Its trusted SSH keys go too, unless another host leads to the same computer.
        val kept = hosts.value.flatMap(::sshNames).toSet()
        gone?.let(::sshNames)?.filter { it !in kept }?.let { names -> if (names.isNotEmpty()) knownHosts.update { it - names.toSet() } }
        setSecret("ssh-password:$id", null)
        setSecret("proxy-password:$id", null)
    }
}

/** Encrypts secrets with a key that never leaves the Android Keystore. */
object SecretBox {
    private const val ALIAS = "rexile.secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    fun seal(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.encodeToByteArray()), Base64.NO_WRAP)
    }

    fun open(s: String): String {
        val raw = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
        return c.doFinal(raw, 12, raw.size - 12).decodeToString()
    }
}
