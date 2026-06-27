package com.roomscan3d.render

import android.opengl.GLES20
import java.nio.FloatBuffer

/**
 * Renders the accumulated world-space point cloud as colored GL_POINTS.
 * Vertex layout is interleaved: [x, y, z, r, g, b] (6 floats per point, colors 0..1).
 */
class PointCloudRenderer {

    private var program = 0
    private var positionAttrib = 0
    private var colorAttrib = 0
    private var mvpUniform = 0
    private var pointSizeUniform = 0

    private var vbo = 0
    private var vboCapacityFloats = 0
    private var numPoints = 0

    fun createOnGlThread() {
        val buffers = IntArray(1)
        GLES20.glGenBuffers(1, buffers, 0)
        vbo = buffers[0]

        program = GLUtil.createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        positionAttrib = GLES20.glGetAttribLocation(program, "a_Position")
        colorAttrib = GLES20.glGetAttribLocation(program, "a_Color")
        mvpUniform = GLES20.glGetUniformLocation(program, "u_MvpMatrix")
        pointSizeUniform = GLES20.glGetUniformLocation(program, "u_PointSize")
    }

    /** Uploads a fresh interleaved snapshot. [count] = number of points. */
    fun update(buffer: FloatBuffer, count: Int) {
        numPoints = count
        if (count == 0) return
        buffer.position(0)
        val neededFloats = count * STRIDE_FLOATS
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        if (neededFloats > vboCapacityFloats) {
            vboCapacityFloats = neededFloats
            GLES20.glBufferData(
                GLES20.GL_ARRAY_BUFFER, neededFloats * 4, buffer, GLES20.GL_DYNAMIC_DRAW
            )
        } else {
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, 0, neededFloats * 4, buffer)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    fun draw(mvpMatrix: FloatArray, pointSize: Float = 6f) {
        if (numPoints == 0) return
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(mvpUniform, 1, false, mvpMatrix, 0)
        GLES20.glUniform1f(pointSizeUniform, pointSize)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        val strideBytes = STRIDE_FLOATS * 4
        GLES20.glVertexAttribPointer(positionAttrib, 3, GLES20.GL_FLOAT, false, strideBytes, 0)
        GLES20.glEnableVertexAttribArray(positionAttrib)
        GLES20.glVertexAttribPointer(colorAttrib, 3, GLES20.GL_FLOAT, false, strideBytes, 3 * 4)
        GLES20.glEnableVertexAttribArray(colorAttrib)

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, numPoints)

        GLES20.glDisableVertexAttribArray(positionAttrib)
        GLES20.glDisableVertexAttribArray(colorAttrib)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLUtil.checkGlError("PointCloudRenderer.draw")
    }

    companion object {
        const val STRIDE_FLOATS = 6

        private const val VERTEX_SHADER = """
            uniform mat4 u_MvpMatrix;
            uniform float u_PointSize;
            attribute vec4 a_Position;
            attribute vec4 a_Color;
            varying vec4 v_Color;
            void main() {
                gl_Position = u_MvpMatrix * vec4(a_Position.xyz, 1.0);
                gl_PointSize = u_PointSize;
                v_Color = a_Color;
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec4 v_Color;
            void main() {
                gl_FragColor = vec4(v_Color.rgb, 1.0);
            }
        """
    }
}
