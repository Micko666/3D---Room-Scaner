package com.roomscan3d.data

import java.io.File

enum class ScanType { SCAN, PANO }

/** One saved item: a 3D scan (.ply, with sibling .obj) or a 360° photo (.jpg). */
data class ScanItem(
    val file: File,
    val type: ScanType,
    val name: String,
    val dateMillis: Long,
    val sizeBytes: Long,
    val pointCount: Int   // SCAN only; 0 for panos
) {
    val obj: File get() = File(file.parentFile, file.nameWithoutExtension + ".obj")
}
