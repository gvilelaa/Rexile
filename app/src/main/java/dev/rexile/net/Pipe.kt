package dev.rexile.net

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

/** Carries bytes from one thread to another. Java's own pipe wakes its reader every second, even when nothing comes. */
internal class Pipe(size: Int = 128 * 1024) {
    private val buf = ByteArray(size)
    private var start = 0
    private var count = 0
    private var ended = false
    private var left = false
    private val lock = Object()

    private fun pause() = try {
        lock.wait()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException()
    }

    val output = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            var rest = len
            synchronized(lock) {
                while (rest > 0) {
                    while (count == buf.size && !left && !ended) pause()
                    if (left || ended) throw IOException("The pipe is closed.")
                    val to = (start + count) % buf.size
                    val n = minOf(rest, buf.size - count, buf.size - to)
                    System.arraycopy(b, at, buf, to, n)
                    count += n
                    at += n
                    rest -= n
                    lock.notifyAll()
                }
            }
        }

        override fun close() = synchronized(lock) {
            ended = true
            lock.notifyAll()
        }
    }

    val input = object : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
            if (len == 0) return 0
            while (count == 0 && !ended && !left) pause()
            if (left) throw IOException("The pipe is closed.")
            if (count == 0) return -1
            val n = minOf(len, count, buf.size - start)
            System.arraycopy(buf, start, b, off, n)
            start = (start + n) % buf.size
            count -= n
            lock.notifyAll()
            n
        }

        override fun available() = synchronized(lock) { count }

        override fun close() = synchronized(lock) {
            left = true
            lock.notifyAll()
        }
    }
}
