package dev.rexile

import android.os.Debug
import dev.rexile.term.NativeTerminal
import java.io.File

/**
 * What the terminal library holds, counted where it makes and frees each thing. The other side is counts.cpp, which only
 * debug builds have. Memory that this doesn't count isn't a terminal's: it's free memory that malloc keeps, or somebody else's.
 */
data class NativeCounts(
    /** One for each [NativeTerminal], from the moment it exists until it's freed. */
    val owners: Long,
    /** Ghostty terminals that the app owns. */
    val terminals: Long, val decoders: Long, val searches: Long,
    /** Everything that the library got from malloc and hasn't freed: its own objects and buffers, and Ghostty's. */
    val blocks: Long, val bytes: Long,
    /** Those of 1 MiB and more: images that big, and a buffer or two of each stream until it stops. */
    val large: Long, val largeBytes: Long,
    /** Address space that Ghostty mapped for pages. Compressed ones stay mapped without taking memory. */
    val mapped: Long,
    /** How often malloc was asked for its free memory, and the microseconds that took. */
    val purges: Long, val purgeUs: Long,
) {
    operator fun minus(o: NativeCounts) = NativeCounts(owners - o.owners, terminals - o.terminals, decoders - o.decoders, searches - o.searches,
        blocks - o.blocks, bytes - o.bytes, large - o.large, largeBytes - o.largeBytes, mapped - o.mapped, purges - o.purges, purgeUs - o.purgeUs)

    /** Nothing of any terminal is left. */
    fun none() = owners == 0L && terminals == 0L && decoders == 0L && searches == 0L && large == 0L && mapped == 0L

    override fun toString() = "owners=$owners terminals=$terminals decoders=$decoders searches=$searches blocks=$blocks bytes=${mib(bytes)} large=$large/${mib(largeBytes)} mapped=${mib(mapped)} purges=$purges/${purgeUs}us"

    /** The process's memory by whose it is, in KiB, swapped pages included. Reading it takes a while. */
    class Layers {
        /** What malloc says it has given out, and what it holds beyond that. */
        val allocated = Debug.getNativeHeapAllocatedSize() / 1024
        val free = Debug.getNativeHeapFreeSize() / 1024
        /** Pages of malloc's that take memory, whether in use or not. */
        var malloc = 0L; private set
        /** Android 11 and later come with Scudo, but a phone's maker can keep jemalloc. They hold on to memory differently. */
        var scudo = false; private set
        /** Mappings without a name. Ghostty's pages are here. */
        var unnamed = 0L; private set
        var java = 0L; private set
        var pss = 0L; private set
        var resident = 0L; private set

        init {
            var name = ""
            File("/proc/self/smaps").forEachLine { l ->
                val key = l.substringBefore(':', "")
                if (key == "Pss" || key == "SwapPss" || key == "Rss") {
                    val kb = l.substringAfter(':').trim().substringBefore(' ').toLong()
                    if (key == "Rss") resident += kb else {
                        pss += kb
                        when {
                            "malloc" in name || "scudo" in name || "GWP-ASan" in name -> malloc += kb
                            name.isEmpty() -> unnamed += kb
                            "dalvik" in name -> java += kb
                        }
                    }
                } else if (l[0] in '0'..'9' || l[0] in 'a'..'f') {
                    // Address, permissions, offset, device, inode and a name. No Regex, because each match takes some of the native heap.
                    var at = 0
                    repeat(5) { at = l.indexOf(' ', at).let { i -> if (i < 0) l.length else i + 1 } }
                    name = l.substring(at).trim()
                    if ("scudo" in name) scudo = true
                }
            }
        }

        override fun toString() = "allocated=${mib(allocated * 1024)} free=${mib(free * 1024)} rss=${mib(resident * 1024)} pss=${mib(pss * 1024)} [malloc=${mib(malloc * 1024)} unnamed=${mib(unnamed * 1024)} java=${mib(java * 1024)}]"
    }

    companion object {
        const val M_DECAY_TIME = -100
        const val M_PURGE = -101

        private fun mib(bytes: Long) = "%.1f".format(java.util.Locale.ROOT, bytes / 1048576.0)

        /** Null in a build without the counters. */
        fun now(): NativeCounts? = try {
            NativeTerminal // Loads the library.
            read().let { NativeCounts(it[0], it[1], it[2], it[3], it[4], it[5], it[6], it[7], it[8], it[9], it[10]) }
        } catch (_: UnsatisfiedLinkError) {
            null
        }

        @JvmStatic private external fun read(): LongArray

        /** Whether closing terminals purges malloc, as it always does in a release. */
        @JvmStatic external fun purges(on: Boolean)
        @JvmStatic external fun mallopt(what: Int, value: Int): Int
    }
}
