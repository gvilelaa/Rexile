package dev.rexile

import dev.rexile.ui.HeicHeader
import dev.rexile.ui.JpegHeader
import dev.rexile.ui.heicCopy
import dev.rexile.ui.heicHeader
import dev.rexile.ui.jpegHeader
import dev.rexile.ui.jpegName
import dev.rexile.ui.smallerCopy
import dev.rexile.ui.wholeHeic
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTest {
    private fun segment(marker: Int, vararg body: Int) = byteArrayOf(0xFF.toByte(), marker.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body.map { it.toByte() }
    private fun frame(marker: Int, w: Int, h: Int) = segment(marker, 8, h shr 8, h, w shr 8, w, 3)
    private val start = byteArrayOf(0xFF.toByte(), 0xD8.toByte())

    /** Hands out a few bytes at a time and skips even less, as a stream from another app may. */
    private class Trickle(bytes: ByteArray) : InputStream() {
        private val from = ByteArrayInputStream(bytes)
        private var calls = 0
        override fun read() = from.read()
        override fun read(b: ByteArray, off: Int, len: Int) = from.read(b, off, minOf(len, 3))
        override fun skip(n: Long) = if (calls++ % 3 == 0) 0 else from.skip(minOf(n, 5))
    }

    @Test fun readsTheSizeOfAJpegFromItsBytes() {
        // The preview inside the metadata has a size of its own.
        val exif = segment(0xE1, *(start + frame(0xC0, 160, 120)).map { it.toInt() and 0xFF }.toIntArray())
        val photo = start + exif + byteArrayOf(0xFF.toByte(), 0xFF.toByte()) + segment(0xDB, *IntArray(65)) + frame(0xC0, 4032, 3024)
        for (input in listOf(ByteArrayInputStream(photo), Trickle(photo))) {
            val header = jpegHeader(input)!!
            assertEquals(4032 to 3024, header.width to header.height)
            assertEquals(false, header.progressive)
        }
        assertTrue(jpegHeader(ByteArrayInputStream(start + frame(0xC2, 10, 20)))!!.progressive)
    }

    @Test fun anythingElseIsNotAPhoto() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (bytes in listOf(ByteArray(0), start, png, "%PDF-1.7 and more".toByteArray(), start + frame(0xC0, 4000, 3000).copyOf(6), start + frame(0xC0, 0, 3000), start + segment(0xDA, 1), start + frame(0xC3, 4000, 3000), start + ByteArray(20)))
            assertNull(jpegHeader(ByteArrayInputStream(bytes)))
    }

    private fun copy(w: Int, h: Int, bytes: Long, progressive: Boolean = false) = smallerCopy(JpegHeader(w, h, progressive), bytes)

    @Test fun largePhotosGetAboutTheSameSizeWithoutHoldingMuch() {
        for ((size, bytes) in listOf((4032 to 3024) to 4_000_000L, (3000 to 4000) to 3_500_000L, (6000 to 4000) to 9_000_000L, (8160 to 6120) to 14_000_000L, (12000 to 9000) to 28_000_000L, (16320 to 12240) to 45_000_000L)) {
            val (w, h) = size
            val c = copy(w, h, bytes)!!
            assertTrue("$w x $h: ${c.side}", c.side in 1946..2048)
            assertTrue("$w x $h by ${c.sample}", w.toLong() * h / (c.sample * c.sample) <= 16_000_000)
            assertTrue("$w x $h by ${c.sample}", maxOf(w, h) / c.sample >= c.side)
            assertTrue(c.bytes in 400_000..1_000_000)
        }
        // The common ones land right on a step of the decoder.
        assertEquals(2 to 2016, copy(4032, 3024, 4_000_000)!!.let { it.sample to it.side })
    }

    @Test fun whatWouldGainLittleOrLoseItsTextIsLeftAlone() {
        assertNull("Small already", copy(1920, 1080, 5_000_000))
        assertNull("Few bytes", copy(4000, 3000, 900_000))
        assertNull("Saves too little", copy(2400, 1800, 1_600_000))
        assertNull("A screenshot", copy(1080, 2400, 3_000_000))
        assertNull("A long screenshot", copy(1080, 14_000, 8_000_000))
        // A panorama stays 1080 across, however long that makes it.
        val wide = copy(9000, 3000, 12_000_000)!!
        assertEquals(3240, wide.side)
        assertNull("Would need too much memory", copy(60_000, 2000, 60_000_000))
        assertNull("A progressive one is held whole", copy(8160, 6120, 14_000_000, progressive = true))
        assertNotNull(copy(4032, 3024, 4_000_000, progressive = true))
    }

    private fun box(type: String, vararg body: ByteArray): ByteArray = ByteBuffer.allocate(8 + body.sumOf { it.size }).putInt(8 + body.sumOf { it.size }).put(type.toByteArray()).also { b -> body.forEach(b::put) }.array()
    private fun ints(vararg n: Int): ByteArray = ByteBuffer.allocate(4 * n.size).also { b -> n.forEach(b::putInt) }.array()
    private fun type(major: String, vararg others: String) = box("ftyp", major.toByteArray(), ints(0), others.joinToString("").toByteArray())
    private fun meta(vararg sizes: Pair<Int, Int>, mirrored: Boolean = false) = box(
        "meta", ints(0), box("hdlr", ByteArray(24)),
        box("iprp", box("ipco", box("hvcC", ByteArray(9)), *sizes.map { (w, h) -> box("ispe", ints(0, w, h)) }.toTypedArray(), if (mirrored) box("imir", ByteArray(1)) else ByteArray(0)), box("ipma", ints(0, 0))),
    )

    @Test fun readsTheSizeOfAHeicFromItsBytes() {
        val described = meta(512 to 512, 4032 to 3024, 320 to 240)
        val photo = type("heic", "mif1", "heic") + described
        // Some writers put the pictures first, and a long box has its size elsewhere.
        val last = type("mif1", "miaf", "heix") + box("mdat", ByteArray(700)) + ints(1) + "free".toByteArray() + ints(0, 26) + ByteArray(10) + described
        for (input in listOf(ByteArrayInputStream(photo), Trickle(photo), ByteArrayInputStream(last), Trickle(last))) {
            val header = heicHeader(input)!!
            assertEquals(4032 to 3024, header.width to header.height)
            assertEquals(false, header.mirrored)
        }
        assertTrue(heicHeader(ByteArrayInputStream(type("heic") + meta(40 to 30, mirrored = true)))!!.mirrored)
    }

    @Test fun onlyAStillHeicCounts() {
        val described = meta(4032 to 3024)
        // AVIF, moving sequences, videos and files that don't name a codec.
        for (other in listOf(type("avif", "mif1", "miaf"), type("mif1", "avif"), type("avis", "msf1"), type("msf1", "hevc", "heic"), type("hevc", "msf1"), type("mif1", "miaf"), type("isom", "mp42"), type("qt  ")))
            assertNull(String(other), heicHeader(ByteArrayInputStream(other + described)))
        val heic = type("heic", "mif1")
        val broken = listOf(heic, heic + described.copyOf(60), heic + box("mdat", ByteArray(90)).copyOf(50) + described.copyOf(3), heic + meta(), heic + meta(0 to 10), heic + meta(-1 to 10), heic + box("meta"), heic + ints(0) + "mdat".toByteArray() + described, heic + ints(Int.MAX_VALUE) + "meta".toByteArray(), heic + ints(3) + "free".toByteArray(), described + heic, heic.copyOf(10), "IMG_1.heic".toByteArray())
        for ((i, bytes) in broken.withIndex()) assertNull("broken $i", heicHeader(ByteArrayInputStream(bytes)))
    }

    @Test fun aHeicMissesItsLastBytes() {
        val whole = type("heic") + meta(4032 to 3024) + box("mdat", ByteArray(900))
        val file = java.io.File.createTempFile("photo", ".heic")
        fun complete(bytes: ByteArray): Boolean = file.apply { writeBytes(bytes) }.inputStream().buffered(64).use(::wholeHeic)
        try {
            assertTrue(complete(whole))
            // The video of a motion photo, or what else a camera adds, comes after it.
            assertTrue(complete(whole + ByteArray(30) { -1 }))
            assertTrue(complete(type("heic") + meta(4032 to 3024) + ints(0) + "mdat".toByteArray() + ByteArray(40)))
            for (n in listOf(whole.size - 1, whole.size - 800, 60, 0)) assertEquals("$n bytes", false, complete(whole.copyOf(n)))
            assertEquals(4032, file.apply { writeBytes(whole.copyOf(whole.size - 800)) }.inputStream().use(::heicHeader)?.width)
        } finally {
            file.delete()
        }
    }

    private fun heic(w: Int, h: Int, bytes: Long, mirrored: Boolean = false, sdk: Int = 29) = heicCopy(HeicHeader(w, h, mirrored), bytes, sdk)

    @Test fun aHeicOfAnySizeGetsAJpeg() {
        val small = heic(800, 600, 40_000)!!
        assertEquals(1 to 800, small.sample to small.side)
        assertEquals(1 to 2048, heic(4032, 3024, 1_800_000)!!.let { it.sample to it.side })
        // A panorama stays 1080 across here too.
        assertEquals(1 to 2880, heic(5333, 2000, 1_800_000)!!.let { it.sample to it.side })
    }

    @Test fun aHeicIsHeldWholeWhateverItsSample() {
        for ((w, h) in listOf(4032 to 3024, 3000 to 4000, 4608 to 3456, 5712 to 4284)) {
            val c = heic(w, h, 3_000_000)!!
            val whole = w.toLong() * h
            assertTrue("$w x $h by ${c.sample}", whole + whole / (c.sample * c.sample) <= 32_000_000)
            assertTrue("$w x $h by ${c.sample}", maxOf(w, h) / c.sample >= c.side)
        }
        for ((w, h) in listOf(8064 to 6048, 12000 to 9000, 100_000 to 100_000)) assertNull("$w x $h", heic(w, h, 9_000_000))
        // Older versions of Android ignore the mirror, and the copy would come out the wrong way round.
        assertNull(heic(4032, 3024, 1_800_000, mirrored = true, sdk = 35))
        assertNotNull(heic(4032, 3024, 1_800_000, mirrored = true, sdk = 36))
    }

    @Test fun aCopyIsNamedAfterWhatItIs() {
        assertEquals("IMG_1.JPG", jpegName("IMG_1.JPG"))
        assertEquals("a.b.jpeg", jpegName("a.b.jpeg"))
        assertEquals("IMG_1.jpg", jpegName("IMG_1.HEIC"))
        assertEquals("shot.jpg", jpegName("shot.png"))
        assertEquals("photo.jpg", jpegName("photo"))
        assertEquals(".hidden.jpg", jpegName(".hidden"))
    }
}
