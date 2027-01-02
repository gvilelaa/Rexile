package dev.rexile.net

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.jcraft.jsch.*
import dev.rexile.data.AppStore
import dev.rexile.data.DEVICE_KEY
import dev.rexile.data.Host
import dev.rexile.data.ProxyKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.atomic.AtomicReference

/** A question about an SSH server that a person has to answer before connecting. */
class HostKeyPrompt(val host: String, val algorithm: String, val fingerprint: String) {
    val answer = CompletableDeferred<Boolean>()
}

/** What a server says while someone signs in, such as a link to approve the login. */
class SshMessage(val host: String, val text: String)

/** Answers that a server asks for while someone signs in, such as a one-time code. Each field says whether to show what's typed. */
class SshQuestion(val host: String, val text: String, val fields: List<Pair<String, Boolean>>) {
    val answer = CompletableDeferred<List<String>?>()
}

/** The server or the person said no. Trying again would only ask, or be refused, again. */
class SignInRefused(message: String, cause: Throwable) : IOException(message, cause)

/** Questions for the person. [someoneThere] says whether the app is on screen, without which no server is ever started. */
class SshPrompts(someoneThere: () -> Boolean = { false }) {
    val starts = RexStarts(someoneThere = someoneThere)
    val message = MutableStateFlow<SshMessage?>(null)
    val questions = MutableStateFlow<List<SshQuestion>>(emptyList())

    fun dismiss(m: SshMessage?) = message.update { if (it === m) null else it }

    /** Blocks until someone answers. Null if nobody does. */
    fun ask(q: SshQuestion): List<String>? {
        questions.update { it + q }
        try {
            return runBlocking { withTimeoutOrNull(ANSWER_MS) { q.answer.await() } }
        } finally {
            questions.update { it - q }
        }
    }

    companion object {
        const val ANSWER_MS = 180_000L
    }

    private val queue = MutableStateFlow<List<HostKeyPrompt>>(emptyList())
    val pending: StateFlow<List<HostKeyPrompt>> = queue

    fun ask(p: HostKeyPrompt): Boolean {
        queue.update { it + p }
        try {
            return runBlocking { withTimeoutOrNull(120_000) { p.answer.await() } } ?: false
        } finally {
            queue.update { it - p }
        }
    }
}

private class Wire {
    val bytes = ByteArrayOutputStream()
    private val out = DataOutputStream(bytes)
    fun string(b: ByteArray) = apply { out.writeInt(b.size); out.write(b) }
    fun string(s: String) = string(s.encodeToByteArray())
}

/** An ECDSA key that lives in the Android Keystore, in secure hardware where there is some. */
object DeviceKey {
    private const val ALIAS = "rexile.ssh"
    enum class Curve(val bits: Int, val digest: String) {
        P256(256, KeyProperties.DIGEST_SHA256),
        P384(384, KeyProperties.DIGEST_SHA384);

        val nameOnWire get() = "nistp$bits"
        val algorithm get() = "ecdsa-sha2-$nameOnWire"
    }

    private fun publicKey() = store().getCertificate(ALIAS).publicKey as ECPublicKey
    private fun curve(key: ECPublicKey) = Curve.entries.single { it.bits == key.params.curve.field.fieldSize }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    fun exists() = store().containsAlias(ALIAS)
    fun delete() = store().deleteEntry(ALIAS)

