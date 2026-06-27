package com.roomscan3d.ar

import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteOrder

/**
 * Turns an ARCore **raw** depth frame into colored, world-space 3D points.
 *
 * Raw Depth (vs. full Depth) is Google's recommended source for 3D reconstruction:
 * higher per-pixel accuracy, ~half the compute, and a matching confidence image so we
 * can discard unreliable samples. See developers.google.com/ar/develop/java/depth/raw-depth.
 *
 * Pipeline per captured frame:
 *   1. Acquire raw depth (mm) + confidence (Y8) + the YUV camera image.
 *   2. Drop low-confidence pixels.
 *   3. Unproject each depth pixel through the (scaled) intrinsics into camera space.
 *   4. Transform into world space via the ARCore camera pose.
 *   5. Sample the matching camera pixel for per-point RGB color.
 *
 * [capture] runs on the GL thread; [process] is heavy and runs on a worker thread.
 */
object DepthProcessor {

    /** Immutable copy of one frame's data, safe to hand to a background thread. */
    class CapturedFrame(
        val depth: ShortArray, val depthW: Int, val depthH: Int,
        val conf: ByteArray, val confRowStride: Int, val confPixelStride: Int,
        val y: ByteArray, val u: ByteArray, val v: ByteArray,
        val yRowStride: Int, val yPixelStride: Int,
        val uRowStride: Int, val uPixelStride: Int,
        val vRowStride: Int, val vPixelStride: Int,
        val imgW: Int, val imgH: Int,
        val fx: Float, val fy: Float, val cx: Float, val cy: Float,
        val poseMatrix: FloatArray, // 4x4 column-major, camera -> world
        val timestamp: Long
    )

    /**
     * Acquires + copies the current frame's raw depth.
     * Returns null if depth/image isn't ready, or if the depth is just a reprojection of
     * the previous frame (same timestamp as [lastTimestamp]) — no point re-fusing it.
     */
    fun capture(frame: Frame, lastTimestamp: Long): CapturedFrame? {
        val depthImage = try {
            frame.acquireRawDepthImage16Bits()
        } catch (e: NotYetAvailableException) {
            return null
        }
        try {
            if (depthImage.timestamp == lastTimestamp) return null // reprojected, not new

            val confImage = try {
                frame.acquireRawDepthConfidenceImage()
            } catch (e: NotYetAvailableException) {
                return null
            }
            try {
                val cameraImage = try {
                    frame.acquireCameraImage()
                } catch (e: NotYetAvailableException) {
                    return null
                }
                try {
                    val dw = depthImage.width
                    val dh = depthImage.height
                    val dPlane = depthImage.planes[0]
                    val dRowStride = dPlane.rowStride
                    val dBuf = dPlane.buffer.order(ByteOrder.LITTLE_ENDIAN)
                    val depthArr = ShortArray(dw * dh)
                    for (yy in 0 until dh) {
                        val rowStart = yy * dRowStride
                        val outRow = yy * dw
                        for (xx in 0 until dw) {
                            depthArr[outRow + xx] = dBuf.getShort(rowStart + xx * 2)
                        }
                    }

                    val cPlane = confImage.planes[0]
                    val confArr = copyPlane(cPlane.buffer)

                    val planes = cameraImage.planes
                    val yPlane = planes[0]
                    val uPlane = planes[1]
                    val vPlane = planes[2]
                    val yArr = copyPlane(yPlane.buffer)
                    val uArr = copyPlane(uPlane.buffer)
                    val vArr = copyPlane(vPlane.buffer)

                    val intr = frame.camera.imageIntrinsics
                    val focal = intr.focalLength
                    val principal = intr.principalPoint
                    val dims = intr.imageDimensions

                    val pose = frame.camera.pose
                    val poseMatrix = FloatArray(16)
                    pose.toMatrix(poseMatrix, 0)

                    return CapturedFrame(
                        depth = depthArr, depthW = dw, depthH = dh,
                        conf = confArr, confRowStride = cPlane.rowStride,
                        confPixelStride = cPlane.pixelStride,
                        y = yArr, u = uArr, v = vArr,
                        yRowStride = yPlane.rowStride, yPixelStride = yPlane.pixelStride,
                        uRowStride = uPlane.rowStride, uPixelStride = uPlane.pixelStride,
                        vRowStride = vPlane.rowStride, vPixelStride = vPlane.pixelStride,
                        imgW = dims[0], imgH = dims[1],
                        fx = focal[0], fy = focal[1], cx = principal[0], cy = principal[1],
                        poseMatrix = poseMatrix,
                        timestamp = depthImage.timestamp
                    )
                } finally {
                    cameraImage.close()
                }
            } finally {
                confImage.close()
            }
        } finally {
            depthImage.close()
        }
    }

