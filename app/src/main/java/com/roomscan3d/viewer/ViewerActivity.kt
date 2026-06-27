package com.roomscan3d.viewer

import android.annotation.SuppressLint
import android.content.Intent
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.roomscan3d.databinding.ActivityViewerBinding
import com.roomscan3d.render.PointCloudRenderer
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Interactive 3D viewer for a saved point-cloud scan: orbit, pinch-zoom and pan. */
class ViewerActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityViewerBinding
    private val pointRenderer = PointCloudRenderer()
    private val io = Executors.newSingleThreadExecutor()

    private var plyFile: File? = null

    @Volatile private var cloud: PlyReader.Cloud? = null
    private var uploaded = false

    // Orbit camera state.
    @Volatile private var yaw = 0.7f
    @Volatile private var pitch = 0.45f
    @Volatile private var distance = 4f
    @Volatile private var targetX = 0f
    @Volatile private var targetY = 0f
    @Volatile private var targetZ = 0f
    private var radius = 1f

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val mvp = FloatArray(16)
    private var aspect = 1f

    // Touch state.
    private var mode = 0 // 0 none, 1 rotate, 2 pinch/pan
    private var lastX = 0f
    private var lastY = 0f
    private var prevPinch = 0f
    private var prevMidX = 0f
    private var prevMidY = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_PLY)
        if (path == null) { finish(); return }
        plyFile = File(path)
        binding.title.text = plyFile!!.nameWithoutExtension

        binding.glSurfaceView.apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@ViewerActivity)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        binding.glSurfaceView.setOnTouchListener { _, e -> onTouch(e) }

        binding.closeBtn.setOnClickListener { finish() }
        binding.shareBtn.setOnClickListener { share() }

        loadCloud()
    }

    private fun loadCloud() {
        val file = plyFile ?: return
        io.execute {
            try {
                val c = PlyReader.load(file)
                runOnUiThread {
                    radius = c.radius
                    targetX = c.cx; targetY = c.cy; targetZ = c.cz
                    distance = (c.radius * 2.6f).coerceAtLeast(0.8f)
                    cloud = c
                    binding.loading.visibility = View.GONE
                    binding.subtitle.text = "${formatCount(c.count)} points"
                    binding.glSurfaceView.requestRender()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.loading.visibility = View.GONE
                    Toast.makeText(this, "Couldn't open scan: ${e.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        binding.glSurfaceView.onPause()
    }

    override fun onResume() {
        super.onResume()
        binding.glSurfaceView.onResume()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ---- Touch ----

    @SuppressLint("ClickableViewAccessibility")
    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = 1; lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) {
                mode = 2
                prevPinch = spacing(e)
                prevMidX = (e.getX(0) + e.getX(1)) / 2f
                prevMidY = (e.getY(0) + e.getY(1)) / 2f
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1 && e.pointerCount == 1) {
                    val dx = e.x - lastX; val dy = e.y - lastY
                    yaw -= dx * 0.005f
                    pitch = (pitch + dy * 0.005f).coerceIn(-1.4f, 1.4f)
                    lastX = e.x; lastY = e.y
                    binding.glSurfaceView.requestRender()
                } else if (mode == 2 && e.pointerCount >= 2) {
                    val cur = spacing(e)
                    if (cur > 1f && prevPinch > 1f) {
                        distance = (distance * (prevPinch / cur))
                            .coerceIn(radius * 0.15f, radius * 10f)
                    }
                    val midX = (e.getX(0) + e.getX(1)) / 2f
                    val midY = (e.getY(0) + e.getY(1)) / 2f
                    pan(midX - prevMidX, midY - prevMidY)
                    prevPinch = cur; prevMidX = midX; prevMidY = midY
                    binding.glSurfaceView.requestRender()
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Drop back to single-finger rotate; anchor to the remaining pointer.
                val remaining = if (e.actionIndex == 0) 1 else 0
                lastX = e.getX(remaining); lastY = e.getY(remaining)
                mode = 1
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
        }
        return true
    }

    private fun spacing(e: MotionEvent): Float =
        hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    private fun pan(dmx: Float, dmy: Float) {
        val cp = cos(pitch); val sp = sin(pitch)
        val sy = sin(yaw); val cy = cos(yaw)
        // forward = target - eye = -dir
        val fx = -cp * sy; val fy = -sp; val fz = -cp * cy
        // right = normalize(cross(forward, up)), up = (0,1,0) -> (-fz, 0, fx)
        var rx = -fz; var rz = fx
        val rl = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-4f)
        rx /= rl; rz /= rl
        // trueUp = cross(right=(rx,0,rz), forward=(fx,fy,fz))
        val tux = -rz * fy
        val tuy = rz * fx - rx * fz
        val tuz = rx * fy
        val scale = distance * 0.0016f
        targetX += (-rx * dmx + tux * dmy) * scale
        targetY += (tuy * dmy) * scale
        targetZ += (-rz * dmx + tuz * dmy) * scale
    }

    // ---- Renderer ----

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.043f, 0.055f, 0.078f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        pointRenderer.createOnGlThread()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        aspect = width.toFloat() / height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val c = cloud ?: return
        if (!uploaded) {
            pointRenderer.update(c.buffer, c.count)
            uploaded = true
        }

        val near = (distance - radius * 3f).coerceAtLeast(0.05f)
        val far = distance + radius * 4f + 5f
        Matrix.perspectiveM(proj, 0, 55f, aspect, near, far)

        val cp = cos(pitch); val sp = sin(pitch)
        val eyeX = targetX + distance * cp * sin(yaw)
        val eyeY = targetY + distance * sp
        val eyeZ = targetZ + distance * cp * cos(yaw)
        Matrix.setLookAtM(view, 0, eyeX, eyeY, eyeZ, targetX, targetY, targetZ, 0f, 1f, 0f)
        Matrix.multiplyMM(mvp, 0, proj, 0, view, 0)

        pointRenderer.draw(mvp, 5f)
    }

    private fun share() {
        val file = plyFile ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share scan"))
    }

    private fun formatCount(n: Int) = String.format(Locale.US, "%,d", n)

    companion object {
        const val EXTRA_PLY = "ply_path"

        fun intent(ctx: android.content.Context, ply: File): Intent =
            Intent(ctx, ViewerActivity::class.java).putExtra(EXTRA_PLY, ply.absolutePath)
    }
}
