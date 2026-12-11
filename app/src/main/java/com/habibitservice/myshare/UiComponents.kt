
package com.habibitservice.myshare

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.net.Uri
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

internal data class Item(
    val uri: Uri,
    val name: String,
    val size: Long,
    val modified: Long
)

internal class Entry(
    val item: Item,
    val subtitle: String,
    val kind: Int,
    val mediaId: Long = -1L,
    val pkg: String? = null
)

internal class Square(context: Context) : FrameLayout(context) {
    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int
    ) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}

internal class Cell(
    val root: Square,
    val tile: FrameLayout,
    val img: ImageView,
    val glyph: TextView,
    val label: TextView,
    val badge: TextView
)

internal class Bar(context: Context) : View(context) {

    var value = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CFE8D5")
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22C55E")
    }

    override fun onDraw(c: Canvas) {
        val h = height.toFloat()
        val r = h / 2f

        c.drawRoundRect(
            0f, 0f,
            width.toFloat(), h,
            r, r, track
        )

        val w = width * value

        if (w > 0f) {
            c.drawRoundRect(
                0f, 0f,
                maxOf(w, h), h,
                r, r, fill
            )
        }
    }
}

internal class RadarView(context: Context) : View(context) {

    private var angle = 0f
    private var animator: ValueAnimator? = null

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#6669F0AE")
    }

    private val sweep = Paint(Paint.ANTI_ALIAS_FLAG)

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B9F6CA")
    }

    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3300E676")
    }

    private val spots = arrayOf(
        floatArrayOf(20f, 0.55f),
        floatArrayOf(75f, 0.85f),
        floatArrayOf(140f, 0.7f),
        floatArrayOf(200f, 0.9f),
        floatArrayOf(255f, 0.5f),
        floatArrayOf(320f, 0.78f)
    )

    override fun onSizeChanged(
        w: Int,
        h: Int,
        ow: Int,
        oh: Int
    ) {
        super.onSizeChanged(w, h, ow, oh)

        sweep.shader = SweepGradient(
            w / 2f,
            h / 2f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.parseColor("#AA00E676")
            ),
            floatArrayOf(0.72f, 1f)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2600
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()

            addUpdateListener {
                angle = it.animatedValue as Float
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

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - 4f

        for (i in 1..4) {
            c.drawCircle(cx, cy, r * i / 4f, ring)
        }

        c.drawCircle(cx, cy, r * 0.28f, core)

        c.save()
        c.rotate(angle, cx, cy)
        c.drawCircle(cx, cy, r, sweep)
        c.restore()

        for (s in spots) {
            val rad = Math.toRadians(s[0].toDouble())

            val pulse = 0.5 + 0.5 * sin(
                Math.toRadians((angle + s[0]).toDouble())
            )

            dot.alpha = (60 + 195 * pulse)
                .toInt()
                .coerceIn(0, 255)

            c.drawCircle(
                cx + (r * s[1] * cos(rad)).toFloat(),
                cy + (r * s[1] * sin(rad)).toFloat(),
                7f,
                dot
            )
        }
    }
}
