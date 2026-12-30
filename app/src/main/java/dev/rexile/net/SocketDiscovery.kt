package dev.rexile.net

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSchException
import dev.rexile.core.plainText
import okio.blackholeSink
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** What a login found out about the Rex server of its user. */
internal sealed interface RexState {
    /** The socket to use. A server has answered there, or an older rex left nothing better to go by. */
    data class Running(val socket: String) : RexState

    /** The one state in which a server may be started. [staysOn] is false if the computer ends it when the user signs out. */
    data class Stopped(val socket: String, val staysOn: Boolean = true) : RexState

    /** The server's own settings lead somewhere else, or say not to start one. `rex server start` would ignore that. */
    data class Reserved(val socket: String) : RexState

    /** The user may not open this socket or run this [program]. The server can be fine, and starting another would take its socket. */
    data class Denied(val path: String, val program: Boolean = false) : RexState
    data object Missing : RexState
    data class Unclear(val said: String) : RexState
}

/** What's at a path that someone typed. */
internal enum class PathState { Socket, Other, Nothing, Denied }

internal class Look(val state: RexState, val typed: PathState?)

/** One line without quotes, backslashes or exclamation marks, because the user's own shell reads it first and that can be tcsh or fish. */
private fun script(vararg lines: String) = lines.joinToString(" ") { it.replace('§', '$') }

private const val PROGRAMS = "rex \"§HOME/.local/bin/rex\" /opt/homebrew/bin/rex /usr/local/bin/rex"

/**
 * Asks each rex there is, until one has a server. Without the flag, any rex command starts a server by itself. One
 * that's too old for the flag refuses to run, which is fine too.
 */
private val LOOK = script(
    "c=none; e=; x=;",
    "for r in $PROGRAMS; do",
    "if p=§(command -v \"§r\") && [ -x \"§p\" ]; then",
    "o=§(\"§p\" --autostart=false whoami 2>&1); s=§?;",
    "[ §s = 0 ] && echo \"§o\" && exit 0;",
    "[ §c = none ] && c=§s && e=§(echo \"§o\" | grep \"^Error\" | head -n 1);",
    "elif [ \"§r\" = rex ]; then :; elif [ -f \"§r\" ]; then x=§r; fi; done;",
    "[ §c = none ] && [ -n \"§x\" ] && c=exec && e=§x;",
    "f=.; case \"§{REX_AUTOSTART-}\" in 0|false) f=§{f}m;; esac;",
    "[ -d /run/systemd/system ] && { [ -e \"/var/lib/systemd/linger/§(id -un)\" ] || f=§{f}l; };",
    "g=/run/user/§(id -u)/rex/server.sock; [ -S \"§g\" ] || g=-;",
    "echo \"rexile-look: §c §f §g §e\"",
)
private val START = script(
    "for r in $PROGRAMS; do",
    "if p=§(command -v \"§r\") && [ -x \"§p\" ]; then",
    "o=§(\"§p\" server start 2>&1); s=§?;",
    "echo \"rexile-start: §s §(echo \"§o\" | grep \"^Error\" | head -n 1)\"; exit 0;",
    "fi; done; echo \"rexile-start: 127\"",
)

/** Looks at a typed path without touching what's there. A folder that can't be entered hides whether anything is. */
private fun lookAt(path: String): String {
    // Quotes or backslashes in the path would survive [ask]'s quoting for sh but not for fish.
    if (!Address.isSocketPath(path)) throw IOException(Address.SOCKET_PATH_RULE)
    return "t=${quoted(path)}; d=\"\$t\"; " + script(
        "until [ -e \"§d\" ] || [ \"§d\" = / ] || [ \"§d\" = . ]; do d=§(dirname \"§d\"); done;",
        "if [ -S \"§t\" ]; then if [ -w \"§t\" ]; then w=Socket; else w=Denied; fi;",
        "elif [ -e \"§t\" ]; then w=Other; elif [ -x \"§d\" ]; then w=Nothing; else w=Denied; fi;",
        "echo \"rexile-path: §w\"; ",
    )
}

private fun quoted(s: String) = "'" + s.replace("'", "'\\''") + "'"

private val ENDPOINT = Regex("""endpoint:\s*unix://(\S+)""")
private val LOOKED = Regex("""rexile-look: (\w+) (\S+) (\S+) ?(.*)""")
private val TYPED = Regex("""rexile-path: (\w+)""")
private val STARTED = Regex("""rexile-start: (\d+) ?(.*)""")
private val STOPPED = Regex("""no Rex server is running at (/.*?),? and """)
private val DENIED = Regex("""(?:dial unix|unix://) ?(/[^:]+): .*permission denied""")
private const val BY_HAND = "Add the socket’s path to the address, as in ssh://you@host/run/user/1000/rex/server.sock"

