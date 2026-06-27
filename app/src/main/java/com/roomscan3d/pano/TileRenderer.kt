package com.roomscan3d.pano

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import com.roomscan3d.render.GLUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Collections

/**
 * Renders captured frames as photo "cards" pinned in 3D space at the spot they were taken
 * (Street-View style). Each card is gravity-upright, faces the panorama centre, and carries
 * a thin border whose colour reflects frame quality (soft = amber). The growing ring of
 * cards around the user is the signature capture visual.
 */
class TileRenderer {

    private class Tile(
        val texId: Int,
        val strip: FloatBuffer,   // 4 verts: pos(3)+uv(2)
        val border: FloatBuffer   // 4 corners pos(3)
    )

    private class Pending(val idx: Int, val bitmap: Bitmap, val corners: FloatArray)

    private val tiles = LinkedHashMap<Int, Tile>()                 // GL thread only
    private val pending = Collections.synchronizedList(ArrayList<Pending>())
    private val removals = Collections.synchronizedList(ArrayList<Int>())
    private val softFlags = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    private var texProgram = 0
    private var lineProgram = 0
    private var texVP = 0; private var texPos = 0; private var texUv = 0; private var texAlpha = 0; private var texSampler = 0
    private var lineVP = 0; private var linePos = 0; private var lineColor = 0

    fun createOnGlThread() {
        texProgram = GLUtil.createProgram(TEX_VS, TEX_FS)
        texVP = GLES20.glGetUniformLocation(texProgram, "u_VP")
        texPos = GLES20.glGetAttribLocation(texProgram, "a_Pos")
        texUv = GLES20.glGetAttribLocation(texProgram, "a_Uv")
        texAlpha = GLES20.glGetUniformLocation(texProgram, "u_Alpha")
        texSampler = GLES20.glGetUniformLocation(texProgram, "u_Tex")
        lineProgram = GLUtil.createProgram(LINE_VS, LINE_FS)
        lineVP = GLES20.glGetUniformLocation(lineProgram, "u_VP")
        linePos = GLES20.glGetAttribLocation(lineProgram, "a_Pos")
        lineColor = GLES20.glGetUniformLocation(lineProgram, "u_Color")
    }

    /** [corners] = TL,TR,BL,BR as xyz (12 floats). Thread-safe; uploaded on the GL thread. */
    fun addTile(idx: Int, bitmap: Bitmap, corners: FloatArray, soft: Boolean) {
        softFlags[idx] = soft
        pending.add(Pending(idx, bitmap, corners))
    }

    fun removeTile(idx: Int) { removals.add(idx) }

    fun setSoft(idx: Int, soft: Boolean) { softFlags[idx] = soft }

    fun count(): Int = tiles.size + pending.size

    private fun processQueues() {
        synchronized(removals) {
            for (idx in removals) {
                tiles.remove(idx)?.let { GLES20.glDeleteTextures(1, intArrayOf(it.texId), 0) }
                softFlags.remove(idx)
            }
            removals.clear()
        }
        synchronized(pending) {
            for (p in pending) {
                val tex = IntArray(1); GLES20.glGenTextures(1, tex, 0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, p.bitmap, 0)
                p.bitmap.recycle()

                val c = p.corners
                // strip: TL,BL,TR,BR with uv
                val strip = floatArrayOf(
                    c[0], c[1], c[2], 0f, 0f,   // TL
                    c[6], c[7], c[8], 0f, 1f,   // BL
                    c[3], c[4], c[5], 1f, 0f,   // TR
                    c[9], c[10], c[11], 1f, 1f  // BR
                )
                val border = floatArrayOf(
                    c[0], c[1], c[2], c[3], c[4], c[5],   // TL,TR
                    c[9], c[10], c[11], c[6], c[7], c[8]  // BR,BL
                )
                tiles[p.idx] = Tile(tex[0], fb(strip), fb(border))
            }
            pending.clear()
        }
    }

    fun draw(vp: FloatArray) {
        processQueues()
        if (tiles.isEmpty()) return

        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)

        // Textured cards
        GLES20.glUseProgram(texProgram)
        GLES20.glUniformMatrix4fv(texVP, 1, false, vp, 0)
        GLES20.glUniform1f(texAlpha, 0.96f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform1i(texSampler, 0)
        for (t in tiles.values) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t.texId)
            t.strip.position(0)
            GLES20.glVertexAttribPointer(texPos, 3, GLES20.GL_FLOAT, false, 20, t.strip)
            GLES20.glEnableVertexAttribArray(texPos)
            t.strip.position(3)
            GLES20.glVertexAttribPointer(texUv, 2, GLES20.GL_FLOAT, false, 20, t.strip)
            GLES20.glEnableVertexAttribArray(texUv)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisableVertexAttribArray(texPos)
        GLES20.glDisableVertexAttribArray(texUv)

        // Borders
        GLES20.glUseProgram(lineProgram)
        GLES20.glUniformMatrix4fv(lineVP, 1, false, vp, 0)
        GLES20.glLineWidth(4f)
        for ((idx, t) in tiles) {
            if (softFlags[idx] == true) GLES20.glUniform4f(lineColor, 0.96f, 0.69f, 0.30f, 0.95f)
            else GLES20.glUniform4f(lineColor, 0.13f, 0.83f, 0.65f, 0.85f)
            t.border.position(0)
            GLES20.glVertexAttribPointer(linePos, 3, GLES20.GL_FLOAT, false, 0, t.border)
            GLES20.glEnableVertexAttribArray(linePos)
            GLES20.glDrawArrays(GLES20.GL_LINE_LOOP, 0, 4)
        }
        GLES20.glDisableVertexAttribArray(linePos)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun fb(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(a); position(0) }

    companion object {
        private const val TEX_VS = """
            uniform mat4 u_VP;
            attribute vec4 a_Pos; attribute vec2 a_Uv;
            varying vec2 v_Uv;
            void main(){ v_Uv = a_Uv; gl_Position = u_VP * vec4(a_Pos.xyz, 1.0); }
        """
        private const val TEX_FS = """
            precision mediump float;
            varying vec2 v_Uv; uniform sampler2D u_Tex; uniform float u_Alpha;
            void main(){ vec4 c = texture2D(u_Tex, v_Uv); gl_FragColor = vec4(c.rgb, u_Alpha); }
        """
        private const val LINE_VS = """
            uniform mat4 u_VP; attribute vec4 a_Pos;
            void main(){ gl_Position = u_VP * vec4(a_Pos.xyz, 1.0); }
        """
        private const val LINE_FS = """
            precision mediump float; uniform vec4 u_Color;
            void main(){ gl_FragColor = u_Color; }
        """
    }
}
