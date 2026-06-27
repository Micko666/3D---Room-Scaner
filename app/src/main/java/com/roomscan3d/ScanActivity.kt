package com.roomscan3d

import android.content.res.ColorStateList
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import com.roomscan3d.ar.DepthProcessor
import com.roomscan3d.ar.PointCloudStore
import com.roomscan3d.databinding.ActivityScanBinding
import com.roomscan3d.export.ObjExporter
import com.roomscan3d.export.PlyExporter
import com.roomscan3d.render.BackgroundRenderer
import com.roomscan3d.render.PointCloudRenderer
import com.roomscan3d.ui.SettingsBottomSheet
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class ScanActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityScanBinding
    private lateinit var settings: ScanSettings

    private var session: Session? = null
    private var installRequested = false
    private var depthSupported = false

    private val backgroundRenderer = BackgroundRenderer()
    private val pointRenderer = PointCloudRenderer()
    private val store = PointCloudStore(voxelSize = 0.01f)

    @Volatile private var capturing = false
    @Volatile private var tracking = false
    @Volatile private var saving = false
    private val pending = AtomicInteger(0)
    private val worker = Executors.newSingleThreadExecutor()

    private var lastCaptureMs = 0L
    private var lastTx = 0f
    private var lastTy = 0f
    private var lastTz = 0f
    private var haveLastPose = false
    private var lastDepthTimestamp = 0L
    private var frameCounter = 0
    private var timerBase = 0L
    private var timerAccrued = 0L

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private var viewportWidth = 0
    private var viewportHeight = 0
    private var viewportChanged = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        settings = ScanSettings(this)
        store.voxelSize = settings.quality.voxelSizeM

        binding.glSurfaceView.apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@ScanActivity)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        binding.recordButton.setOnClickListener { toggleRecording(it) }
        binding.clearButton.setOnClickListener { confirmClear() }
        binding.finishButton.setOnClickListener { finishAndSave() }
        binding.closeBtn.setOnClickListener { confirmClose() }
        binding.settingsBtn.setOnClickListener { openSettings() }
    }

    override fun onResume() {
        super.onResume()
        if (session == null) {
            try {
                when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        installRequested = true
                        return
                    }
                    ArCoreApk.InstallStatus.INSTALLED -> { /* proceed */ }
                }
                session = Session(this).also { configureSession(it) }
            } catch (e: UnavailableException) {
                Toast.makeText(this, "ARCore unavailable: ${e.message}", Toast.LENGTH_LONG).show()
                finish(); return
            } catch (e: Exception) {
                Toast.makeText(this, "Failed to start AR: ${e.message}", Toast.LENGTH_LONG).show()
                finish(); return
            }
        }
        try {
            session?.resume()
        } catch (e: CameraNotAvailableException) {
            Toast.makeText(this, "Camera not available, try again.", Toast.LENGTH_LONG).show()
            session = null
            return
        }
        binding.glSurfaceView.onResume()
    }

    override fun onPause() {
        super.onPause()
        binding.glSurfaceView.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun configureSession(session: Session) {
        val config = Config(session)
        depthSupported = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        config.depthMode = if (depthSupported) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
        config.focusMode = Config.FocusMode.AUTO
        config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
        config.planeFindingMode = Config.PlaneFindingMode.DISABLED
        session.configure(config)
    }

    // ---- UI actions ----

    private fun toggleRecording(v: View) {
        if (!tracking) {
            Toast.makeText(this, "Move the phone to establish tracking first.", Toast.LENGTH_SHORT).show()
            return
        }
        v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        capturing = !capturing
        if (capturing) {
            haveLastPose = false
            timerBase = SystemClock.elapsedRealtime()
            binding.timer.base = timerBase - timerAccrued
            binding.timer.start()
            binding.recordDot.visibility = View.VISIBLE
            setRecordInner(active = true)
        } else {
            timerAccrued += SystemClock.elapsedRealtime() - timerBase
            binding.timer.stop()
            binding.recordDot.visibility = View.INVISIBLE
            setRecordInner(active = false)
        }
    }

    private fun setRecordInner(active: Boolean) {
        val lp = binding.recordInner.layoutParams
        val dp = resources.displayMetrics.density
        if (active) {
            lp.width = (30 * dp).toInt(); lp.height = (30 * dp).toInt()
            binding.recordInner.setBackgroundResource(R.drawable.bg_record_inner_active)
        } else {
            lp.width = (58 * dp).toInt(); lp.height = (58 * dp).toInt()
            binding.recordInner.setBackgroundResource(R.drawable.bg_record_inner_idle)
        }
        binding.recordInner.layoutParams = lp
    }

    private fun confirmClear() {
        if (store.size == 0) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear scan?")
            .setMessage("Discard all ${store.size} captured points and start over.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                store.clear()
                haveLastPose = false
                timerAccrued = 0
                binding.timer.base = SystemClock.elapsedRealtime()
            }
            .show()
    }

    private fun confirmClose() {
        if (store.size == 0) { finish(); return }
        MaterialAlertDialogBuilder(this)
            .setTitle("Discard scan?")
            .setMessage("You have ${store.size} unsaved points.")
            .setNegativeButton("Keep scanning", null)
            .setPositiveButton("Discard") { _, _ -> finish() }
            .show()
    }

    private fun openSettings() {
        val sheet = SettingsBottomSheet()
        sheet.onChanged = { store.voxelSize = settings.quality.voxelSizeM }
        sheet.show(supportFragmentManager, "settings")
    }

    private fun finishAndSave() {
        if (saving) return
        if (store.size == 0) {
            Toast.makeText(this, "Nothing scanned yet.", Toast.LENGTH_SHORT).show()
            return
        }
        capturing = false
        binding.timer.stop()
        binding.recordDot.visibility = View.INVISIBLE
        setRecordInner(active = false)
        saving = true
        binding.finishButton.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        Toast.makeText(this, "Saving ${store.size} points…", Toast.LENGTH_SHORT).show()

        worker.execute {
            val dir = File(getExternalFilesDir(null), "scans").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val ply = File(dir, "scan_$stamp.ply")
            val obj = File(dir, "scan_$stamp.obj")
            try {
                PlyExporter.write(ply, store)
                ObjExporter.write(obj, store)
                runOnUiThread {
                    saving = false
                    Toast.makeText(this, "Saved ✓  ${ply.name}", Toast.LENGTH_SHORT).show()
                    startActivity(com.roomscan3d.viewer.ViewerActivity.intent(this, ply))
                    finish() // viewer on top; back returns to the refreshed gallery
                }
            } catch (e: Exception) {
                runOnUiThread {
                    saving = false
                    Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ---- GLSurfaceView.Renderer ----

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.04f, 0.05f, 0.07f, 1.0f)
        backgroundRenderer.createOnGlThread()
        pointRenderer.createOnGlThread()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width
        viewportHeight = height
        viewportChanged = true
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val session = this.session ?: return

        session.setCameraTextureName(backgroundRenderer.textureId)
        if (viewportChanged) {
            session.setDisplayGeometry(displayRotation(), viewportWidth, viewportHeight)
            viewportChanged = false
        }

        val frame: Frame = try {
            session.update()
        } catch (e: CameraNotAvailableException) {
            return
        }
        val camera = frame.camera
        tracking = camera.trackingState == TrackingState.TRACKING

        backgroundRenderer.updateTexCoords(frame)
        backgroundRenderer.draw()

        if (tracking) {
            camera.getProjectionMatrix(projMatrix, 0, 0.1f, 100f)
            camera.getViewMatrix(viewMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, viewMatrix, 0)

            if (capturing && depthSupported && !saving) {
                maybeCapture(frame, camera.pose.tx(), camera.pose.ty(), camera.pose.tz())
            }

            frameCounter++
            if (frameCounter % SNAPSHOT_EVERY_FRAMES == 0) {
                val (buf, count) = store.snapshot(MAX_RENDER_POINTS)
                pointRenderer.update(buf, count)
            }
            pointRenderer.draw(mvpMatrix, settings.pointSize)
        } else {
            frameCounter++
        }

        if (frameCounter % 12 == 0) updateHud()
    }

    private fun maybeCapture(frame: Frame, tx: Float, ty: Float, tz: Float) {
        val now = SystemClock.uptimeMillis()
        val movedEnough = if (!haveLastPose) true else {
            val dx = tx - lastTx; val dy = ty - lastTy; val dz = tz - lastTz
            (dx * dx + dy * dy + dz * dz) >= MIN_MOVE_M * MIN_MOVE_M
        }
        if (now - lastCaptureMs < CAPTURE_INTERVAL_MS && !movedEnough) return
        if (pending.get() > 1) return

        val q = settings.quality
        val cf = DepthProcessor.capture(frame, lastDepthTimestamp) ?: return
        lastDepthTimestamp = cf.timestamp
        lastCaptureMs = now
        lastTx = tx; lastTy = ty; lastTz = tz; haveLastPose = true

        val maxDepth = settings.maxDepthM
        pending.incrementAndGet()
        worker.execute {
            try {
                DepthProcessor.process(
                    cf, store,
                    maxDepthM = maxDepth,
                    minConfidence = q.minConfidence,
                    stride = q.stride
                )
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    private fun updateHud() {
        val points = store.size
        val (pillText, pillColorRes, coach) = when {
            !depthSupported -> Triple("No depth", R.color.track_bad,
                "This device can't provide depth data.")
            !tracking -> Triple("Move slowly", R.color.track_bad,
                "Move the phone slowly to start tracking")
            capturing -> Triple("Recording", R.color.track_good,
                if (points < 8000) "Sweep walls, floor and furniture — go slow"
                else "Great — keep covering every surface")
            else -> Triple("Ready", R.color.track_warn,
                "Tap the red button to start scanning")
        }
        runOnUiThread {
            binding.statusPill.text = pillText
            binding.statusPill.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, pillColorRes))
            binding.coachText.text = coach
            binding.pointCount.text = "${formatCount(points)} pts"
        }
    }

    private fun formatCount(n: Int) = String.format(Locale.US, "%,d", n)

    private fun displayRotation(): Int {
        return if (android.os.Build.VERSION.SDK_INT >= 30) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
    }

    companion object {
        private const val CAPTURE_INTERVAL_MS = 80L
        private const val MIN_MOVE_M = 0.015f
        private const val SNAPSHOT_EVERY_FRAMES = 20
        private const val MAX_RENDER_POINTS = 1_200_000
    }
}
