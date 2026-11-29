package com.takemotions.bridge.camera

import android.graphics.Rect
import androidx.camera.core.ImageProxy

/**
 * Preview settings the glasses app can change at runtime (all strings so the HTTP
 * layer can pass them through untouched).
 *
 *  aspect  : "4:3" | "16:9" | "1:1"  — what the photo will be; the preview crops the same
 *  size    : "large" | "small"       — preview box 192×144 or 160×120 (long side × short side)
 *  quality : "photo" | "soft8" | "soft6"
 *            photo = 16 grey levels as-is
 *            soft8 = 3×3 median + 8 levels, soft6 = 3×3 median + 6 levels
 *            Fewer levels + median remove sensor texture so the host's LZ4 finds runs:
 *            measured on the glasses, one frame costs ≈ 260 ms + 119 ms per compressed KB,
 *            so this is the difference between 1.6 s and ~1 s per frame at 192×144.
 */
data class PreviewSettings(
    val aspect: String = "4:3",
    val size: String = "large",
    val quality: String = "soft6",
) {
    fun ratio(): Pair<Int, Int> = when (aspect) {
        "16:9" -> 16 to 9
        "1:1" -> 1 to 1
        else -> 4 to 3
    }

    fun box(): Pair<Int, Int> = if (size == "small") 160 to 120 else 192 to 144

    fun levels(): Int = when (quality) {
        "soft8" -> 8
        "soft6" -> 6
        else -> 16
    }

    fun median(): Boolean = quality != "photo"

    companion object {
        val ASPECTS = listOf("4:3", "16:9", "1:1")
        val SIZES = listOf("large", "small")
        val QUALITIES = listOf("photo", "soft8", "soft6")
    }
}

/** One processed preview frame, ready to hand to the glasses as-is. */
class Frame(
    val seq: Long,
    val width: Int,
    val height: Int,
    /** "landscape" when width ≥ height, else "portrait" — what the glasses page needs. */
    val orientation: String,
    val png: ByteArray,
    val atMs: Long,
)

/**
 * Luma → glasses-ready PNG. Pure functions on byte arrays; no Bitmap, no allocation churn
 * beyond the small target buffers.
 *
 * Steps: take the Y plane inside the ViewPort crop → area-average downscale to the
 * preview box (in sensor orientation) → rotate upright → stretch contrast (1–99 %) →
 * optional 3×3 median → quantise to N grey levels on the gray4 scale → PNG.
 */
object FramePipeline {

    fun process(image: ImageProxy, settings: PreviewSettings, seq: Long): Frame {
        val plane = image.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val crop: Rect = image.cropRect
        val cw = crop.width()
        val ch = crop.height()
        val rotation = image.imageInfo.rotationDegrees // 0 / 90 / 180 / 270, clockwise

        // Output size: fit the *upright* crop into the preview box.
        val uprightW = if (rotation == 90 || rotation == 270) ch else cw
        val uprightH = if (rotation == 90 || rotation == 270) cw else ch
        val (boxW, boxH) = settings.box()
        val scale = minOf(boxW.toDouble() / uprightW, boxH.toDouble() / uprightH)
        val outW = maxOf(20, Math.round(uprightW * scale).toInt())
        val outH = maxOf(20, Math.round(uprightH * scale).toInt())

        // Downscale in sensor orientation (small buffer), then rotate the small image.
        val sw = if (rotation == 90 || rotation == 270) outH else outW
        val sh = if (rotation == 90 || rotation == 270) outW else outH
        val small = downscale(buf, rowStride, pixelStride, crop, sw, sh)
        val upright = rotate(small, sw, sh, rotation)

        stretchContrast(upright)
        val filtered = if (settings.median()) median3(upright, outW, outH) else upright
        quantize(filtered, settings.levels())

        val png = PngEncoder.encodeGray(outW, outH, filtered)
        return Frame(
            seq = seq,
            width = outW,
            height = outH,
            orientation = if (outW >= outH) "landscape" else "portrait",
            png = png,
            atMs = System.currentTimeMillis(),
        )
    }

