package dev.rexile.net

import okio.Buffer
import okio.buffer
import java.io.FilterInputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Bounded handoff from JSch's channel thread to the socket reader. [taken] hears how much was read, on the reader's thread. */
internal class Pipe(size: Int = 128 * 1024, private val taken: (Int) -> Unit = {}) {
    private val pipe = okio.Pipe(size.toLong())

    val input = object : FilterInputStream(pipe.source.buffer().inputStream()) {
        // A disconnect can race either a blocked reader or a blocked writer.
        override fun close() = pipe.cancel()
        override fun read(): Int = super.read().also { if (it >= 0) taken(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) taken(it) }
        override fun skip(n: Long): Long = super.skip(n).also { if (it > 0) taken(it.toInt()) }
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
