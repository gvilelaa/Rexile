package dev.rexile.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import dev.rexile.core.RexJson
import dev.rexile.net.SshLink
import dev.rexile.term.TermTheme
import dev.rexile.term.Themes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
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
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
class JsonStore<T>(private val file: File, default: T, scope: CoroutineScope, codec: () -> KSerializer<T>) {
    private val atomic = AtomicFile(file)
    // Don't initialize a whole tree of generated serializers until there is a file or an edit.
    private val serializer by lazy(codec)
    private var needsBackup = false
    private val state = MutableStateFlow(load() ?: default)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    val flow: StateFlow<T> = state
    val value: T get() = state.value

    // Queue even an update made before the IO dispatcher first runs (migrations and first secrets).
    // Continuous edits still reach disk, and a failed startWrite mustn't kill the writer.
    private val writer = scope.launch(start = CoroutineStart.LAZY) {
        for (change in changes) {
            // Wait out a burst of keystrokes or slider movement. A continuous edit
            // still gets a checkpoint once a second, even without a quiet interval.
            withTimeoutOrNull(1_000) {
                while (true) withTimeoutOrNull(150) { changes.receive() } ?: break
            }
            if (!save(value)) {
                delay(2_000)
                changes.tryReceive()
                if (!save(value)) android.util.Log.w("Rexile", "Couldn’t save ${file.name}. Will retry on the next edit.")
            }
        }
    }

    private fun load(): T? = try {
        // API 29 can leave only the .bak after an interrupted write. openRead restores it.
        if (file.exists() || File(file.path + ".bak").exists()) {
            atomic.openRead().use { RexJson.decodeFromStream(serializer, it) }
        } else null
    } catch (e: Exception) {
        // If storage is full, preserve the original in place until the backup succeeds.
        needsBackup = !backup()
        null
    }

    private fun backup() = runCatching { file.copyTo(File(file.path + ".bad"), overwrite = true) }.isSuccess

