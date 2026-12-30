package dev.rexile

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

/** Writes HEIC photos of any size from four tiles of one color each, because not every device has an encoder. */
internal object HeicFixture {
    private const val TILE = 512
    private fun decode(s: String) = Base64.getDecoder().decode(s)

    // Encoded with x265 as 512 x 512 key frames: the decoder's configuration, then red, green, blue and yellow.
    private val config = decode("AQQIAAAAn6gAAAAAWvAA/P34+AAADwOgAAEAF0ABDAH//wQIAAADAJ+oAAADAABaugJAoQABACtCAQEECAAAAwCfqAAAAwAAWqAEAgCAWW6kkyubgQEDAgAAAwACAAADAAIQogABAAdEAcFysGJA")
    private val tiles = listOf(
        "AAAAgCgBrx8Qac4wokki0nJJ/+jkPo9rAn/jrL/WKeZZhH3mnB9Ci5R3qTj6WiSiWx5PXf0hgKmgBKACwAxw6AAAAwA4YJMB+iQAAAMAAAMAHfCHAAADAAADAAAGNAAAAwAAAwAABTwAAAMAAAMAAKyAAAADAAADAAaEAAADAAADABgw",
        "AAAA4SgBrwVxBr3Gl1VFIFADhqP8MP///8qqP//8q7jG5PR2FaRmlgnNHkySQAAAAwAAAwAAAwAAAwAAAwAIqACGHP8IAAADAAADAAADAAADAAADAAADAAADAAF3AAADAAADAAADAAADAAADAAADAAADAAADABMwAAADAAADAAADAAADAAADAAADAAADAAcEAAADAAADAAADAAADAAADAAADAAAJiAAAAwAAAwAAAwAAAwAAAwAAAwABFQAAAwAAAwAAAwAAAwAAAwAAAwALCAAAAwAAAwAAAwAAAwAAAwAAAwAooA==",
        "AAAA4SgBrwVhBr3Gl1VFIFADhyP/Hkf/I/2RmP//BTjG5PR2FaRmlgnNHkySQAAAAwAAAwAAAwAAAwAAAwAIqACGHP8IAAADAAADAAADAAADAAADAAADAAADAAF3AAADAAADAAADAAADAAADAAADAAADAAADABMwAAADAAADAAADAAADAAADAAADAAADAAcEAAADAAADAAADAAADAAADAAADAAAJiAAAAwAAAwAAAwAAAwAAAwAAAwABFQAAAwAAAwAAAwAAAwAAAwAAAwALCAAAAwAAAwAAAwAAAwAAAwAAAwAooA==",
        "AAAA4SgBrwVhBr3Gl1VFIFADhqP/HKf///2XLu/+++Mbk9HYVpGaWCc0eTJJAAADAAADAAADAAADAAADAAAioACGHP8IAAADAAADAAADAAADAAADAAADAAADAAF3AAADAAADAAADAAADAAADAAADAAADAAADABMwAAADAAADAAADAAADAAADAAADAAADAAcEAAADAAADAAADAAADAAADAAADAAAJiAAAAwAAAwAAAwAAAwAAAwAAAwABFQAAAwAAAwAAAwAAAwAAAwAAAwALCAAAAwAAAwAAAwAAAwAAAwAAAwAooA==",
    ).map(::decode)

    private fun bytes(write: DataOutputStream.() -> Unit) = ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
    private fun box(type: String, vararg parts: ByteArray) = bytes { writeInt(8 + parts.sumOf { it.size }); writeBytes(type); parts.forEach(::write) }
    private fun full(type: String, version: Int, vararg parts: ByteArray) = box(type, bytes { writeInt(version shl 24) }, *parts)

    /**
     * Red, green, blue and yellow from the top left on, before it's turned [turns] quarters to the left and then mirrored:
     * 0 swaps top and bottom, and 1 left and right. [exif] starts with its byte order.
     */
    fun photo(width: Int, height: Int, turns: Int = 0, mirror: Int? = null, exif: ByteArray = ByteArray(0)): ByteArray {
        val columns = (width + TILE - 1) / TILE
        val rows = (height + TILE - 1) / TILE
        val cells = List(rows * columns) { i -> (if ((i % columns + 0.5) * TILE > width / 2) 1 else 0) + if ((i / columns + 0.5) * TILE > height / 2) 2 else 0 }
        val grid = cells.size + 1
        val about = cells.size + 2
        val layout = bytes { writeShort(0); writeByte(rows - 1); writeByte(columns - 1); writeShort(width); writeShort(height) }
        val details = bytes { writeInt(0); write(exif) }
        val properties = mutableListOf(
            box("hvcC", config), full("ispe", 0, bytes { writeInt(TILE); writeInt(TILE) }), full("ispe", 0, bytes { writeInt(width); writeInt(height) }),
            box("colr", bytes { writeBytes("nclx"); writeShort(1); writeShort(13); writeShort(6); writeByte(0x80) }),
        )
        val turned = ArrayList<Int>()
        if (turns > 0) { properties += box("irot", byteArrayOf(turns.toByte())); turned += 0x80 or properties.size }
        if (mirror != null) { properties += box("imir", byteArrayOf(mirror.toByte())); turned += 0x80 or properties.size }

        fun item(id: Int, type: String, hidden: Boolean) = box("infe", bytes { writeInt((2 shl 24) or if (hidden) 1 else 0); writeShort(id); writeShort(0); writeBytes(type); writeByte(0) })
        fun meta(start: Int) = full(
            "meta", 0, full("hdlr", 0, bytes { writeInt(0); writeBytes("pict"); write(ByteArray(13)) }), full("pitm", 0, bytes { writeShort(grid) }),
            full("iloc", 0, bytes {
                writeShort(0x4400); writeShort(about)
                val places = cells.map { c -> start + tiles.take(c).sumOf { it.size } to tiles[c].size } + (start + tiles.sumOf { it.size }).let { listOf(it to layout.size, it + layout.size to details.size) }
                places.forEachIndexed { i, (at, size) -> writeShort(i + 1); writeShort(0); writeShort(1); writeInt(at); writeInt(size) }
            }),
            full("iinf", 0, bytes { writeShort(about); for (i in cells.indices) write(item(i + 1, "hvc1", true)); write(item(grid, "grid", false)); write(item(about, "Exif", true)) }),
            full("iref", 0, box("dimg", bytes { writeShort(grid); writeShort(cells.size); for (i in cells.indices) writeShort(i + 1) }), box("cdsc", bytes { writeShort(about); writeShort(1); writeShort(grid) })),
            box("iprp", box("ipco", *properties.toTypedArray()), full("ipma", 0, bytes {
                writeInt(grid)
                for (i in cells.indices) { writeShort(i + 1); writeByte(3); writeByte(0x81); writeByte(2); writeByte(4) }
                writeShort(grid); writeByte(2 + turned.size); writeByte(3); writeByte(4); turned.forEach(::writeByte)
            })),
        )
        val type = box("ftyp", bytes { writeBytes("heic"); writeInt(0); writeBytes("mif1heic") })
        return type + meta(type.size + meta(0).size + 8) + box("mdat", *tiles.toTypedArray(), layout, details)
    }
}
