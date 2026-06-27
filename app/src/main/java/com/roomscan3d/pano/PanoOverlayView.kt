package com.roomscan3d.pano

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Minimal, elegant aiming overlay: a center reticle that fills a teal ring while you hold
 * steady on a target, a soft "slow down" cue when moving too fast, faint target dots, and a
 * directional arrow that leads you to the next dot when it's off-screen.
 */
class PanoOverlayView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val dp = resources.displayMetrics.density

    @Volatile private var dots = FloatArray(0)
    @Volatile private var hold = 0f
    @Volatile private var warnSlow = false
    @Volatile private var arrowAngle = Float.NaN
    @Volatile private var flashUntil = 0L

    private val accent = Color.parseColor("#22D3A6")
    private val amber = Color.parseColor("#F5B14C")

    private val dotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.6f * dp; color = Color.argb(150, 255, 255, 255)
    }
    private val dotActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.argb(220, 255, 255, 255)
    }
    private val ringBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.2f * dp; color = Color.argb(70, 255, 255, 255)
    }
    private val ringHold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.4f * dp; color = accent
        strokeCap = Paint.Cap.ROUND
    }
    private val center = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = accent }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = accent }
    private val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = amber; textSize = 13f * dp; textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val flashPaint = Paint().apply { color = Color.WHITE }

    fun update(dots: FloatArray, hold: Float, warnSlow: Boolean, arrowAngle: Float) {
        this.dots = dots; this.hold = hold; this.warnSlow = warnSlow; this.arrowAngle = arrowAngle
        postInvalidateOnAnimation()
    }

    fun flash() { flashUntil = System.currentTimeMillis() + 160; postInvalidateOnAnimation() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        val rDot = 7f * dp

        val d = dots
        var i = 0
        while (i + 2 < d.size) {
            val x = d[i]; val y = d[i + 1]; val active = d[i + 2] >= 1f
            if (active) canvas.drawCircle(x, y, 4f * dp, dotActive)
            else canvas.drawCircle(x, y, rDot, dotStroke)
            i += 3
        }

        // Reticle
        val rr = 20f * dp
        ringBase.color = if (warnSlow) Color.argb(120, 245, 177, 76) else Color.argb(70, 255, 255, 255)
        canvas.drawCircle(cx, cy, rr, ringBase)
        if (hold > 0f) {
            val rect = RectF(cx - rr, cy - rr, cx + rr, cy + rr)
            canvas.drawArc(rect, -90f, 360f * hold.coerceIn(0f, 1f), false, ringHold)
        }
        canvas.drawCircle(cx, cy, 3.2f * dp, center)

        if (warnSlow) canvas.drawText("Slow down", cx, cy + rr + 20f * dp, warnPaint)

        // Directional arrow to the next dot
        val a = arrowAngle
        if (!a.isNaN()) {
            val radius = minOf(width, height) * 0.33f
            val ax = cx + cos(a) * radius
            val ay = cy - sin(a) * radius
            drawArrow(canvas, ax, ay, a)
        }

        if (System.currentTimeMillis() < flashUntil) {
            flashPaint.alpha = 90
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), flashPaint)
            postInvalidateOnAnimation()
        }
    }

    private fun drawArrow(canvas: Canvas, x: Float, y: Float, angle: Float) {
        val s = 11f * dp
        // tip points outward (screen dir = (cos, -sin))
        val tipX = x + cos(angle) * s; val tipY = y - sin(angle) * s
        val backX = x - cos(angle) * s * 0.6f; val backY = y + sin(angle) * s * 0.6f
        val perpX = -sin(angle); val perpY = -cos(angle)
        val p = android.graphics.Path().apply {
            moveTo(tipX, tipY)
            lineTo(backX + perpX * s, backY + perpY * s)
            lineTo(backX - perpX * s, backY - perpY * s)
            close()
        }
        canvas.drawPath(p, arrowPaint)
    }
}