    @Synchronized
    fun create(curve: Curve = Curve.P256) {
        check(!exists()) { "This device already has an SSH key." }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp${curve.bits}r1"))
                    .setDigests(curve.digest)
                    .build(),
            )
            generateKeyPair()
        }
    }

    private fun publicBlob(key: ECPublicKey): ByteArray {
        val w = key.w
        val curve = curve(key)
        val n = curve.bits / 8
        fun fixed(b: BigInteger) = b.toByteArray().let { if (it.size > n) it.copyOfRange(it.size - n, it.size) else ByteArray(n - it.size) + it }
        return Wire().string(curve.algorithm).string(curve.nameOnWire).string(byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)).bytes.toByteArray()
    }

    fun publicLine(): String {
        val key = publicKey()
        return "${curve(key).algorithm} ${Base64.encodeToString(publicBlob(key), Base64.NO_WRAP)} rexile"
    }

    val identity get() = object : Identity {
        private val key = publicKey()
        private val curve = curve(key)
        override fun setPassphrase(passphrase: ByteArray?) = true
        override fun getPublicKeyBlob() = publicBlob(key)
        override fun getAlgName() = curve.algorithm
        override fun getName() = "rexile-device-key"
        override fun isEncrypted() = false
        override fun clear() {}
        override fun getSignature(data: ByteArray): ByteArray {
            val der = Signature.getInstance("SHA${curve.bits}withECDSA").run {
                initSign(store().getKey(ALIAS, null) as PrivateKey)
                update(data)
                sign()
            }
            val (r, s) = derInts(der)
            return Wire().string(curve.algorithm).string(Wire().string(r).string(s).bytes.toByteArray()).bytes.toByteArray()
        }
    }

    /** Splits a DER ECDSA signature into its two integers, which are already in mpint form. */
    internal fun derInts(der: ByteArray): Pair<ByteArray, ByteArray> {
        var i = if (der[1].toInt() and 0x80 != 0) 3 else 2
        fun next(): ByteArray {
            require(der[i] == 2.toByte())
            val n = der[i + 1].toInt()
            return der.copyOfRange(i + 2, i + 2 + n).also { i += 2 + n }
        }
        return next() to next()
    }
}

/** An SSH login to one host, through any jump hosts, used to reach the server's Unix socket. */
class SshLink(private val host: Host, private val address: Address.Ssh, private val store: AppStore, private val prompts: SshPrompts, private val socks: SocksEndpoint?) {
    /** Replaced and never changed, because OkHttp's threads read it while another one closes the login. */
    @Volatile private var sessions = emptyList<Session>()
    @Volatile private var socketPath: String? = address.socket
    private val trip = RoundTrip()

    /** The channel that showed that a typed path works, which the first connection then takes. */
    private val first = AtomicReference<StreamSocketFactory.Streams?>()

    private val main: Session get() = sessions.lastOrNull()?.takeIf { it.isConnected } ?: throw IOException(DROPPED)

    /** What the server gets to see, and whether one of the host's keys couldn't be used here. */
    private val offered = ArrayList<String>()
    @Volatile private var shut = false

