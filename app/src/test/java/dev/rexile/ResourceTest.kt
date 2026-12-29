package dev.rexile

import dev.rexile.core.*
import dev.rexile.ui.RowCache
import dev.rexile.ui.TabRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ResourceTest {
    private fun tab(id: String, vararg blocks: String) = Tab(
        id, "", blocks.first(), null,
        blocks.map { Pane(it, "", TERMINAL, null, Rect4.Full, "layer", false, false) },
    )

    @Test fun rowCacheTracksEveryPaneReorderRemovalAndNewHostSnapshot() {
        val cache = RowCache(true)
        val a = tab("1", "a", "b")
        val b = tab("2", "c")
        val first = SessionView("s", "one", 1, a.id, listOf(a, b))
        val info = BlockInfo(title = "first")
        val state = HostState(order = listOf("s"), views = mapOf("s" to first), blocks = mapOf("a" to info))
        fun rows(s: HostState): List<TabRow> {
            val rows = cache.rows(s).single().second
            assertEquals(s.sessions.single().tabs.map { TabRow(it, s, true) }, rows)
            return rows
        }
        val original = rows(state)
        assertSame(original, rows(state.copy(drops = 1)))
        val question = info.copy(report = ProgressReport(ActivityState.Blocked, null))
        val changed = state.copy(blocks = state.blocks + ("b" to question))
        val updated = rows(changed)
        assertSame(original[1], updated[1])
        assertEquals("b", updated[0].pane?.blockId)
        assertEquals("a", original[0].pane?.blockId)
        for (tabs in listOf(listOf(b, a), listOf(b), emptyList(), listOf(a), listOf(a.copy(label = "new"), b))) {
            rows(changed.copy(views = mapOf("s" to first.copy(tabs = tabs))))
        }
        assertTrue(cache.rows(HostState()).isEmpty())
        assertNotSame(original[1], rows(state)[1])
    }

    @Test fun boundedWorkersVisitEveryItemOnce() = runTest {
        val seen = IntArray(1_000)
        var active = 0
        var peak = 0
        seen.indices.toList().forEachBounded(12) { i ->
            peak = maxOf(peak, ++active)
            delay(if (i % 3 == 0) 10 else 1)
            seen[i]++
            active--
        }
        assertEquals(12, peak)
        assertTrue(seen.all { it == 1 })
    }

    @Test fun readsOnceAfterABurstEvenWithContinuousOutputAndSlowReplies() = runTest {
        val output = OutputActivity { testScheduler.currentTime * 1_000_000 }
        val reads = mutableListOf<Long>()
        val watcher = launch {
            output.whenQuiet(150, 3_000, initially = true) {
                reads += testScheduler.currentTime
                delay(400)
            }
        }
        repeat(350) { delay(10); output.changed() }
        delay(300)
        assertEquals(listOf(3_000L, 3_650L), reads)
        output.changed() // during the pending request
        delay(2_000)
        assertEquals(listOf(3_000L, 3_650L, 4_200L), reads)
        watcher.cancel()
    }

    @Test fun stalledUploadBacksOffAndTheNextBurstStartsFast() = runTest {
        suspend fun waitsFor(stallMs: Long): Pair<Int, Long> {
            val start = testScheduler.currentTime
            var checks = 0
            waitForSendSpace {
                checks++
                testScheduler.currentTime - start < stallMs
            }
            return checks to testScheduler.currentTime - start
        }
        assertEquals(1 to 0L, waitsFor(0))
        val (checks, resumedAt) = waitsFor(10_000)
        assertTrue(checks in 100..105)
        assertTrue(resumedAt in 10_000L..10_100L)
        assertEquals(2 to 10L, waitsFor(8))
    }

    @Test fun tarEndAcrossArbitraryChunks() {
        for (n in listOf(1, 13, 511, 512, 1023, 1024, 2048)) {
            val trailer = TarTrailer()
            trailer.append(ByteArray(2049) { 1 }.toByteString())
            var left = 1023
            while (left > 0) {
                val size = minOf(n, left)
                trailer.append(ByteArray(size).toByteString())
                left -= size
            }
            assertFalse(trailer.valid())
            trailer.append(byteArrayOf(0).toByteString())
            trailer.append(ByteArray(0).toByteString())
            assertTrue(trailer.valid())
            trailer.append(ByteArray(4096).also { it[3072] = 1 }.toByteString())
            assertFalse(trailer.valid())
        }
    }

    @Test fun onlyStaleTransferCacheIsRemoved() {
        val dir = Files.createTempDirectory("transfer").toFile()
        try {
            val now = System.currentTimeMillis()
            val old = now - 172_800_000L
            fun file(name: String) = File(dir, name).apply {
                parentFile!!.mkdirs()
                writeText("test")
                assertTrue(setLastModified(old))
            }
            val share = file("downloads/${UUID.randomUUID()}/document.txt")
            assertTrue(share.parentFile!!.setLastModified(old))
            val expired = listOf(share, file("upload-123.tmp"), file("camera/photo-1.jpg"), file("camera/pasted-2.png"))
            val keep = listOf(file("downloads/other/saved.txt"), file("unrelated.tmp"), file("camera/other.png"),
                file("upload-new.tmp").apply { assertTrue(setLastModified(now)) })
            trimTransferCache(dir, now)
            assertTrue(expired.none { it.exists() })
            assertFalse(share.parentFile!!.exists())
            assertTrue(keep.all { it.readText() == "test" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
