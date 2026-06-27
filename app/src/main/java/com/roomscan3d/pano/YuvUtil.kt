package com.roomscan3d.pano

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max

/** Copies a YUV_420_888 [Image] off the GL thread, then converts to packed RGB. */
object YuvUtil {

    class YuvData(
        val y: ByteArray, val u: ByteArray, val v: ByteArray,
        val yRow: Int, val yPix: Int,
        val uRow: Int, val uPix: Int,
        val vRow: Int, val vPix: Int,
        val w: Int, val h: Int
    )

    /** Must be called while the image is valid (GL thread); copies everything out. */
    fun copy(image: Image): YuvData {
        val p = image.planes
        return YuvData(
            y = copyPlane(p[0].buffer), u = copyPlane(p[1].buffer), v = copyPlane(p[2].buffer),
            yRow = p[0].rowStride, yPix = p[0].pixelStride,
            uRow = p[1].rowStride, uPix = p[1].pixelStride,
            vRow = p[2].rowStride, vPix = p[2].pixelStride,
            w = image.width, h = image.height
        )
    }

    /** Converts to RGB (BT.601), optionally downscaling by an integer [factor]. */
    fun toRgb(d: YuvData, factor: Int): Triple<ByteArray, Int, Int> {
        val outW = d.w / factor
        val outH = d.h / factor
        val rgb = ByteArray(outW * outH * 3)
        var oy = 0
        while (oy < outH) {
            val sy = oy * factor
            val yRowBase = sy * d.yRow
            val uvRowBase = (sy / 2) * d.uRow
            val vvRowBase = (sy / 2) * d.vRow
            var ox = 0
            while (ox < outW) {
                val sx = ox * factor
                val yi = yRowBase + sx * d.yPix
                val uvX = sx / 2
                val ui = uvRowBase + uvX * d.uPix
                val vi = vvRowBase + uvX * d.vPix
                val yv = d.y[yi].toInt() and 0xFF
                val uu = (d.u[ui].toInt() and 0xFF) - 128
                val vv = (d.v[vi].toInt() and 0xFF) - 128
                val r = (yv + 1.402f * vv).toInt().coerceIn(0, 255)
                val g = (yv - 0.344136f * uu - 0.714136f * vv).toInt().coerceIn(0, 255)
                val b = (yv + 1.772f * uu).toInt().coerceIn(0, 255)
                val o = (oy * outW + ox) * 3
                rgb[o] = r.toByte(); rgb[o + 1] = g.toByte(); rgb[o + 2] = b.toByte()
                ox++
            }
            oy++
        }
        return Triple(rgb, outW, outH)
    }

    /** Small upright thumbnail for the in-space capture tile. [rotateDeg] uprights portrait. */
    fun toThumbnailBitmap(d: YuvData, targetW: Int, rotateDeg: Float): Bitmap {
        val factor = max(1, d.w / targetW)
        val (rgb, ow, oh) = toRgb(d, factor)
        val px = IntArray(ow * oh)
        var i = 0
        while (i < ow * oh) {
            val o = i * 3
            val r = rgb[o].toInt() and 0xFF
            val g = rgb[o + 1].toInt() and 0xFF
            val b = rgb[o + 2].toInt() and 0xFF
            px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            i++
        }
        val bmp = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, ow, 0, 0, ow, oh)
        if (rotateDeg == 0f) return bmp
        val m = Matrix().apply { postRotate(rotateDeg) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, ow, oh, m, true)
        if (rotated != bmp) bmp.recycle()
        return rotated
    }

    private fun copyPlane(buffer: ByteBuffer): ByteArray {
        val dup = buffer.duplicate()
        dup.position(0)
        val arr = ByteArray(dup.remaining())
        dup.get(arr)
        return arr
    }
}