    /** Blocks. Call it off the main thread. */
    fun connect() {
        val jsch = JSch()
        jsch.hostKeyRepository = Trust()
        val loss = Loss()
        jsch.setInstanceLogger(loss)
        offerKeys(jsch)
        var waited = false
        val hops = host.ssh.jumps.filter { it.isNotBlank() }.map { Address.parseSsh("ssh://" + it.trim().removePrefix("ssh://")) } + address
        try {
            for ((i, hop) in hops.withIndex()) {
                val user = hop.user ?: address.user ?: throw IOException("Add a user name to the address, as in ssh://you@${hop.host}.")
                val s = if (i == 0) {
                    jsch.getSession(user, hop.host, hop.port).also { applyProxy(it, hop.host) }
                } else {
                    // Reach the next hop over a channel of the previous login. A local port forward would let any app on the phone in.
                    jsch.getSession(user, hop.host, hop.port).apply { setProxy(Through(sessions.last())) }
                }
                // The saved password is the final server's. A jump host may be run by someone else, so it never gets it.
                val password = if (i == hops.lastIndex) store.secret("ssh-password:${host.id}") else null
                password?.let(s::setPassword)
                s.setConfig("StrictHostKeyChecking", "yes")
                s.setConfig("PreferredAuthentications", "publickey,password,keyboard-interactive")
                s.setConfig("enable_server_sig_algs", "yes")
                // Rex never compresses terminal output, which shrinks to a fraction. On the way out only typing goes by.
                s.setConfig("compression.s2c", "zlib@openssh.com,zlib,none")
                s.setConfig("compression.c2s", "none")
                val answers = Answers(hop.host, password, s, askPassword = i != hops.lastIndex)
                s.userInfo = answers
                loss.cause = null
                s.serverAliveInterval = 30_000
                s.serverAliveCountMax = 3
                try {
                    s.connect(15_000)
                } finally {
                    waited = answers.waited
                    prompts.dismiss(answers.said)
                }
                // The hub notices a dead server by itself, so once signed in this keepalive is only a rare second opinion.
                // It goes by the same clock as the longer wait for a person, which ends with the login.
                s.serverAliveInterval = 300_000
                s.timeout = s.serverAliveInterval
                sessions += s
            }
        } catch (e: JSchException) {
            close()
            generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is TailnetBlocked }?.let { throw it }
            val m = e.message.orEmpty()
            val lost = loss.cause
            if (("Auth fail" in m || "Auth cancel" in m) && lost != null) {
                // JSch calls this a refusal too, but the server never got to say so. Trying again can work,
                // unless it takes a person who wasn't there.
                throw if (waited) SignInRefused("The sign-in didn’t finish in time.", lost)
                else IOException(if (lost is SocketTimeoutException) "The server took too long to answer." else "The connection closed during the sign-in.", lost)
            }
            val refused = "Auth fail" in m || "Auth cancel" in m || TOO_MANY in m || "HostKey" in m || "changed" in m && "host key" in m.lowercase()
            throw if (refused) SignInRefused(explain(e), e) else IOException(explain(e), e)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /** Only the keys chosen for this host. One that can't be used here is left out, so that it doesn't stop the others. */
    private fun offerKeys(jsch: JSch) {
        for (id in store.keysFor(host.ssh)) try {
            if (id == DEVICE_KEY) {
                if (!DeviceKey.exists()) continue
                val key = DeviceKey.identity
                jsch.addIdentity(object : Identity by key {
                    // JSch goes on to the next key after null, and gives up on all of them after an exception.
                    override fun getSignature(data: ByteArray): ByteArray? = runCatching { key.getSignature(data) }.onFailure { shut = true }.getOrNull()
                }, null)
            } else {
                val key = store.privateKey(id)
                if (key == null) {
                    if (store.hasKey(id)) shut = true
                    continue
                }
                val (pem, passphrase) = key
                jsch.addIdentity(id, pem.encodeToByteArray(), null, passphrase?.encodeToByteArray())
            }
            offered += id
        } catch (e: Exception) {
            shut = true
        }
    }

    private fun applyProxy(s: Session, target: String) {
        val o = host.ssh
        val at = o.proxyAddress
        when {
            o.proxy != ProxyKind.None && at.isNotBlank() -> {
                val h = at.substringBeforeLast(':')
                val password = store.secret("proxy-password:${host.id}").orEmpty()
                s.setProxy(
                    if (o.proxy == ProxyKind.Socks5) {
                        ProxySOCKS5(h, at.substringAfterLast(':', "1080").toIntOrNull() ?: 1080).apply { if (o.proxyUser.isNotEmpty()) setUserPasswd(o.proxyUser, password) }
                    } else {
                        ProxyHTTP(h, at.substringAfterLast(':', "8080").toIntOrNull() ?: 8080).apply { if (o.proxyUser.isNotEmpty()) setUserPasswd(o.proxyUser, password) }
                    },
                )
            }
            socks != null && Address.isTailnet(target) -> s.setSocketFactory(object : SocketFactory {
                override fun createSocket(h: String, p: Int): Socket =
                    SocksSocketFactory(socks).createSocket().apply { connect(InetSocketAddress.createUnresolved(h, p), 15_000) }
                override fun getInputStream(s: Socket) = s.getInputStream()
                override fun getOutputStream(s: Socket) = s.getOutputStream()
            })
        }
    }

    private fun explain(e: JSchException): String {
        val m = e.message.orEmpty()
        return when {
            "timeout" in m.lowercase() -> "The server took too long to answer."
            TOO_MANY in m -> "The server refused the sign-in after too many tries. Choose fewer keys for this host."
            "Auth fail" in m || "Auth cancel" in m -> "The server refused the sign-in. " + when {
                shut -> "Rexile couldn’t open one of this host’s keys, so check them in Settings > Remote Hosts > SSH Keys."
                offered.isEmpty() -> "Choose a key for this host, or set a password."
                offered == listOf(DEVICE_KEY) -> "Add this device’s public key to authorized_keys there, or set a password."
                else -> "Check which keys this host uses, or set a password."
            }
            "HostKey has been changed" in m || "changed" in m && "host key" in m.lowercase() ->
                "The server’s host key changed. If you expected that, remove the old key in Settings > Remote Hosts > SSH Keys."
            "UnknownHostKey" in m || "reject HostKey" in m -> "You didn’t trust the server’s host key."
            else -> m.substringAfterLast("Exception: ").ifEmpty { "The SSH connection failed." }
        }
    }

    /**
     * Gets as far as the Rex socket, which can mean asking someone whether to start the server. A path in the address is
     * the only one that's used. [mayStart] is false for a mere test. Call it off the main thread.
     */
    suspend fun findRex(mayStart: Boolean) {
        val server = serverOf(address, host)
        val typed = address.socket
        val looked = if (typed == null) look() ?: throw IOException(if (connected) UNCLEAR else DROPPED) else try {
            first.set(channel(typed, 15_000))
            return prompts.starts.runs(server)
        } catch (e: NotOpened) {
            // Only now is there a reason to ask what's wrong. Not every login has a shell to ask.
            runCatching { look(typed) }.getOrNull() ?: throw if (connected) e else IOException(DROPPED)
        }
        var state = looked.state
        if (state is RexState.Running) prompts.starts.runs(server)
        if (typed != null) explain(typed, looked)?.let { throw IOException(it) }
        if (state is RexState.Stopped) {
            if (!mayStart) throw IOException("Signed in, but Rex isn’t running there. Rexile can start it when it connects.")
            state = prompts.starts.start(
                server, state, host.name.ifEmpty { address.host }, "${address.user}@${address.host}", saved()?.startServer == true,
                { store.hosts.update { l -> l.map { if (it.id == host.id) it.copy(startServer = true) else it } } }, login,
            )
        }
        socketPath = when (state) {
            is RexState.Running -> typed ?: state.socket
            is RexState.Stopped -> throw IOException(RexStarts.STOPPED)
            is RexState.Reserved -> throw IOException("Rex isn’t running at ${state.socket}, and that server is set up to be started by hand. Start it there, then try again.")
            is RexState.Denied -> throw IOException("Signed in, but that user isn’t allowed to ${if (state.program) "run" else "open"} ${state.path}. Check which user runs Rex there.")
            RexState.Missing -> throw IOException("Signed in, but Rex isn’t installed for that user. If it is, add the socket’s path to the address.")
            is RexState.Unclear -> throw IOException(if (state.said.isEmpty()) UNCLEAR else "Signed in, but Rex didn’t say where its socket is. It said: ${state.said}")
        }
    }

    private val connected get() = sessions.lastOrNull()?.isConnected == true
    private fun saved() = store.hosts.value.firstOrNull { it.id == host.id }

    private fun look(typed: String? = null) = main.let { session -> lookForRex(typed = typed) { session.openChannel("exec") } }

    private val login = object : RexLogin {
        override suspend fun look() = runInterruptible { this@SshLink.look() ?: throw IOException(DROPPED) }.state
        override suspend fun start(limitMs: Long) = runInterruptible { main.let { session -> startRex(limitMs) { session.openChannel("exec") } } }
    }

    /** What's wrong with a path that someone typed, or null if starting the server would make it right. */
    private fun explain(typed: String, looked: Look): String? {
        val state = looked.state
        return when {
            looked.typed == PathState.Denied -> "Signed in, but that user isn’t allowed to open $typed. Check the socket’s path and which user runs Rex there."
            looked.typed == PathState.Other -> "Signed in, but $typed isn’t a socket. Check the path in the address."
            state is RexState.Running && state.socket != typed -> "Signed in, but there’s no server at $typed. Rex runs at ${state.socket}, so change the path in the address."
            state is RexState.Stopped && state.socket == typed -> null
            looked.typed == PathState.Nothing -> "Signed in, but there’s no socket at $typed. Check the path in the address, and that the server runs there."
            else -> notOpened(typed)
        }
    }

    fun openSocket(timeoutMs: Int): StreamSocketFactory.Streams =
        first.getAndSet(null) ?: channel(socketPath ?: throw IOException(DROPPED), timeoutMs)

    private fun channel(path: String, timeoutMs: Int): StreamSocketFactory.Streams {
        val session = main
        var input: ChannelInput? = null
        var channel: Channel? = null
        val release: () -> Unit = {
            input?.close()
            channel?.disconnect()
        }
        try {
            // JSch has no channel to give while the session shuts down.
            val ch = session.openChannel("direct-streamlocal@openssh.com") as? ChannelDirectStreamLocal ?: throw IOException(DROPPED)
            channel = ch
            ch.setSocketPath(path)
            val incoming = ChannelInput(ch, trip)
            input = incoming
            val output = ch.outputStream
            incoming.connect(timeoutMs)
            // JSch swallows a network error here and returns as if the channel had opened.
            if (!ch.isConnected) throw IOException(DROPPED)
            return StreamSocketFactory.Streams(incoming.stream, output, release)
        } catch (e: Exception) {
            release()
            throw e as? IOException ?: NotOpened(path, e)
        }
    }

    private class NotOpened(path: String, cause: Throwable) : IOException(notOpened(path), cause)

    /** Carries a login to the next hop inside a direct-tcpip channel of [via], so that nothing listens on the phone for it. */
    private class Through(private val via: Session) : Proxy {
        @Volatile private var input: ChannelInput? = null
        @Volatile private var channel: Channel? = null
        private var output: OutputStream? = null

        // JSch only sets the read timeout through this, which keeps its keepalives and sign-in timeout working.
        private val socket = object : Socket() {
            private var timeout = 0
            override fun setSoTimeout(t: Int) {
                timeout = t
                input?.readTimeout(t)
            }
            override fun getSoTimeout() = timeout
            override fun setTcpNoDelay(on: Boolean) {}
            override fun close() = this@Through.close()
        }

        override fun connect(factory: SocketFactory?, host: String, port: Int, timeout: Int) {
            val ch = via.openChannel("direct-tcpip") as? ChannelDirectTCPIP ?: throw IOException(DROPPED)
            channel = ch
            ch.setHost(host)
            ch.setPort(port)
            val incoming = ChannelInput(ch, RoundTrip())
            incoming.readTimeout(socket.soTimeout)
            input = incoming
            output = ch.outputStream
            val refused = try {
                incoming.connect(if (timeout > 0) timeout else 15_000)
                null
            } catch (e: JSchException) {
                e
            }
            // JSch swallows a network error here and returns as if the channel had opened.
            if (refused != null || !ch.isConnected) throw IOException("The jump host couldn’t reach $host:$port.", refused)
        }

        override fun getInputStream(): InputStream = input?.stream ?: throw IOException(DROPPED)
        override fun getOutputStream(): OutputStream = output ?: throw IOException(DROPPED)
        override fun getSocket(): Socket = socket
        override fun close() {
            input?.close()
            channel?.disconnect()
        }
    }

    fun close() {
        val open = sessions
        sessions = emptyList()
        open.asReversed().forEach { runCatching { it.disconnect() } }
    }

    /**
     * Notices a connection that's lost during the sign-in. JSch then stops with "Auth fail", as if the server had
     * refused, and only its log gets the reason. Nothing of the log is kept.
     */
    private class Loss : Logger {
        @Volatile var cause: IOException? = null
        override fun isEnabled(level: Int) = level >= Logger.WARN
        override fun log(level: Int, message: String?) {}
        override fun log(level: Int, message: String?, cause: Throwable?) {
            if (cause is IOException) this.cause = cause
        }
    }

    /** Answers a server with the saved password, and puts whatever else it says or asks to the person. */
    private inner class Answers(private val name: String, private val password: String?, private val session: Session, private val askPassword: Boolean = false) : UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
        var said: SshMessage? = null
        private var tried = false
        private var typed: String? = null
        var waited = false
            private set

        /** Someone has to read or do something first, which takes longer than a server may. */
        private fun letPersonAnswer() {
            waited = true
            runCatching { session.timeout = SshPrompts.ANSWER_MS.toInt() }
        }

        override fun getPassphrase(): String? = null
        override fun getPassword(): String? = password ?: typed

        /** A jump host never gets the saved password, so one that wants a password asks the person for its own. */
        override fun promptPassword(message: String?): Boolean {
            if (password != null) return true
            if (!askPassword) return false
            letPersonAnswer()
            typed = prompts.ask(SshQuestion(name, clean(message), listOf("Password" to false)))?.firstOrNull()
            return typed != null
        }

        override fun promptPassphrase(message: String?) = false
        override fun promptYesNo(message: String?) = false

        override fun showMessage(message: String?) {
            val text = clean(message)
            if (text.isEmpty()) return
            letPersonAnswer()
            said = SshMessage(name, listOfNotNull(said?.text, text).joinToString("\n"))
            prompts.message.value = said
        }

        override fun promptKeyboardInteractive(d: String?, n: String?, i: String?, prompt: Array<String>, echo: BooleanArray): Array<String>? {
            if (prompt.isEmpty()) return emptyArray<String>().also { showMessage(i) }
            // The saved password goes first, once. A server that asks again wants something else, or refused it.
            if (password != null && !tried && prompt.size == 1 && !echo[0]) {
                tried = true
                return arrayOf(password)
            }
            letPersonAnswer()
            val q = SshQuestion(name, listOf(clean(n), clean(i)).filter { it.isNotEmpty() }.joinToString("\n"), prompt.mapIndexed { k, p -> clean(p) to echo[k] })
            return prompts.ask(q)?.toTypedArray()
        }

        /** Keeps line breaks, and nothing else that isn't text. */
        private fun clean(s: String?) = s.orEmpty().lines().joinToString("\n") { dev.rexile.core.plainText(it) }.trim()
    }

