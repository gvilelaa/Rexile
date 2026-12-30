package dev.rexile

import android.os.Debug
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlin.concurrent.thread

/**
 * Samples this process while something runs, because a peak is gone by the time it's over. Ghostty maps its pages and
 * images itself, so they're missing from the native heap's own count. [Sample.anon] has them: all the memory that no file
 * backs, resident or swapped, Java included.
 */
class MemoryWatch : AutoCloseable {
    data class Sample(val javaKb: Long, val mallocKb: Long, val anonKb: Long, val pssKb: Long) {
        operator fun minus(o: Sample) = Sample(javaKb - o.javaKb, mallocKb - o.mallocKb, anonKb - o.anonKb, pssKb - o.pssKb)
        fun max(o: Sample) = Sample(maxOf(javaKb, o.javaKb), maxOf(mallocKb, o.mallocKb), maxOf(anonKb, o.anonKb), maxOf(pssKb, o.pssKb))

        /** Whether this is less than any terminal would leave. The runtime itself grows by about 5 MiB while a test warms up. */
        fun gone() = mallocKb < 8_192 && anonKb < 16_384
        override fun toString() = "java=${mib(javaKb)} malloc=${mib(mallocKb)} anon=${mib(anonKb)} pss=${mib(pssKb)}"
        private fun mib(kb: Long) = "%.1f".format(java.util.Locale.ROOT, kb / 1024.0)
    }

    val before = settled()
    @Volatile var peak = before
        private set
    @Volatile var samples = 0
        private set
    @Volatile private var running = true

    private val sampler = thread(name = "memory-watch", isDaemon = true) {
        var pssAt = 0L
        while (running) {
            // PSS walks every mapping, which takes the same lock as an allocation. Ask for it less often.
            val now = SystemClock.elapsedRealtime()
            val pss = if (now - pssAt >= 100) pss().also { pssAt = now } else 0
            peak = peak.max(cheap(pss))
            samples++
            Thread.sleep(5)
        }
    }

    /** The highest value of each figure since the start. They need not be from the same moment. */
    fun stop(): Sample {
        running = false
        sampler.join()
        return peak.max(cheap(pss()))
    }

    override fun close() { stop() }

    companion object {
        private val runtime = Runtime.getRuntime()
        private val page = Os.sysconf(OsConstants._SC_PAGESIZE) / 1024

        private fun sum(file: String, vararg keys: String) = File(file).useLines { lines ->
            lines.filter { l -> keys.any { l.startsWith("$it:") } }.sumOf { it.substringAfter(':').trim().substringBefore(' ').toLong() }
        }

        /** Android 10 can run on a kernel whose status has no RssAnon, so take what's resident and not shared. */
        private fun anon(): Long {
            val (resident, shared) = File("/proc/self/statm").readText().split(' ').slice(1..2).map { it.toLong() }
            return (resident - shared) * page + sum("/proc/self/status", "VmSwap")
        }

        private fun pss() = sum("/proc/self/smaps_rollup", "Pss", "SwapPss")

        private fun cheap(pss: Long) = Sample(
            (runtime.totalMemory() - runtime.freeMemory()) / 1024, Debug.getNativeHeapAllocatedSize() / 1024,
            anon(), pss,
        )

        /** What's left once garbage and freed terminals are gone. */
        fun settled(): Sample {
            repeat(2) {
                runtime.gc()
                runtime.runFinalization()
                Thread.sleep(150)
            }
            return cheap(pss())
        }
    }
}
