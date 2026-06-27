package com.roomscan3d.data

import android.content.Context
import java.io.File

/** Lists, reads metadata for, and deletes saved 3D scans (.ply) and 360° photos (.jpg). */
class ScanRepository(context: Context) {

    val scansDir: File = File(context.getExternalFilesDir(null), "scans").apply { mkdirs() }
    val panosDir: File = File(context.getExternalFilesDir(null), "panos").apply { mkdirs() }

    fun listScans(): List<ScanItem> {
        val items = ArrayList<ScanItem>()

        scansDir.listFiles { f -> f.extension.equals("ply", true) }?.forEach { f ->
            items.add(
                ScanItem(
                    file = f, type = ScanType.SCAN, name = f.nameWithoutExtension,
                    dateMillis = f.lastModified(), sizeBytes = f.length(),
                    pointCount = readPointCount(f)
                )
            )
        }
        panosDir.listFiles { f -> f.extension.equals("jpg", true) }?.forEach { f ->
            items.add(
                ScanItem(
                    file = f, type = ScanType.PANO, name = f.nameWithoutExtension,
                    dateMillis = f.lastModified(), sizeBytes = f.length(), pointCount = 0
                )
            )
        }
        return items.sortedByDescending { it.dateMillis }
    }

    fun delete(item: ScanItem) {
        item.file.delete()
        if (item.type == ScanType.SCAN && item.obj.exists()) item.obj.delete()
    }

    /** Reads "element vertex N" from the PLY header without loading the whole file. */
    private fun readPointCount(file: File): Int {
        return try {
            file.bufferedReader().use { reader ->
                var line: String?
                var count = 0
                while (reader.readLine().also { line = it } != null) {
                    val l = line!!.trim()
                    if (l.startsWith("element vertex")) {
                        count = l.substringAfterLast(' ').toIntOrNull() ?: 0
                    }
                    if (l == "end_header") break
                }
                count
            }
        } catch (e: Exception) {
            0
        }
    }
}
