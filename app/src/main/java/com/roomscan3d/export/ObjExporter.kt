package com.roomscan3d.export

import com.roomscan3d.ar.PointCloudStore
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter

/**
 * Writes the point cloud as an OBJ where each point is a vertex carrying RGB color
 * (the widely-supported "v x y z r g b" vertex-color extension).
 *
 * OBJ is handy for a quick look in Blender/MeshLab, but PLY is preferred for the
 * meshing step. A real surface mesh comes from tools/reconstruct.py.
 */
object ObjExporter {

    fun write(file: File, store: PointCloudStore) {
        BufferedWriter(FileWriter(file), 1 shl 16).use { w ->
            w.write("# RoomScan 3D point cloud (vertex colors)\n")
            w.write("o RoomScan\n")
            store.forEachInternal { x, y, z, r, g, b ->
                w.write("v ")
                w.write(fmt(x)); w.write(" ")
                w.write(fmt(y)); w.write(" ")
                w.write(fmt(z)); w.write(" ")
                w.write(fmt(r)); w.write(" ")
                w.write(fmt(g)); w.write(" ")
                w.write(fmt(b))
                w.write("\n")
            }
        }
    }

    private fun fmt(v: Float): String = String.format(java.util.Locale.US, "%.4f", v)
}
