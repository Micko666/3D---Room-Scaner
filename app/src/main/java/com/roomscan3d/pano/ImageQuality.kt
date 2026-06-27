package com.roomscan3d.pano

import kotlin.math.max

/**
 * Lightweight per-frame quality metrics computed from the luminance (Y) plane.
 *
 * Sharpness is the variance of a Laplacian-like response over the central region — the
 * standard, fast blur detector. Higher = sharper. We compare each frame's score against the
 * running median of the session, so "soft" is judged relative to this scene/lighting.
 */
object ImageQuality {

    /** Variance-of-Laplacian sharpness over the central 60% of the frame. */
    fun sharpness(d: YuvUtil.YuvData): Float {
        val w = d.w; val h = d.h
        val x0 = w / 5; val x1 = w * 4 / 5
        val y0 = h / 5; val y1 = h * 4 / 5
        val step = max(1, (x1 - x0) / 180)
        val yArr = d.y; val rs = d.yRow; val ps = d.yPix

        var sum = 0.0; var sum2 = 0.0; var n = 0
        var yy = y0 + step
        while (yy < y1 - step) {
            val rowC = yy * rs
            val rowU = (yy - step) * rs
            val rowD = (yy + step) * rs
            var xx = x0 + step
            while (xx < x1 - step) {
                val c = yArr[rowC + xx * ps].toInt() and 0xFF
                val l = yArr[rowC + (xx - step) * ps].toInt() and 0xFF
                val r = yArr[rowC + (xx + step) * ps].toInt() and 0xFF
                val u = yArr[rowU + xx * ps].toInt() and 0xFF
                val dn = yArr[rowD + xx * ps].toInt() and 0xFF
                val lap = 4 * c - l - r - u - dn
                sum += lap; sum2 += lap.toDouble() * lap; n++
                xx += step
            }
            yy += step
        }
        if (n == 0) return 0f
        val mean = sum / n
        return (sum2 / n - mean * mean).toFloat()
    }
}
