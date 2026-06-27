package com.roomscan3d.pano

import kotlin.math.cos
import kotlin.math.sin

/**
 * The set of gravity-aligned world directions the user must aim at to cover the sphere,
 * Street-View style. Each target is a unit vector (Y up). Capturing happens when the
 * camera's forward axis aligns with a target within an angular threshold.
 */
object PanoTargets {

    class Target(val x: Float, val y: Float, val z: Float) {
        @Volatile var captured = false
    }

    /** A horizon ring + two tilted rings + zenith/nadir = good overlapping coverage. */
    fun create(): List<Target> {
        val targets = ArrayList<Target>()
        fun ring(pitchDeg: Float, count: Int, offsetDeg: Float = 0f) {
            val pitch = Math.toRadians(pitchDeg.toDouble())
            val cp = cos(pitch).toFloat()
            val sp = sin(pitch).toFloat()
            for (i in 0 until count) {
                val yaw = Math.toRadians((offsetDeg + i * 360.0 / count))
                val x = cp * sin(yaw).toFloat()
                val z = cp * cos(yaw).toFloat()
                targets.add(Target(x, sp, z))
            }
        }
        ring(0f, 8)            // horizon, every 45°
        ring(35f, 6, 30f)      // upper ring, offset for staggering
        ring(-35f, 6, 30f)     // lower ring
        targets.add(Target(0f, 1f, 0f))   // zenith
        targets.add(Target(0f, -1f, 0f))  // nadir
        return targets
    }
}
