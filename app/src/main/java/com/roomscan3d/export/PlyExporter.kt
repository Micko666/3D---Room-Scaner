package com.roomscan3d.export

import com.roomscan3d.ar.PointCloudStore
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Writes the point cloud as a binary little-endian PLY with per-vertex RGB.
 *
 * PLY is the most robust interchange format for colored point clouds:
 *   - Unreal: "LiDAR Point Cloud" plugin imports .ply directly.
 *   - Unity:  the free "Pcx" package imports .ply point clouds.
 *   - Open3D / MeshLab / CloudCompare / Blender all read it for meshing.
 */
object PlyExporter {

    fun write(file: File, store: PointCloudStore) {
        val count = store.size
        BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
            val header = buildString {
                append("ply\n")
                append("format binary_little_endian 1.0\n")
                append("comment Created by RoomScan 3D (ARCore depth)\n")
                append("element vertex ").append(count).append('\n')
                append("property float x\n")
                append("property float y\n")
                append("property float z\n")
                append("property uchar red\n")
                append("property uchar green\n")
                append("property uchar blue\n")
                append("end_header\n")
            }
            out.write(header.toByteArray(Charsets.US_ASCII))

            val rec = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN)
            store.forEachPoint { x, y, z, r, g, b ->
                rec.clear()
                rec.putFloat(x).putFloat(y).putFloat(z)
                rec.put(r.toByte()).put(g.toByte()).put(b.toByte())
                out.write(rec.array(), 0, 15)
            }
        }
    }
}
