package dev.rexile

import dev.rexile.ui.JpegHeader
import dev.rexile.ui.jpegHeader
import dev.rexile.ui.jpegName
import dev.rexile.ui.smallerCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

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

    @Test fun aCopyIsNamedAfterWhatItIs() {
        assertEquals("IMG_1.JPG", jpegName("IMG_1.JPG"))
        assertEquals("a.b.jpeg", jpegName("a.b.jpeg"))
        assertEquals("shot.jpg", jpegName("shot.png"))
        assertEquals("photo.jpg", jpegName("photo"))
        assertEquals(".hidden.jpg", jpegName(".hidden"))
    }
}