    private fun save(v: T): Boolean {
        if (needsBackup && !backup()) return false
        needsBackup = false
        return try {
            val out = atomic.startWrite()
            try {
                RexJson.encodeToStream(serializer, v, out)
                atomic.finishWrite(out)
                true
            } catch (e: Exception) {
                atomic.failWrite(out)
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    fun update(f: (T) -> T) {
        val old = state.getAndUpdate(f)
        if (old !== value) {
            changes.trySend(Unit)
            writer.start()
        }
    }
}

private const val CURRENT_DEFAULTS = 3

class AppStore(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(context.filesDir, "store").apply { mkdirs() }

    val hosts = JsonStore(File(dir, "hosts.json"), emptyList<Host>(), scope) { ListSerializer(Host.serializer()) }
    // An empty install already has today's defaults. A legacy host without settings still migrates.
    val settings = JsonStore(File(dir, "settings.json"), Settings(defaults = if (hosts.value.isEmpty()) CURRENT_DEFAULTS else 0), scope) { Settings.serializer() }
    val themes = JsonStore(File(dir, "themes.json"), emptyList<TermTheme>(), scope) { ListSerializer(TermTheme.serializer()) }
    // Only SSH needs these, so most starts don't read them.
    val knownHosts by lazy { strings("known_hosts.json") }
    private val sealed by lazy { strings("secrets.json") }
    private val keyList by lazy { JsonStore(File(dir, "ssh_keys.json"), emptyList<SshKey>(), scope) { ListSerializer(SshKey.serializer()) } }
    private fun strings(name: String) = JsonStore(File(dir, name), emptyMap<String, String>(), scope) {
        MapSerializer(String.serializer(), String.serializer())
    }

    init {
        // Saved settings hold every value, so a changed default has to be applied to them once.
        settings.update { s ->
            if (s.defaults >= CURRENT_DEFAULTS) return@update s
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
            n.copy(defaults = CURRENT_DEFAULTS)
        }
    }

    /** The names under which a host's SSH servers are trusted, jump hosts included. */
    private fun sshNames(h: Host): List<String> = (h.addresses.filter { it.trim().startsWith("ssh://") } + h.ssh.jumps.filter { it.isNotBlank() }.map { "ssh://" + it.trim().removePrefix("ssh://") })
        .mapNotNull { runCatching { dev.rexile.net.Address.parseSsh(it.trim(), anySocket = true) }.getOrNull() }.map { if (it.port == 22) it.host else "[${it.host}]:${it.port}" }

    val fontDir by lazy { File(context.filesDir, "fonts").apply { mkdirs() } }

    fun secret(name: String): String? = sealed.value[name]?.let { runCatching { SecretBox.open(it) }.getOrNull() }
    fun setSecret(name: String, value: String?) = sealed.update {
        if (value.isNullOrEmpty()) it - name else it + (name to SecretBox.seal(value))
    }

    // ---- SSH keys ----

    /** The imported keys, for showing. [readKeys] completes it. Signing in never depends on it, only on the secrets. */
    val sshKeys: StateFlow<List<SshKey>> get() = keyList.flow

    private fun secretOf(id: String) = if (id == FIRST_KEY) "ssh-key" else "ssh-key:$id"
    private fun passphraseOf(id: String) = if (id == FIRST_KEY) "ssh-passphrase" else "ssh-passphrase:$id"
    private var firstRead = false

    fun hasKey(id: String) = secretOf(id) in sealed.value || keyList.value.any { it.id == id }

    /** The private half of an imported key and its passphrase, or null if it's not here or this device can't open it. */
    fun privateKey(id: String): Pair<String, String?>? {
        val pem = secret(secretOf(id)) ?: return null
        val passphrase = secret(passphraseOf(id))
        return if (passphrase == null && passphraseOf(id) in sealed.value) null else pem to passphrase
    }

    /** What [ssh] offers, in the order that its settings show. Servers allow few tries, so the order counts. */
    fun keysFor(ssh: SshOptions): List<String> {
        val order = listOf(DEVICE_KEY) + keyList.value.map { it.id }
        return ssh.identities.distinct().sortedBy { id -> order.indexOf(id).let { if (it < 0) order.size else it } }
    }

    /**
     * Lists every private key that's here and isn't listed: the one from before there was a list, and any whose entry
     * was lost. It only ever adds, so it can stop anywhere and run again. Returns the ids that this device can't open.
     */
    @Synchronized
    fun readKeys(): Set<String> {
        for (id in sealed.value.keys.mapNotNull { if (it == "ssh-key") FIRST_KEY else it.substringAfter("ssh-key:", "").ifEmpty { null } }) {
            val known = keyList.value.firstOrNull { it.id == id }
            // An older version could have put another key in the first one's place.
            if (known != null && known.publicKey.isNotEmpty() && (id != FIRST_KEY || firstRead)) continue
            val line = privateKey(id)?.let { (pem, passphrase) -> runCatching { SshLink.inspectKey(pem, passphrase) }.getOrNull() }
            if (known == null) keyList.update { it + SshKey(id, freeLabel(), line.orEmpty()) }
            else if (line != null && line != known.publicKey) keyList.update { l -> l.map { if (it.id == id) it.copy(publicKey = line) else it } }
            if (id == FIRST_KEY && line != null) firstRead = true
        }
        return keyList.value.map { it.id }.filterTo(HashSet()) { privateKey(it) == null }
    }

    private fun freeLabel() = generateSequence(1) { it + 1 }.map { if (it == 1) "Imported key" else "Imported key $it" }.first { l -> keyList.value.none { it.label == l } }

    /** Throws with a readable reason, and then nothing has changed. */
    @Synchronized
    fun importKey(label: String, pem: String, passphrase: String): SshKey {
        readKeys()
        val line = SshLink.inspectKey(pem, passphrase)
        val known = keyList.value.firstOrNull { it.publicKey == line }
        require(known == null || privateKey(known.id) == null) { "You already have this key. It’s called “${known?.label}”." }
        // One that can't be opened any more gets its private half back, and its hosts go on with it.
        val key = known ?: SshKey(label = label.trim().ifEmpty { freeLabel() }, publicKey = line)
        val text = pem.trim() + "\n"
        val added = try {
            listOf(secretOf(key.id) to text, passphraseOf(key.id) to passphrase).filter { it.second.isNotEmpty() }.associate { (name, value) ->
                name to SecretBox.seal(value).also { check(SecretBox.open(it) == value) }
            }
        } catch (e: Exception) {
            throw IllegalStateException("This device couldn’t encrypt the key, so it wasn’t imported.", e)
        }
        sealed.update { it - passphraseOf(key.id) + added }
        if (known == null) keyList.update { it + key }
        return key
    }

    fun renameKey(id: String, label: String) = keyList.update { l -> l.map { if (it.id == id) it.copy(label = label.trim().ifEmpty { it.label }) else it } }

    /** Forgets a key, and every host stops offering it. The private half goes first, so whatever is left can't sign in. */
    @Synchronized
    fun removeKey(id: String) {
        sealed.update { it - secretOf(id) - passphraseOf(id) }
        hosts.update { l -> l.map { h -> if (id in h.ssh.identities) h.copy(ssh = h.ssh.signingWith(h.ssh.identities - id)) else h } }
        keyList.update { l -> l.filterNot { it.id == id } }
    }

    fun updateSettings(f: (Settings) -> Settings) = settings.update(f)
    fun putHost(h: Host) = hosts.update { list ->
        if (list.any { it.id == h.id }) list.map { if (it.id == h.id) h else it }
        // A new host only gets an imported key if someone chooses it.
        else list + if (h.ssh.keys == null) h.copy(ssh = h.ssh.signingWith(h.ssh.identities - FIRST_KEY)) else h
    }
    fun removeHost(id: String) {
        val gone = hosts.value.firstOrNull { it.id == id }
        hosts.update { l -> l.filterNot { it.id == id } }
        updateSettings { s -> s.copy(pinnedTabs = s.pinnedTabs.filterNot { it.startsWith("$id/") }, steadyPanes = s.steadyPanes.filterNot { it.startsWith("$id/") }, rexLooked = s.rexLooked - id) }
        // Its trusted SSH keys go too, unless another host leads to the same computer.
        val kept = hosts.value.flatMap(::sshNames).toSet()
        gone?.let(::sshNames)?.filter { it !in kept }?.let { names -> if (names.isNotEmpty()) knownHosts.update { it - names.toSet() } }
        setSecret("ssh-password:$id", null)
        setSecret("proxy-password:$id", null)
    }
}

/** The hosts that sign in over SSH with a key. */
fun List<Host>.using(key: String) = filter { h -> key in h.ssh.identities && h.addresses.any { it.trim().startsWith("ssh://") } }

/** Encrypts secrets with a key that never leaves the Android Keystore. */
object SecretBox {
    private const val ALIAS = "rexile.secrets"

    @Synchronized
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