    /** Trust on first use, with a person's say-so. */
    private inner class Trust : HostKeyRepository {
        override fun check(name: String, key: ByteArray): Int {
            val encoded = Base64.encodeToString(key, Base64.NO_WRAP)
            val known = store.knownHosts.value[name]
            if (known != null) return if (known == encoded) HostKeyRepository.OK else HostKeyRepository.CHANGED
            val print = "SHA256:" + Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(key), Base64.NO_WRAP or Base64.NO_PADDING)
            val n = ((key[0].toInt() and 255) shl 24) or ((key[1].toInt() and 255) shl 16) or ((key[2].toInt() and 255) shl 8) or (key[3].toInt() and 255)
            val alg = if (n in 1..64 && n + 4 <= key.size) String(key, 4, n) else "unknown"
            if (!prompts.ask(HostKeyPrompt(name, alg, print))) return HostKeyRepository.NOT_INCLUDED
            store.knownHosts.update { it + (name to encoded) }
            return HostKeyRepository.OK
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(host: String?, type: String?) {}
        override fun remove(host: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID() = "rexile"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    companion object {
        /** What OpenSSH says as it hangs up, once more keys or passwords failed than it allows. */
        private const val TOO_MANY = "Too many authentication failures"
        private const val DROPPED = "The SSH connection dropped."
        private const val UNCLEAR = "Signed in, but Rex didn’t say where its socket is. Run rex whoami there to see why."

        private fun notOpened(path: String) = "Signed in, but couldn’t open the Rex socket at $path. Check that the server runs there."

        /** What makes two logins lead to the same server, whichever hosts they belong to. */
        internal fun serverOf(a: Address.Ssh, host: Host) = listOf("${a.user}@${a.host}:${a.port}", host.ssh.jumps.filter { it.isNotBlank() }, host.ssh.proxyAddress.takeIf { host.ssh.proxy != ProxyKind.None }).toString()

        init {
            // Android's own providers lack Ed25519 and X25519 on older versions.
            JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
            JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        }

        /** Checks an imported private key and returns its public line. Throws with a readable reason. */
        fun inspectKey(pem: String, passphrase: String?): String {
            val pair = try {
                KeyPair.load(JSch(), pem.trim().plus("\n").encodeToByteArray(), null)
            } catch (e: JSchException) {
                throw IllegalArgumentException("That isn’t a private key Rexile can read.")
            }
            require(!pair.isEncrypted || pair.decrypt(passphrase.orEmpty())) { "The passphrase is wrong or missing." }
            val out = ByteArrayOutputStream()
            pair.writePublicKey(out, "rexile")
            pair.dispose()
            return out.toByteArray().decodeToString().trim()
        }
    }
}
