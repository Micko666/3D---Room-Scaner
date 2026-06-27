package com.roomscan3d.ar

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe voxel-hashed accumulation of the scanned point cloud.
 *
 * Every incoming depth point is snapped to a voxel grid (default 1 cm). Points falling in
 * the same voxel are merged: positions and colors are averaged. This bounds memory, removes
 * duplicate observations of the same surface, and denoises color — the same strategy
 * Polycam-style scanners use for live fusion.
 */
class PointCloudStore(var voxelSize: Float = 0.01f) {

    private class Voxel {
        var sumX = 0f; var sumY = 0f; var sumZ = 0f
        var sumR = 0f; var sumG = 0f; var sumB = 0f
        var count = 0
    }

    private val map = ConcurrentHashMap<Long, Voxel>()

    val size: Int get() = map.size

    fun clear() = map.clear()

    /** Colors are 0..1 floats. */
    fun addPoint(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float) {
        val inv = 1f / voxelSize
        val xi = Math.floor((x * inv).toDouble()).toInt()
        val yi = Math.floor((y * inv).toDouble()).toInt()
        val zi = Math.floor((z * inv).toDouble()).toInt()
        val key = pack(xi, yi, zi)
        map.compute(key) { _, existing ->
            val v = existing ?: Voxel()
            v.sumX += x; v.sumY += y; v.sumZ += z
            v.sumR += r; v.sumG += g; v.sumB += b
            v.count++
            v
        }
    }

    /**
     * Builds an interleaved [x,y,z,r,g,b] snapshot for rendering.
     * If the cloud is larger than [maxPoints], it is uniformly subsampled.
     */
    fun snapshot(maxPoints: Int): Pair<FloatBuffer, Int> {
        val entries = map.values.toList()
        val total = entries.size
        val step = if (total > maxPoints) total / maxPoints else 1
        val outCount = if (step <= 1) total else (total + step - 1) / step
        val buf = ByteBuffer.allocateDirect(outCount * 6 * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        var written = 0
        var i = 0
        while (i < total && written < outCount) {
            val v = entries[i]
            val inv = 1f / v.count
            buf.put(v.sumX * inv); buf.put(v.sumY * inv); buf.put(v.sumZ * inv)
            buf.put(v.sumR * inv); buf.put(v.sumG * inv); buf.put(v.sumB * inv)
            written++
            i += step
        }
        buf.position(0)
        return buf to written
    }

    /** Streams averaged points for export. Colors emitted as 0..255 ints. */
    inline fun forEachPoint(crossinline action: (x: Float, y: Float, z: Float, r: Int, g: Int, b: Int) -> Unit) {
        forEachInternal { x, y, z, r, g, b ->
            action(
                x, y, z,
                (r * 255f).toInt().coerceIn(0, 255),
                (g * 255f).toInt().coerceIn(0, 255),
                (b * 255f).toInt().coerceIn(0, 255)
            )
        }
    }

    /** Internal iterator over averaged float points (colors 0..1). */
    fun forEachInternal(action: (Float, Float, Float, Float, Float, Float) -> Unit) {
        for (v in map.values) {
            val inv = 1f / v.count
            action(
                v.sumX * inv, v.sumY * inv, v.sumZ * inv,
                v.sumR * inv, v.sumG * inv, v.sumB * inv
            )
        }
    }

    private fun pack(xi: Int, yi: Int, zi: Int): Long {
        // 21 signed bits per axis → range ±1,048,575 voxels (±10 km at 1 cm).
        val x = (xi.toLong() and 0x1FFFFF)
        val y = (yi.toLong() and 0x1FFFFF)
        val z = (zi.toLong() and 0x1FFFFF)
        return (x shl 42) or (y shl 21) or z
    }
}
