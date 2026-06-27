package com.roomscan3d.viewer

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Loads a binary little-endian PLY (x,y,z float + r,g,b uchar — the format PlyExporter
 * writes) back into an interleaved [x,y,z,r,g,b] FloatBuffer for rendering, plus the
 * centroid and bounding radius so the viewer can auto-frame the model.
 *
 * Clouds larger than [maxPoints] are uniformly subsampled to keep rendering smooth.
 */
object PlyReader {

    class Cloud(
        val buffer: FloatBuffer,
        val count: Int,
        val cx: Float, val cy: Float, val cz: Float,
        val radius: Float
    )

    fun load(file: File, maxPoints: Int = 2_000_000): Cloud {
        BufferedInputStream(FileInputStream(file), 1 shl 16).use { input ->
            val total = readHeader(input)
            val step = if (total > maxPoints) total / maxPoints else 1
            val outCount = if (step <= 1) total else (total + step - 1) / step

            val buf = ByteBuffer.allocateDirect(outCount * 6 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()

            val rec = ByteArray(15)
            val bb = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN)
            var sumX = 0.0; var sumY = 0.0; var sumZ = 0.0
            var written = 0
            var i = 0
            while (i < total) {
                if (!readFully(input, rec)) break
                if (i % step == 0 && written < outCount) {
                    val x = bb.getFloat(0); val y = bb.getFloat(4); val z = bb.getFloat(8)
                    val r = (rec[12].toInt() and 0xFF) / 255f
                    val g = (rec[13].toInt() and 0xFF) / 255f
                    val b = (rec[14].toInt() and 0xFF) / 255f
                    buf.put(x); buf.put(y); buf.put(z)
                    buf.put(r); buf.put(g); buf.put(b)
                    sumX += x; sumY += y; sumZ += z
                    written++
                }
                i++
            }

            val cx = if (written > 0) (sumX / written).toFloat() else 0f
            val cy = if (written > 0) (sumY / written).toFloat() else 0f
            val cz = if (written > 0) (sumZ / written).toFloat() else 0f

            // Bounding radius around centroid.
            var radius = 0f
            buf.position(0)
            for (k in 0 until written) {
                val x = buf.get(k * 6); val y = buf.get(k * 6 + 1); val z = buf.get(k * 6 + 2)
                val dx = x - cx; val dy = y - cy; val dz = z - cz
                val d = dx * dx + dy * dy + dz * dz
                if (d > radius) radius = d
            }
            radius = Math.sqrt(radius.toDouble()).toFloat().coerceAtLeast(0.5f)

            buf.position(0)
            return Cloud(buf, written, cx, cy, cz, radius)
        }
    }

    /** Parses the ASCII header, returns the vertex count. Leaves stream at body start. */
    private fun readHeader(input: BufferedInputStream): Int {
        var count = 0
        val line = StringBuilder()
        while (true) {
            line.setLength(0)
            var c = input.read()
            if (c == -1) break
            while (c != -1 && c != '\n'.code) {
                if (c != '\r'.code) line.append(c.toChar())
                c = input.read()
            }
            val l = line.toString().trim()
            if (l.startsWith("element vertex")) {
                count = l.substringAfterLast(' ').toIntOrNull() ?: 0
            }
            if (l == "end_header") break
        }
        return count
    }

    private fun readFully(input: BufferedInputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }
}
