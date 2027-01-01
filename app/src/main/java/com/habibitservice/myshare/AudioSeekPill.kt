package com.habibitservice.myshare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

// Seek bar with the time pill riding on the line, as in
// the reference / mockup v9: a thin line, the played part
// white, and a white pill showing "0:36/2:59" centred on
// the current position. Dragging the pill (or tapping the
// line) seeks; the pill label follows the finger.

internal class SeekPillView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var fraction: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (v != field) {
                field = v
                invalidate()
            }
        }
    var label: String = "0:00/0:00"
        set(value) {
            if (value != field) {
                field = value
                invalidate()
            }
        }
    var scrubbing: Boolean = false
        private set
    // Called with the fraction when a drag/tap ends.
    var onSeek: ((Float) -> Unit)? = null
    // Called live while dragging, for the label preview.
    var onScrub: ((Float) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#59FFFFFF")
    }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.4f)
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val pillShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#40000000")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A140E")
        textSize = dp(13f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Seek"
    }

    private fun pillWidth(): Float =
        textPaint.measureText(label) + dp(26f)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cy = height / 2f
        val left = dp(2f)
        val right = width - dp(2f)
        if (right <= left) return
        canvas.drawLine(left, cy, right, cy, trackPaint)
        val x = left + (right - left) * fraction
        if (x > left) {
            canvas.drawLine(left, cy, x, cy, playedPaint)
        }
        // Pill centred on the position, clamped inside.
        val pw = pillWidth()
        val ph = dp(28f)
        val centre = x.coerceIn(left + pw / 2f, right - pw / 2f)
        val rect = RectF(
            centre - pw / 2f, cy - ph / 2f,
            centre + pw / 2f, cy + ph / 2f
        )
        val shadow = RectF(rect).apply { offset(0f, dp(2f)) }
        canvas.drawRoundRect(
            shadow, ph / 2f, ph / 2f, pillShadow
        )
        canvas.drawRoundRect(rect, ph / 2f, ph / 2f, pillPaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(
            label, centre,
            cy - (fm.ascent + fm.descent) / 2f, textPaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val left = dp(2f)
        val right = width - dp(2f)
        if (right <= left) return false
        fun fractionAt(x: Float): Float =
            ((x - left) / (right - left)).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                scrubbing = true
                parent?.requestDisallowInterceptTouchEvent(true)
                fraction = fractionAt(event.x)
                onScrub?.invoke(fraction)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrubbing) {
                    fraction = fractionAt(event.x)
                    onScrub?.invoke(fraction)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (scrubbing) {
                    fraction = fractionAt(event.x)
                    onSeek?.invoke(fraction)
                }
                scrubbing = false
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                scrubbing = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
