package dev.rexile.net

import com.jcraft.jsch.Channel
import com.jcraft.jsch.ChannelWindow
import java.io.InputStream

/** The shortest time that this login took to open a channel, which is about a round trip. */
internal class RoundTrip {
    @Volatile var ns = Long.MAX_VALUE
        private set

    @Synchronized fun took(ns: Long) { this.ns = minOf(this.ns, ns.coerceAtLeast(1)) }
}

/**
 * How much a server may send ahead of what's been read. A fixed window is either too small for a fast network that's far
 * away, which then waits for most of each round trip, or so large that a slow one fills up with old output. So it starts
 * small and doubles while most of it is read within each round trip.
 */
internal class ReceiveWindow(private val trip: RoundTrip, private var since: Long) {
    var size = START
        private set
    private var open = START
    private var read = 0L
    private var busy = false

    /** Counts [n] bytes as read at [now], by [System.nanoTime]. Returns how many more the server may send, or 0 for not yet. */
    fun taken(n: Int, now: Long): Int {
        open -= n
        read += n
        val took = now - since
        if (took >= trip.ns) {
            // Reads can be further apart than a round trip, so this goes by the rate. What had piled up before the first
            // read can look like a fast network once, but not twice in a row.
            val full = read.toDouble() * trip.ns / took >= size * if (size == START) 0.5 else 0.625
            if (full && busy) size = minOf(size * 2, MAX)
            busy = full
            read = 0
            since = now
        }
        val more = size - open
        // Smaller steps keep a large window full. On a slow network they would only keep more of it waiting in line.
        if (more < if (size == START) size / 8 * 5 else size / 4) return 0
        open += more
        return more
    }

    companion object {
        const val START = 128 * 1024
        const val MAX = 2 * 1024 * 1024
    }
}

/** What arrives in an SSH channel. The server waits for whoever reads this, and never the other channels of the login. */
internal class ChannelInput(private val channel: Channel, private val trip: RoundTrip) {
    private val window = ReceiveWindow(trip, System.nanoTime())

    // Everything that the window allows fits, so JSch's thread never waits for room.
    private val pipe = Pipe(ReceiveWindow.MAX) { n ->
        val more = window.taken(n, System.nanoTime())
        // Without the login nothing more arrives, and the next read says so.
        if (more > 0) runCatching { ChannelWindow.grant(channel, more) }
    }
    val stream: InputStream get() = pipe.input

    init {
        ChannelWindow.manage(channel, ReceiveWindow.START)
        channel.setOutputStream(pipe.output)
    }

    fun connect(timeoutMs: Int) {
        val asked = System.nanoTime()
        channel.connect(timeoutMs)
        trip.took(System.nanoTime() - asked)
    }

    fun readTimeout(ms: Int) = pipe.readTimeout(ms)
    fun close() = pipe.input.close()
}