    /** Box-filter downscale of the crop region of a Y plane to sw×sh. */
    private fun downscale(
        buf: java.nio.ByteBuffer, rowStride: Int, pixelStride: Int, crop: Rect, sw: Int, sh: Int,
    ): ByteArray {
        val out = ByteArray(sw * sh)
        val cw = crop.width()
        val ch = crop.height()
        // Read the crop rows once into a local array (ByteBuffer.get(int) is slow per pixel).
        val rows = ByteArray(rowStride * ch)
        val base = crop.top * rowStride
        val old = buf.position()
        buf.position(base)
        val avail = minOf(rows.size, buf.remaining())
        buf.get(rows, 0, avail)
        buf.position(old)

        var oy = 0
        while (oy < sh) {
            val y0 = oy * ch / sh
            val y1 = maxOf(y0 + 1, (oy + 1) * ch / sh)
            var ox = 0
            while (ox < sw) {
                val x0 = ox * cw / sw
                val x1 = maxOf(x0 + 1, (ox + 1) * cw / sw)
                var sum = 0
                var n = 0
                var y = y0
                while (y < y1) {
                    val rowOff = y * rowStride + crop.left * pixelStride
                    var x = x0
                    while (x < x1) {
                        val idx = rowOff + x * pixelStride
                        if (idx < avail) {
                            sum += rows[idx].toInt() and 0xFF
                            n++
                        }
                        x++
                    }
                    y++
                }
                out[oy * sw + ox] = (if (n > 0) sum / n else 0).toByte()
                ox++
            }
            oy++
        }
        return out
    }

    /** Rotate a w×h grey image clockwise by 0/90/180/270 degrees. */
    private fun rotate(src: ByteArray, w: Int, h: Int, degrees: Int): ByteArray {
        return when (degrees) {
            90 -> {
                val out = ByteArray(w * h) // result is h×w
                for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = src[y * w + x]
                out
            }
            180 -> {
                val out = ByteArray(w * h)
                for (i in 0 until w * h) out[w * h - 1 - i] = src[i]
                out
            }
            270 -> {
                val out = ByteArray(w * h) // result is h×w
                for (y in 0 until h) for (x in 0 until w) out[(w - 1 - x) * h + y] = src[y * w + x]
                out
            }
            else -> src
        }
    }

    /** Linear stretch so the 1st percentile → 0 and the 99th → 255 (like PIL autocontrast). */
    private fun stretchContrast(px: ByteArray) {
        val hist = IntArray(256)
        for (b in px) hist[b.toInt() and 0xFF]++
        val n = px.size
        val cut = maxOf(1, n / 100)
        var lo = 0
        var acc = 0
        while (lo < 255 && acc + hist[lo] < cut) {
            acc += hist[lo]; lo++
        }
        var hi = 255
        acc = 0
        while (hi > lo && acc + hist[hi] < cut) {
            acc += hist[hi]; hi--
        }
        if (hi <= lo) return
        val span = (hi - lo).toDouble()
        val lut = ByteArray(256)
        for (v in 0..255) {
            val s = ((v - lo) * 255.0 / span).toInt().coerceIn(0, 255)
            lut[v] = s.toByte()
        }
        for (i in px.indices) px[i] = lut[px[i].toInt() and 0xFF]
    }

    /** 3×3 median with edge clamping. Returns a new buffer. */
    private fun median3(src: ByteArray, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h)
        val win = IntArray(9)
        for (y in 0 until h) {
            val ym = maxOf(0, y - 1)
            val yp = minOf(h - 1, y + 1)
            for (x in 0 until w) {
                val xm = maxOf(0, x - 1)
                val xp = minOf(w - 1, x + 1)
                win[0] = src[ym * w + xm].toInt() and 0xFF
                win[1] = src[ym * w + x].toInt() and 0xFF
                win[2] = src[ym * w + xp].toInt() and 0xFF
                win[3] = src[y * w + xm].toInt() and 0xFF
                win[4] = src[y * w + x].toInt() and 0xFF
                win[5] = src[y * w + xp].toInt() and 0xFF
                win[6] = src[yp * w + xm].toInt() and 0xFF
                win[7] = src[yp * w + x].toInt() and 0xFF
                win[8] = src[yp * w + xp].toInt() and 0xFF
                win.sort()
                out[y * w + x] = win[4].toByte()
            }
        }
        return out
    }

    /** Snap to `levels` tones spread over the gray4 scale (index 0..15 → value ×17). */
    private fun quantize(px: ByteArray, levels: Int) {
        val lut = ByteArray(256)
        for (v in 0..255) {
            val idx = if (levels >= 16) v / 16
            else Math.round(minOf(levels - 1, v * levels / 256) * 15.0 / (levels - 1)).toInt()
            lut[v] = (idx * 17).toByte()
        }
        for (i in px.indices) px[i] = lut[px[i].toInt() and 0xFF]
    }
}
