package dev.rexile.net

import okio.Buffer
import okio.buffer
import java.io.FilterInputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Bounded handoff from JSch's channel thread to the socket reader. */
internal class Pipe(size: Int = 128 * 1024) {
    private val pipe = okio.Pipe(size.toLong())

    val input = object : FilterInputStream(pipe.source.buffer().inputStream()) {
        // A disconnect can race either a blocked reader or a blocked writer.
        override fun close() = pipe.cancel()
    }

    /** From this [System.nanoTime] on, a read that would have to wait fails with an [java.io.InterruptedIOException]. */
    fun readUntil(nanoTime: Long) { pipe.source.timeout().deadlineNanoTime(nanoTime) }

    /** A read that waits longer than [ms] fails with an [java.io.InterruptedIOException]. Zero waits for ever. */
    fun readTimeout(ms: Int) { pipe.source.timeout().timeout(ms.toLong(), TimeUnit.MILLISECONDS) }

    val output = object : OutputStream() {
        private val buffer = Buffer()

        // Even a single byte must reach the reader without waiting for a flush.
        override fun write(b: Int) = send(buffer.writeByte(b))
        override fun write(b: ByteArray, off: Int, len: Int) = send(buffer.write(b, off, len))
        private fun send(bytes: Buffer) = pipe.sink.write(bytes, bytes.size)
        override fun close() = pipe.sink.close()
    }
}
