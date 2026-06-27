package com.roomscan3d.pano

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Stitches captured frames into an equirectangular 360° image.
 *
 * Because every frame carries its exact camera->world orientation (from ARCore), we don't
 * need feature matching: each frame's pixels are forward-projected onto the sphere via
 * their world ray direction, then written to the lon/lat canvas. Overlaps are blended with
 * a feather weight that fades toward each frame's edges, hiding the seams.
 */
object PanoStitcher {

    /** @return equirectangular bitmap (2:1). [onProgress] gets 0..1. */
    fun stitch(
        shots: List<CapturedShot>,
        width: Int = 2048,
        onProgress: (Float) -> Unit = {}
    ): Bitmap {
        val w = width
        val h = width / 2
        val n = w * h
        val accR = FloatArray(n)
        val accG = FloatArray(n)
        val accB = FloatArray(n)
        val accW = FloatArray(n)

        val twoPi = (2.0 * PI).toFloat()
        val pi = PI.toFloat()

        for ((si, shot) in shots.withIndex()) {
            val r = shot.rot
            val sw = shot.w
            val sh = shot.h
            val fx = shot.fx; val fy = shot.fy; val cx = shot.cx; val cy = shot.cy
            val halfW = sw * 0.5f
            val halfH = sh * 0.5f
            val step = if (sw > 1100) 2 else 1

            var py = 0
            while (py < sh) {
                val ry0 = (cy - py) / fy
                val fwy = 1f - abs(py - cy) / halfH
                val base = py * sw
                var px = 0
                while (px < sw) {
                    val rx0 = (px - cx) / fx
                    var rx = rx0; var ry = ry0; var rz = -1f
                    val inv = 1f / sqrt(rx * rx + ry * ry + rz * rz)
                    rx *= inv; ry *= inv; rz *= inv

                    // world = R * ray (R columns are camera axes in world)
                    val wx = rx * r[0] + ry * r[3] + rz * r[6]
                    val wy = rx * r[1] + ry * r[4] + rz * r[7]
                    val wz = rx * r[2] + ry * r[5] + rz * r[8]

                    val lon = atan2(wx, wz)
                    val lat = asin(wy.coerceIn(-1f, 1f))
                    var u = ((lon / twoPi) + 0.5f) * w
                    var v = (0.5f - lat / pi) * h
                    var ui = u.toInt(); var vi = v.toInt()
                    if (ui < 0) ui += w; if (ui >= w) ui -= w
                    if (vi < 0) vi = 0; if (vi >= h) vi = h - 1

                    val fwx = 1f - abs(px - cx) / halfW
                    var wgt = fwx.coerceAtLeast(0f) * fwy.coerceAtLeast(0f)
                    wgt *= wgt

                    val o = (base + px) * 3
                    val cr = (shot.rgb[o].toInt() and 0xFF).toFloat()
                    val cg = (shot.rgb[o + 1].toInt() and 0xFF).toFloat()
                    val cb = (shot.rgb[o + 2].toInt() and 0xFF).toFloat()

                    val idx = vi * w + ui
                    accR[idx] += cr * wgt
                    accG[idx] += cg * wgt
                    accB[idx] += cb * wgt
                    accW[idx] += wgt

                    px += step
                }
                py += step
            }
            onProgress((si + 1f) / shots.size * 0.9f)
        }

        val pixels = IntArray(n)
        for (i in 0 until n) {
            val wgt = accW[i]
            if (wgt > 0f) {
                val r = (accR[i] / wgt).toInt().coerceIn(0, 255)
                val g = (accG[i] / wgt).toInt().coerceIn(0, 255)
                val b = (accB[i] / wgt).toInt().coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            } else {
                pixels[i] = 0xFF101418.toInt() // uncovered → dark gray
            }
        }
        onProgress(1f)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }
}