    /**
     * Unprojects + colors every confident depth sample and feeds the result into [store].
     * @param minConfidence 0..255 (Y8); samples below this are skipped.
     * @return number of points added.
     */
    fun process(
        cf: CapturedFrame,
        store: PointCloudStore,
        minDepthM: Float = 0.3f,
        maxDepthM: Float = 8.0f,
        minConfidence: Int = 130,
        stride: Int = 1
    ): Int {
        val sx = cf.depthW.toFloat() / cf.imgW
        val sy = cf.depthH.toFloat() / cf.imgH
        val fx = cf.fx * sx
        val fy = cf.fy * sy
        val cx = cf.cx * sx
        val cy = cf.cy * sy
        val m = cf.poseMatrix

        val colorSx = cf.imgW.toFloat() / cf.depthW
        val colorSy = cf.imgH.toFloat() / cf.depthH

        var added = 0
        var dy = 0
        while (dy < cf.depthH) {
            val rowBase = dy * cf.depthW
            val confRow = dy * cf.confRowStride
            var dx = 0
            while (dx < cf.depthW) {
                // Confidence gate.
                val confIdx = confRow + dx * cf.confPixelStride
                val conf = if (confIdx in 0 until cf.conf.size) cf.conf[confIdx].toInt() and 0xFF else 0
                if (conf >= minConfidence) {
                    val raw = cf.depth[rowBase + dx].toInt() and 0xFFFF
                    if (raw != 0) {
                        val z = raw / 1000f
                        if (z in minDepthM..maxDepthM) {
                            // Camera-space (ARCore: +X right, +Y up, -Z forward).
                            val px = (dx - cx) * z / fx
                            val py = (cy - dy) * z / fy
                            val pz = -z
                            val wx = m[0] * px + m[4] * py + m[8] * pz + m[12]
                            val wy = m[1] * px + m[5] * py + m[9] * pz + m[13]
                            val wz = m[2] * px + m[6] * py + m[10] * pz + m[14]

                            val ix = (dx * colorSx).toInt().coerceIn(0, cf.imgW - 1)
                            val iy = (dy * colorSy).toInt().coerceIn(0, cf.imgH - 1)

                            val yIndex = iy * cf.yRowStride + ix * cf.yPixelStride
                            val uvX = ix / 2
                            val uvY = iy / 2
                            val uIndex = uvY * cf.uRowStride + uvX * cf.uPixelStride
                            val vIndex = uvY * cf.vRowStride + uvX * cf.vPixelStride
                            val yv = if (yIndex in 0 until cf.y.size) cf.y[yIndex].toInt() and 0xFF else 0
                            val uu = (if (uIndex in 0 until cf.u.size) cf.u[uIndex].toInt() and 0xFF else 128) - 128
                            val vv = (if (vIndex in 0 until cf.v.size) cf.v[vIndex].toInt() and 0xFF else 128) - 128
                            val r = (yv + 1.402f * vv) / 255f
                            val g = (yv - 0.344136f * uu - 0.714136f * vv) / 255f
                            val b = (yv + 1.772f * uu) / 255f

                            store.addPoint(
                                wx, wy, wz,
                                r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f)
                            )
                            added++
                        }
                    }
                }
                dx += stride
            }
            dy += stride
        }
        return added
    }

    private fun copyPlane(buffer: java.nio.ByteBuffer): ByteArray {
        val dup = buffer.duplicate()
        dup.position(0)
        val arr = ByteArray(dup.remaining())
        dup.get(arr)
        return arr
    }
}
