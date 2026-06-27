package com.roomscan3d.pano

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.roomscan3d.databinding.ActivityPanoViewerBinding
import com.roomscan3d.render.GLUtil
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Immersive 360° viewer: a full-screen ray-cast of an equirectangular photo. */
class PanoViewerActivity : AppCompatActivity(), GLSurfaceView.Renderer {

    private lateinit var binding: ActivityPanoViewerBinding
    private var file: File? = null

    @Volatile private var pendingBitmap: Bitmap? = null
    private var textureId = 0
    private var program = 0
    private var quad: FloatBuffer? = null
    private var posAttrib = 0

    @Volatile private var yaw = 0f
    @Volatile private var pitch = 0f
    @Volatile private var fov = 75f
    private var aspect = 1f

    private var mode = 0
    private var lastX = 0f
    private var lastY = 0f
    private var prevPinch = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPanoViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val path = intent.getStringExtra(EXTRA_PANO) ?: run { finish(); return }
        file = File(path)
        binding.title.text = file!!.nameWithoutExtension

        binding.glSurfaceView.apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(this@PanoViewerActivity)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
        binding.glSurfaceView.setOnTouchListener { _, e -> onTouch(e) }
        binding.closeBtn.setOnClickListener { finish() }
        binding.shareBtn.setOnClickListener { share() }

        decode()
    }

    private fun decode() {
        Thread {
            try {
                val bmp = BitmapFactory.decodeFile(file!!.absolutePath)
                    ?: throw IllegalStateException("decode failed")
                pendingBitmap = bmp
                runOnUiThread {
                    binding.loading.visibility = View.GONE
                    binding.subtitle.text = "${bmp.width} × ${bmp.height} · drag to look around"
                    binding.glSurfaceView.requestRender()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.loading.visibility = View.GONE
                    Toast.makeText(this, "Couldn't open photo.", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }.start()
    }

    override fun onResume() { super.onResume(); binding.glSurfaceView.onResume() }
    override fun onPause() { super.onPause(); binding.glSurfaceView.onPause() }

    @SuppressLint("ClickableViewAccessibility")
    private fun onTouch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { mode = 1; lastX = e.x; lastY = e.y }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) {
                mode = 2; prevPinch = spacing(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 1 && e.pointerCount == 1) {
                    val k = 0.0022f * (fov / 75f)
                    yaw -= (e.x - lastX) * k
                    pitch = (pitch + (e.y - lastY) * k).coerceIn(-1.48f, 1.48f)
                    lastX = e.x; lastY = e.y
                    binding.glSurfaceView.requestRender()
                } else if (mode == 2 && e.pointerCount >= 2) {
                    val cur = spacing(e)
                    if (cur > 1f && prevPinch > 1f) {
                        fov = (fov * (prevPinch / cur)).coerceIn(30f, 100f)
                        prevPinch = cur
                        binding.glSurfaceView.requestRender()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val remaining = if (e.actionIndex == 0) 1 else 0
                lastX = e.getX(remaining); lastY = e.getY(remaining); mode = 1
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
        }
        return true
    }

    private fun spacing(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    // ---- Renderer ----

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.04f, 0.05f, 0.07f, 1f)
        program = GLUtil.createProgram(VERTEX, FRAGMENT)
        posAttrib = GLES20.glGetAttribLocation(program, "a_Pos")
        val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        quad = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(verts); position(0) }
        val tex = IntArray(1); GLES20.glGenTextures(1, tex, 0); textureId = tex[0]
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        aspect = width.toFloat() / height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        pendingBitmap?.let { bmp ->
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            bmp.recycle()
            pendingBitmap = null
        }
        if (textureId == 0) return

        // Camera basis from yaw/pitch (default looks +Z = lon 0).
        val cp = cos(pitch); val sp = sin(pitch)
        val fx = sin(yaw) * cp; val fy = sp; val fz = cos(yaw) * cp
        // right = normalize(cross(worldUp, forward)); up = cross(forward, right)
        var rx = 1f * fz - 0f * fy  // cross((0,1,0),(fx,fy,fz)) = (1*fz-0*fy, 0*fx-0*fz, 0*fy-1*fx)
        var ry = 0f
        var rz = -fx
        val rl = sqrt(rx * rx + rz * rz).coerceAtLeast(1e-4f); rx /= rl; rz /= rl
        // up = cross(forward, right)
        val ux = fy * rz - fz * ry
        val uy = fz * rx - fx * rz
        val uz = fx * ry - fy * rx

        val tanY = tan(Math.toRadians((fov / 2).toDouble())).toFloat()
        val tanX = tanY * aspect

        GLES20.glUseProgram(program)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "u_Fwd"), fx, fy, fz)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "u_Right"), rx, 0f, rz)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "u_Up"), ux, uy, uz)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "u_TanX"), tanX)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "u_TanY"), tanY)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "u_Pano"), 0)

        GLES20.glVertexAttribPointer(posAttrib, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(posAttrib)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posAttrib)
    }

    private fun share() {
        val f = file ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Share 360° photo"
            )
        )
    }

    companion object {
        const val EXTRA_PANO = "pano_path"
        fun intent(ctx: Context, file: File): Intent =
            Intent(ctx, PanoViewerActivity::class.java).putExtra(EXTRA_PANO, file.absolutePath)

        private const val VERTEX = """
            attribute vec2 a_Pos;
            varying vec2 v_Ndc;
            void main() {
                v_Ndc = a_Pos;
                gl_Position = vec4(a_Pos, 0.0, 1.0);
            }
        """
        private const val FRAGMENT = """
            precision highp float;
            varying vec2 v_Ndc;
            uniform vec3 u_Fwd; uniform vec3 u_Right; uniform vec3 u_Up;
            uniform float u_TanX; uniform float u_TanY;
            uniform sampler2D u_Pano;
            const float PI = 3.14159265358979;
            void main() {
                vec3 dir = normalize(u_Fwd + v_Ndc.x * u_TanX * u_Right + v_Ndc.y * u_TanY * u_Up);
                float lon = atan(dir.x, dir.z);
                float lat = asin(clamp(dir.y, -1.0, 1.0));
                vec2 uv = vec2(lon / (2.0 * PI) + 0.5, 0.5 - lat / PI);
                gl_FragColor = texture2D(u_Pano, uv);
            }
        """
    }
}
