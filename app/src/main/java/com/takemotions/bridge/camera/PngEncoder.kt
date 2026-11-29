package com.takemotions.bridge.camera

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Minimal 8-bit grayscale PNG writer (colour type 0, no filtering).
 *
 * Android's Bitmap.compress only emits ARGB PNGs — four bytes per pixel before deflate.
 * The glasses host only wants luma, and the Hub app measured its transfer time against
 * exactly this kind of file (PIL mode "L"), so we write the same thing by hand: ~60 lines,
 * no dependency, deterministic.
 */
object PngEncoder {

    private val SIGNATURE = byteArrayOf(
        0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
        0x0D, 0x0A, 0x1A, 0x0A,
    )

    fun encodeGray(width: Int, height: Int, gray: ByteArray): ByteArray {
        require(gray.size >= width * height) { "gray buffer too small" }

        // Raw scanlines: filter byte 0 + width bytes per row.
        val raw = ByteArray((width + 1) * height)
        var src = 0
        var dst = 0
        for (y in 0 until height) {
            raw[dst++] = 0
            System.arraycopy(gray, src, raw, dst, width)
            src += width
            dst += width
        }

        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(raw)
        deflater.finish()
        val zipped = ByteArrayOutputStream(raw.size / 2 + 64)
        val buf = ByteArray(8192)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            zipped.write(buf, 0, n)
        }
        deflater.end()

        val out = ByteArrayOutputStream(zipped.size() + 64)
        out.write(SIGNATURE)

        val ihdr = ByteArrayOutputStream(13)
        DataOutputStream(ihdr).apply {
            writeInt(width)
            writeInt(height)
            writeByte(8) // bit depth
            writeByte(0) // colour type: grayscale
            writeByte(0) // compression
            writeByte(0) // filter
            writeByte(0) // interlace
        }
        chunk(out, "IHDR", ihdr.toByteArray())
        chunk(out, "IDAT", zipped.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val dos = DataOutputStream(out)
        dos.writeInt(data.size)
        dos.write(typeBytes)
        dos.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        dos.writeInt(crc.value.toInt())
    }
}