/** Reads the line that [LOOK] ends with. Only words that leave no doubt make it [RexState.Stopped]. */
internal fun rexState(code: String, flags: String, guess: String?, said: String): RexState {
    val stopped = STOPPED.find(said)?.groupValues?.get(1)
    val denied = DENIED.find(said)?.groupValues?.get(1)
    return when {
        code == "exec" -> RexState.Denied(said, program = true)
        code == "4" && stopped != null -> if ("REX_SERVER" in said || 'm' in flags) RexState.Reserved(stopped) else RexState.Stopped(stopped, staysOn = 'l' !in flags)
        denied != null -> RexState.Denied(denied)
        // A server can run without its rex on the PATH, and a rex that's too old for the question can have one.
        guess != null -> RexState.Running(guess)
        code == "none" -> RexState.Missing
        else -> RexState.Unclear(plainText(said).take(200))
    }
}

/**
 * Asks the server how its Rex is doing, or returns null if its answer doesn't say. Never starts anything. Says something
 * about [typed] too, if there is one. A login shell can print anything for as long as it likes, so this has limits.
 *
 * Fails only with an [IOException], because OkHttp crashes the app over anything else.
 */
internal fun lookForRex(limitMs: Long = 20_000, limitBytes: Int = 64 * 1024, typed: String? = null, open: () -> Channel?): Look? = try {
    var path: PathState? = null
    ask(if (typed != null) lookAt(typed) + LOOK else LOOK, limitMs, limitBytes, open) { line ->
        TYPED.find(line)?.let { m -> path = PathState.entries.firstOrNull { it.name == m.groupValues[1] } }
        val looked = LOOKED.find(line)?.destructured?.let { (code, flags, guess, said) -> rexState(code, flags, guess.takeIf { it != "-" }, said.trim()) }
        (looked ?: ENDPOINT.find(line)?.let { RexState.Running(it.groupValues[1]) })?.let { Look(it, path) }
    }
} catch (e: JSchException) {
    throw IOException("Signed in, but the server didn’t run the command that finds the Rex socket. $BY_HAND", e)
} catch (e: InterruptedIOException) {
    throw IOException("Signed in, but the server took too long to say where the Rex socket is. $BY_HAND", e)
} catch (e: TooMuch) {
    throw IOException("Signed in, but the login shell printed too much to find the Rex socket. $BY_HAND", e)
}

/**
 * Runs `rex server start`, which leaves a running server as it is. Returns what went wrong, "" if nothing did, and null
 * if nobody knows because it's still busy.
 */
internal fun startRex(limitMs: Long, open: () -> Channel?): String? = try {
    ask(START, limitMs, 64 * 1024, open) { line ->
        STARTED.find(line)?.destructured?.let { (code, said) -> if (code == "0") "" else plainText(said).trim().removePrefix("Error: ").take(200).ifEmpty { "exit status $code" } }
    }
} catch (e: JSchException) {
    throw IOException("Signed in, but the server didn’t run the command that starts Rex.", e)
} catch (e: InterruptedIOException) {
    null
} catch (e: TooMuch) {
    null
}

private class TooMuch : IOException()

/** Runs [script] in a login shell, which finds rex outside the default PATH, up to the line that [read] can use. */
private fun <T : Any> ask(script: String, limitMs: Long, limitBytes: Int, open: () -> Channel?, read: (String) -> T?): T? {
    val pipe = Pipe()
    pipe.readUntil(System.nanoTime() + limitMs * 1_000_000)
    var channel: ChannelExec? = null
    try {
        // JSch has no channel to give while the session shuts down.
        val ch = open() as? ChannelExec ?: throw IOException("The SSH connection dropped.")
        channel = ch
        ch.setCommand("sh -lc " + quoted(script))
        ch.setOutputStream(pipe.output)
        ch.setErrStream(blackholeSink().buffer().outputStream())
        // JSch waits this long twice: for the channel, then for the command to start.
        // A quick command has closed the channel by the time this returns, with its answer in the pipe.
        ch.connect((limitMs / 2).toInt())
        return firstOf(pipe.input, limitBytes, read)
    } catch (e: JSchException) {
        if ("session is down" in e.message.orEmpty()) throw IOException("The SSH connection dropped.", e)
        throw e
    } finally {
        // The pipe goes first. A full one holds up the thread that reads for the whole session.
        pipe.input.close()
        channel?.disconnect()
    }
}

/** Reads up to the line with the answer. What follows doesn't matter, nor whether it ever ends. */
private fun <T : Any> firstOf(input: InputStream, limit: Int, read: (String) -> T?): T? {
    val line = ByteArrayOutputStream()
    repeat(limit) {
        when (val b = input.read()) {
            // A line that's cut short can hold half a path.
            -1 -> return null
            '\n'.code -> {
                read(line.toByteArray().decodeToString())?.let { return it }
                line.reset()
            }
            else -> line.write(b)
        }
    }
    throw TooMuch()
}
