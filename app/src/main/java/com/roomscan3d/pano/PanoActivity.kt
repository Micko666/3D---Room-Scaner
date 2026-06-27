package com.roomscan3d.pano

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.UnavailableException
import com.roomscan3d.databinding.ActivityPanoBinding
import com.roomscan3d.render.BackgroundRenderer
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

class PanoActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityPanoBinding
    private var session: Session? = null
    private var installRequested = false

    private val backgroundRenderer = BackgroundRenderer()
    private val tileRenderer = TileRenderer()
    private val targets = PanoTargets.create()
    private val n = targets.size

    private val shots = arrayOfNulls<CapturedShot>(n)
    private val sharp = FloatArray(n)
    private val soft = BooleanArray(n)
    private val tileCenter = arrayOfNulls<FloatArray>(n)
    private val captured = AtomicInteger(0)
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile private var building = false

    // Capture state
    private var holdMs = 0f
    private var prevFx = 0f; private var prevFy = 0f; private var prevFz = 0f
    private var havePrevF = false
    private var lastFrameMs = 0L

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private val poseMatrix = FloatArray(16)
    @Volatile private var mvpSnapshot = FloatArray(16)
    @Volatile private var vpW = 0
    @Volatile private var vpH = 0
    private var viewportChanged = false

    // Touch (tap to redo a tile)
    private var downX = 0f; private var downY = 0f; private var downT = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPanoBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.glSurfaceView.apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@PanoActivity)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        binding.glSurfaceView.setOnTouchListener { _, e -> onTouch(e) }
        binding.closeBtn.setOnClickListener { confirmClose() }
        binding.createButton.setOnClickListener { onCreatePressed() }
        binding.createButton.alpha = 0.45f
        updateProgress()
    }

    override fun onResume() {
        super.onResume()
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> { installRequested = true; return }
                    ArCoreApk.InstallStatus.INSTALLED -> {}
                }
                session = Session(this).also {
                    selectBestCameraConfig(it)
                    val config = Config(it)
                    config.depthMode = Config.DepthMode.DISABLED
                    config.focusMode = Config.FocusMode.AUTO
                    config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    config.planeFindingMode = Config.PlaneFindingMode.DISABLED
                    it.configure(config)
                }
            } catch (e: UnavailableException) {
                Toast.makeText(this, "ARCore unavailable: ${e.message}", Toast.LENGTH_LONG).show(); finish(); return
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to start AR: ${e.message}", Toast.LENGTH_LONG).show(); finish(); return
            }
        }
        try {
            session?.resume()
        } catch (e: CameraNotAvailableException) {
            Toast.makeText(this, "Camera not available.", Toast.LENGTH_LONG).show(); session = null; return
        }
        binding.glSurfaceView.onResume()
    }

    override fun onPause() { super.onPause(); binding.glSurfaceView.onPause(); session?.pause() }

    override fun onDestroy() { worker.shutdownNow(); session?.close(); session = null; super.onDestroy() }

    private fun selectBestCameraConfig(session: Session) {
        try {
            val configs = session.getSupportedCameraConfigs(CameraConfigFilter(session))
            var best = configs.firstOrNull(); var bestArea = 0
            for (c in configs) {
                val area = c.imageSize.width * c.imageSize.height
                if (area in (bestArea + 1)..(1920 * 1440)) { bestArea = area; best = c }
            }
            if (best != null) session.cameraConfig = best
        } catch (e: Exception) { /* default */ }
    }

    private fun confirmClose() {
        if (captured.get() == 0 || building) { finish(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Discard 360° photo?")
            .setMessage("You captured ${captured.get()} frames.")
            .setNegativeButton("Keep capturing", null)
            .setPositiveButton("Discard") { _, _ -> finish() }
            .show()
    }

    // ---- Touch: tap a pinned card to recapture it ----
    @SuppressLint("ClickableViewAccessibility")
    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downT = SystemClock.uptimeMillis() }
            MotionEvent.ACTION_UP -> {
                val moved = kotlin.math.hypot(e.x - downX, e.y - downY)
                if (moved < 24f && SystemClock.uptimeMillis() - downT < 300) handleTap(e.x, e.y)
            }
        }
        return true
    }

    private fun handleTap(tx: Float, ty: Float) {
        val m = mvpSnapshot; val w = vpW; val h = vpH
        var bestIdx = -1; var bestD = 50f * resources.displayMetrics.density
        for (i in 0 until n) {
            val c = tileCenter[i] ?: continue
            val cw = m[3] * c[0] + m[7] * c[1] + m[11] * c[2] + m[15]
            if (cw <= 0f) continue
            val sx = ((m[0] * c[0] + m[4] * c[1] + m[8] * c[2] + m[12]) / cw * 0.5f + 0.5f) * w
            val sy = (0.5f - (m[1] * c[0] + m[5] * c[1] + m[9] * c[2] + m[13]) / cw * 0.5f) * h
            val dist = kotlin.math.hypot(tx - sx, ty - sy)
            if (dist < bestD) { bestD = dist; bestIdx = i }
        }
        if (bestIdx >= 0) rearm(bestIdx)
    }

    private fun rearm(idx: Int) {
        if (shots[idx] == null) return
        shots[idx] = null; sharp[idx] = 0f; soft[idx] = false; tileCenter[idx] = null
        targets[idx].captured = false
        tileRenderer.removeTile(idx)
        captured.decrementAndGet()
        runOnUiThread {
            updateProgress()
            Toast.makeText(this, "Recapture that spot", Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Renderer ----
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.03f, 0.04f, 0.06f, 1f)
        backgroundRenderer.createOnGlThread()
        tileRenderer.createOnGlThread()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        vpW = width; vpH = height; viewportChanged = true
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val session = this.session ?: return
        session.setCameraTextureName(backgroundRenderer.textureId)
        if (viewportChanged) { session.setDisplayGeometry(displayRotation(), vpW, vpH); viewportChanged = false }

        val frame: Frame = try { session.update() } catch (e: CameraNotAvailableException) { return }
        val camera = frame.camera

        backgroundRenderer.updateTexCoords(frame)
        backgroundRenderer.draw()

        if (camera.trackingState != TrackingState.TRACKING) {
            binding.overlay.update(FloatArray(0), 0f, false, Float.NaN)
            return
        }

        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        camera.getViewMatrix(view, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)
        mvpSnapshot = mvp.copyOf()
        camera.pose.toMatrix(poseMatrix, 0)
        val m = poseMatrix

        tileRenderer.draw(mvp)

        val fwdX = -m[8]; val fwdY = -m[9]; val fwdZ = -m[10]
        val eyeX = m[12]; val eyeY = m[13]; val eyeZ = m[14]
        val rightX = m[0]; val rightY = m[1]; val rightZ = m[2]
        val upX = m[4]; val upY = m[5]; val upZ = m[6]

        // Frame timing + angular speed
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.1f)
        lastFrameMs = now
        var angSpeed = 0f
        if (havePrevF) {
            val dotp = (fwdX * prevFx + fwdY * prevFy + fwdZ * prevFz).coerceIn(-1f, 1f)
            angSpeed = acos(dotp) / dt
        }
        prevFx = fwdX; prevFy = fwdY; prevFz = fwdZ; havePrevF = true

        // Nearest uncaptured target
        var bestDot = -2f; var bestIdx = -1
        for (i in 0 until n) {
            if (targets[i].captured) continue
            val t = targets[i]
            val d = fwdX * t.x + fwdY * t.y + fwdZ * t.z
            if (d > bestDot) { bestDot = d; bestIdx = i }
        }

        // Hold-to-capture with slow-down guard
        var warnSlow = false
        if (!building && bestIdx >= 0 && bestDot >= ALIGN_COS) {
            if (angSpeed > SLOW_THRESH) { warnSlow = true; holdMs = 0f }
            else {
                holdMs += dt * 1000f
                if (holdMs >= HOLD_MS) { holdMs = 0f; captureShot(frame, bestIdx, eyeX, eyeY, eyeZ, fwdX, fwdY, fwdZ) }
            }
        } else holdMs = 0f
        val holdProgress = (holdMs / HOLD_MS).coerceIn(0f, 1f)

        // Projected dots for the overlay
        val out = ArrayList<Float>(n * 3)
        for (i in 0 until n) {
            if (targets[i].captured) continue
            val t = targets[i]
            val wx = eyeX + t.x; val wy = eyeY + t.y; val wz = eyeZ + t.z
            val cw = mvp[3] * wx + mvp[7] * wy + mvp[11] * wz + mvp[15]
            if (cw <= 0f) continue
            val ndcX = (mvp[0] * wx + mvp[4] * wy + mvp[8] * wz + mvp[12]) / cw
            val ndcY = (mvp[1] * wx + mvp[5] * wy + mvp[9] * wz + mvp[13]) / cw
            if (ndcX < -1.15f || ndcX > 1.15f || ndcY < -1.15f || ndcY > 1.15f) continue
            val sx = (ndcX * 0.5f + 0.5f) * vpW
            val sy = (0.5f - ndcY * 0.5f) * vpH
            out.add(sx); out.add(sy); out.add(if (i == bestIdx && bestDot >= NEAR_COS) 1f else 0f)
        }

        // Arrow to the next target when it's away from the centre
        var arrow = Float.NaN
        if (bestIdx >= 0 && bestDot < ARROW_COS) {
            val t = targets[bestIdx]
            val rc = t.x * rightX + t.y * rightY + t.z * rightZ
            val uc = t.x * upX + t.y * upY + t.z * upZ
            arrow = atan2(uc, rc)
        }

        binding.overlay.update(out.toFloatArray(), holdProgress, warnSlow, arrow)
    }

    private fun captureShot(frame: Frame, idx: Int, ex: Float, ey: Float, ez: Float, dx: Float, dy: Float, dz: Float) {
        val image = try { frame.acquireCameraImage() } catch (e: NotYetAvailableException) { return }
        val yuv = try { YuvUtil.copy(image) } finally { image.close() }
        targets[idx].captured = true

        val intr = frame.camera.imageIntrinsics
        val focal = intr.focalLength; val principal = intr.principalPoint
        val mm = poseMatrix
        val rot = floatArrayOf(mm[0], mm[1], mm[2], mm[4], mm[5], mm[6], mm[8], mm[9], mm[10])
        val factor = if (yuv.w > 1280) 2 else 1

        binding.overlay.flash()
        val count = captured.incrementAndGet()

        worker.execute {
            val (rgb, ow, oh) = YuvUtil.toRgb(yuv, factor)
            shots[idx] = CapturedShot(rgb, ow, oh, focal[0] / factor, focal[1] / factor,
                principal[0] / factor, principal[1] / factor, rot)
            sharp[idx] = ImageQuality.sharpness(yuv)
            val thumb: Bitmap = YuvUtil.toThumbnailBitmap(yuv, 140, THUMB_ROT)
            val corners = cardCorners(ex, ey, ez, dx, dy, dz)
            tileCenter[idx] = floatArrayOf(ex + dx * CARD_R, ey + dy * CARD_R, ez + dz * CARD_R)
            recomputeSoft()
            tileRenderer.addTile(idx, thumb, corners, soft[idx])
        }

        runOnUiThread {
            binding.createButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            updateProgress()
            if (count >= MIN_FOR_DONE) { binding.createButton.isEnabled = true; binding.createButton.alpha = 1f }
            if (count >= n) onCreatePressed()
        }
    }

    /** Card geometry: gravity-upright, facing the panorama centre, at radius CARD_R along dir. */
    private fun cardCorners(ex: Float, ey: Float, ez: Float, dx: Float, dy: Float, dz: Float): FloatArray {
        val nx = -dx; val ny = -dy; val nz = -dz
        var ux = 0f; var uy = 1f; var uz = 0f
        if (kotlin.math.abs(dy) > 0.85f) { ux = 0f; uy = 0f; uz = 1f }
        // right = normalize(cross(up, normal))
        var rx = uy * nz - uz * ny; var ry = uz * nx - ux * nz; var rz = ux * ny - uy * nx
        var rl = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-4f); rx /= rl; ry /= rl; rz /= rl
        // up' = cross(normal, right)
        var vx = ny * rz - nz * ry; var vy = nz * rx - nx * rz; var vz = nx * ry - ny * rx
        val vl = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-4f); vx /= vl; vy /= vl; vz /= vl

        val cx = ex + dx * CARD_R; val cy = ey + dy * CARD_R; val cz = ez + dz * CARD_R
        val hw = CARD_HW; val hh = CARD_HH
        // TL, TR, BL, BR
        return floatArrayOf(
            cx - rx * hw + vx * hh, cy - ry * hw + vy * hh, cz - rz * hw + vz * hh,
            cx + rx * hw + vx * hh, cy + ry * hw + vy * hh, cz + rz * hw + vz * hh,
            cx - rx * hw - vx * hh, cy - ry * hw - vy * hh, cz - rz * hw - vz * hh,
            cx + rx * hw - vx * hh, cy + ry * hw - vy * hh, cz + rz * hw - vz * hh
        )
    }

    /** Flag frames whose sharpness is well below the session median as "soft". */
    private fun recomputeSoft() {
        val vals = ArrayList<Float>()
        for (i in 0 until n) if (shots[i] != null) vals.add(sharp[i])
        if (vals.size < MIN_FOR_MEDIAN) {
            for (i in 0 until n) if (shots[i] != null) { soft[i] = false; tileRenderer.setSoft(i, false) }
            return
        }
        vals.sort()
        val median = vals[vals.size / 2]
        for (i in 0 until n) if (shots[i] != null) {
            val s = sharp[i] < median * SOFT_FRAC
            soft[i] = s; tileRenderer.setSoft(i, s)
        }
    }

    private fun updateProgress() {
        runOnUiThread {
            binding.progressText.text = "${captured.get()} / $n captured"
            binding.coachText.text = when {
                captured.get() == 0 -> "Aim the ring at a dot and hold steady"
                captured.get() < MIN_FOR_DONE -> "Hold on each dot — follow the arrow to the next"
                else -> "Looking good · tap a soft (amber) card to redo it"
            }
        }
    }

    private fun onCreatePressed() {
        if (building) return
        val softCount = (0 until n).count { shots[it] != null && soft[it] }
        if (softCount > 0) {
            MaterialAlertDialogBuilder(this)
                .setTitle("$softCount frame(s) look soft")
                .setMessage("Recapture them for a sharper 360°, or build now.")
                .setNeutralButton("Cancel", null)
                .setNegativeButton("Build anyway") { _, _ -> startBuild() }
                .setPositiveButton("Recapture") { _, _ ->
                    for (i in 0 until n) if (shots[i] != null && soft[i]) rearm(i)
                }
                .show()
        } else startBuild()
    }

    private fun startBuild() {
        if (building) return
        building = true
        binding.createButton.isEnabled = false
        binding.coachText.text = "Creating 360°… 0%"

        worker.execute {
            val list = shots.filterNotNull()
            if (list.size < 2) {
                runOnUiThread { building = false; Toast.makeText(this, "Capture a few more frames first.", Toast.LENGTH_SHORT).show() }
                return@execute
            }
            val bmp: Bitmap = PanoStitcher.stitch(list, 2048) { p ->
                runOnUiThread { binding.coachText.text = "Creating 360°… ${(p * 100).toInt()}%" }
            }
            val dir = File(getExternalFilesDir(null), "panos").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(dir, "pano_$stamp.jpg")
            try {
                FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                bmp.recycle()
                runOnUiThread { startActivity(PanoViewerActivity.intent(this, file)); finish() }
            } catch (e: Exception) {
                runOnUiThread { building = false; Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    private fun displayRotation(): Int =
        if (android.os.Build.VERSION.SDK_INT >= 30) display?.rotation ?: Surface.ROTATION_0
        else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation

    companion object {
        private const val ALIGN_COS = 0.99255f   // ~7°
        private const val NEAR_COS = 0.951f      // ~18°
        private const val ARROW_COS = 0.90f      // show arrow when target >~26° off centre
        private const val HOLD_MS = 450f
        private const val SLOW_THRESH = 0.55f    // rad/s; above = "slow down"
        private const val MIN_FOR_DONE = 4
        private const val MIN_FOR_MEDIAN = 3
        private const val SOFT_FRAC = 0.45f
        private const val THUMB_ROT = 90f
        private const val CARD_R = 2.2f
        private const val CARD_HW = 0.5f
        private const val CARD_HH = 0.66f
    }
}
