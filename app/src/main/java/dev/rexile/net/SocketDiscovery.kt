package dev.rexile.net

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSchException
import okio.blackholeSink
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Prints where the server's Rex socket is. A login shell finds rex outside the default PATH. */
private val SCRIPT = "for r in rex \"\$HOME/.local/bin/rex\" /opt/homebrew/bin/rex /usr/local/bin/rex; do o=\$(\$r whoami 2>/dev/null) && echo \"\$o\" && exit 0; done; echo \"endpoint: unix:///run/user/\$(id -u)/rex/server.sock\""
private val ENDPOINT = Regex("""endpoint:\s*unix://(\S+)""")
private const val BY_HAND = "Add the socket’s path to the address, as in ssh://you@host/run/user/1000/rex/server.sock"

/**
 * Asks the server where its Rex socket is, or returns null if its answer doesn't say. A login shell can print anything
 * for as long as it likes, so this one command has limits. No other channel goes through here.
 *
 * Fails only with an [IOException], because OkHttp crashes the app over anything else.
 */
internal fun discoverSocket(limitMs: Long = 20_000, limitBytes: Int = 64 * 1024, open: () -> Channel?): String? {
    val pipe = Pipe()
    pipe.readUntil(System.nanoTime() + limitMs * 1_000_000)
    var channel: ChannelExec? = null
    try {
        // JSch has no channel to give while the session shuts down.
        val ch = open() as? ChannelExec ?: throw IOException("The SSH connection dropped.")
        channel = ch
        ch.setCommand("sh -lc '" + SCRIPT.replace("'", "'\\''") + "'")
        ch.setOutputStream(pipe.output)
        ch.setErrStream(blackholeSink().buffer().outputStream())
        // JSch waits this long twice: for the channel, then for the command to start.
        // A quick command has closed the channel by the time this returns, with its answer in the pipe.
        ch.connect((limitMs / 2).toInt())
        return endpoint(pipe.input, limitBytes)
    } catch (e: JSchException) {
        if ("session is down" in e.message.orEmpty()) throw IOException("The SSH connection dropped.", e)
        throw IOException("Signed in, but the server didn’t run the command that finds the Rex socket. $BY_HAND", e)
    } catch (e: InterruptedIOException) {
        throw IOException("Signed in, but the server took too long to say where the Rex socket is. $BY_HAND", e)
    } finally {
        // The pipe goes first. A full one holds up the thread that reads for the whole session.
        pipe.input.close()
        channel?.disconnect()
    }
}

/** Reads up to the line with the answer. What follows doesn't matter, nor whether it ever ends. */
private fun endpoint(input: InputStream, limit: Int): String? {
    val line = ByteArrayOutputStream()
    repeat(limit) {
        when (val b = input.read()) {
            // A line that's cut short can hold half a path.
            -1 -> return null
            '\n'.code -> {
                ENDPOINT.find(line.toByteArray().decodeToString())?.let { return it.groupValues[1] }
                line.reset()
            }
            else -> line.write(b)
        }
    }
    throw IOException("Signed in, but the login shell printed too much to find the Rex socket. $BY_HAND")
}
