package com.jcraft.jsch

/**
 * Takes a channel's receive window out of JSch's hands. JSch renews it as soon as it has handed the bytes on, whether or not
 * anyone has read them, so one reader that's slow blocks the thread that serves every channel of the login. It's in this
 * package because JSch keeps what it takes to itself.
 */
internal object ChannelWindow {
    private const val WINDOW_ADJUST: Byte = 93

    /** Starts with [bytes]. Call it before the channel connects. JSch renews a window below half of its maximum, which this never is. */
    fun manage(channel: Channel, bytes: Int) {
        channel.lwsize = bytes
        channel.lwsize_max = Int.MIN_VALUE
    }

    /** Lets the server send [bytes] more. */
    fun grant(channel: Channel, bytes: Int) {
        // JSch only counts down from here. Any positive number keeps that far from its own limit.
        channel.setLocalWindowSize(bytes)
        val buffer = Buffer(64)
        val packet = Packet(buffer)
        packet.reset()
        buffer.putByte(WINDOW_ADJUST)
        buffer.putInt(channel.recipient)
        buffer.putInt(bytes)
        synchronized(channel) { if (!channel.close) channel.session.write(packet) }
    }
}
