
package com.habibitservice.myshare

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.min

internal class FrameOverlay(context: Context) : View(context) {

    private val density =
        context.resources.displayMetrics.density

    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA000000")
    }

    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC22C55E")
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val hole = RectF()
    private var progress = 0f
    private var animator: ValueAnimator? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()

            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }

            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        val side = min(w, h) * 0.68f

        val left = (w - side) / 2f
        val top = (h - side) / 2f - h * 0.04f

        hole.set(left, top, left + side, top + side)

        val path = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, w, h, Path.Direction.CW)
            addRoundRect(
                hole,
                24f * density,
                24f * density,
                Path.Direction.CW
            )
        }

        canvas.drawPath(path, dim)

        val l = hole.left
        val t = hole.top
        val r = hole.right
        val b = hole.bottom
        val len = side * 0.16f

        canvas.drawLine(l, t, l + len, t, corner)
        canvas.drawLine(l, t, l, t + len, corner)

        canvas.drawLine(r, t, r - len, t, corner)
        canvas.drawLine(r, t, r, t + len, corner)

        canvas.drawLine(l, b, l + len, b, corner)
        canvas.drawLine(l, b, l, b - len, corner)

        canvas.drawLine(r, b, r - len, b, corner)
        canvas.drawLine(r, b, r, b - len, corner)

        val pad = 16f * density
        val y = t + pad + (side - 2 * pad) * progress

        canvas.drawLine(
            l + pad,
            y,
            r - pad,
            y,
            line
        )
    }
}
