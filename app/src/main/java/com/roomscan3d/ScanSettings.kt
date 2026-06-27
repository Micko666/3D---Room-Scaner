package com.roomscan3d

import android.content.Context

/**
 * Persisted scan-quality settings. Backed by SharedPreferences so choices survive restarts.
 *
 * Presets tune the trade-off between detail and speed:
 *   FAST     — 2 cm voxels, lenient confidence, every 2nd pixel  (big rooms, weaker phones)
 *   BALANCED — 1 cm voxels, medium confidence, every pixel       (default)
 *   HIGH     — 0.5 cm voxels, strict confidence, every pixel     (small detailed scenes)
 */
class ScanSettings(context: Context) {

    private val prefs = context.getSharedPreferences("scan_settings", Context.MODE_PRIVATE)

    enum class Quality(
        val label: String,
        val voxelSizeM: Float,
        val minConfidence: Int,
        val stride: Int
    ) {
        FAST("Fast", 0.02f, 100, 2),
        BALANCED("Balanced", 0.01f, 130, 1),
        HIGH("High detail", 0.005f, 160, 1)
    }

    var quality: Quality
        get() = Quality.entries[prefs.getInt(KEY_QUALITY, Quality.BALANCED.ordinal)
            .coerceIn(0, Quality.entries.size - 1)]
        set(value) = prefs.edit().putInt(KEY_QUALITY, value.ordinal).apply()

    /** Maximum scan range in meters (0.3 .. this). */
    var maxDepthM: Float
        get() = prefs.getFloat(KEY_MAX_DEPTH, 6.0f)
        set(value) = prefs.edit().putFloat(KEY_MAX_DEPTH, value).apply()

    /** On-screen point size for the live preview. */
    var pointSize: Float
        get() = prefs.getFloat(KEY_POINT_SIZE, 6.0f)
        set(value) = prefs.edit().putFloat(KEY_POINT_SIZE, value).apply()

    companion object {
        private const val KEY_QUALITY = "quality"
        private const val KEY_MAX_DEPTH = "max_depth"
        private const val KEY_POINT_SIZE = "point_size"
    }
}
