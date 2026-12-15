package com.habibitservice.myshare

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One phone shown as a blip on the radar. */
internal data class RadarPeer(val name: String)

/**
 * Brand badge for a found phone, guessed from its device name.
 * Simple initial badge in a brand-ish colour — deliberately not
 * a copied official logo. Unknown brands get a generic phone
 * glyph (null initial).
 */
internal data class BrandBadge(val initial: String?, val color: Int)

internal fun brandBadgeFor(name: String): BrandBadge {
    val n = name.lowercase()
    fun has(vararg keys: String) = keys.any { n.contains(it) }
    return when {
        has("samsung", "galaxy") -> BrandBadge("S", 0xFF1428A0.toInt())
        has("xiaomi", "redmi", "poco", "mi ") -> BrandBadge("X", 0xFFFF6900.toInt())
        has("oppo") -> BrandBadge("O", 0xFF046A38.toInt())
        has("vivo", "iqoo") -> BrandBadge("V", 0xFF415FFF.toInt())
        has("realme") -> BrandBadge("R", 0xFFB8860B.toInt())
        has("oneplus") -> BrandBadge("1", 0xFFEB0029.toInt())
        has("pixel", "google") -> BrandBadge("G", 0xFF4285F4.toInt())
        has("huawei") -> BrandBadge("H", 0xFFCF0A2C.toInt())
        has("honor") -> BrandBadge("H", 0xFF2D5DA6.toInt())
        has("tecno") -> BrandBadge("T", 0xFF0B4EA2.toInt())
        has("infinix") -> BrandBadge("I", 0xFF00A651.toInt())
        has("motorola", "moto ") -> BrandBadge("M", 0xFF5C92FA.toInt())
        has("nokia") -> BrandBadge("N", 0xFF124191.toInt())
        has("sony", "xperia") -> BrandBadge("S", 0xFF111111.toInt())
        has("lg ") || n == "lg" -> BrandBadge("L", 0xFFA50034.toInt())
        has("asus", "rog") -> BrandBadge("A", 0xFF00539B.toInt())
        has("nothing") -> BrandBadge("N", 0xFF222222.toInt())
        has("iphone", "apple") -> BrandBadge("A", 0xFF555555.toInt())
        else -> BrandBadge(null, 0xFFC85035.toInt())
    }
}

/**
 * Radar search visual from the confirmed mockup: clear
 * concentric rings and cross lines, a sweep beam rotating in
 * one direction with a fading trail, the app icon in a full
 * circle at the centre (glyph small, generous padding), and
 * found phones as glowing blips with a brand badge and name
 * label — the first at the bottom-right of the circle, any
 * others spread around the rings. Tapping a blip reports its
 * index through [onPeerTap].
 *
 * The sweep runs only while the view is attached and visible,
 * at a modest frame rate, so it never drains battery in the
 * background.
 */
class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** Dark warm theme (receive) or light theme (send search). */
    var darkTheme: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    internal var peers: List<RadarPeer> = emptyList()
        set(value) {
            field = value
            contentDescription = if (value.isEmpty()) {
                "Searching radar"
            } else {
                "Radar, found: " + value.joinToString { it.name }
            }
            invalidate()
        }

    var onPeerTap: ((Int) -> Unit)? = null

    /** Sweep runs while searching; stop it once connected. */
    var sweeping: Boolean = true
        set(value) {
            field = value
            updateAnimator()
        }

    private var sweepAngle = -30f
    private var animator: ValueAnimator? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val blipCenters = mutableListOf<FloatArray>()
    private val blipLabelRects = mutableListOf<RectF?>()

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    // ---- sweep animation lifecycle ----

    private fun updateAnimator() {
        val shouldRun = sweeping && isAttachedToWindow &&
            visibility == VISIBLE && windowVisibility == VISIBLE
        if (shouldRun) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = 3600
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        sweepAngle = it.animatedValue as Float
                        invalidate()
                    }
                }
            }
            if (animator?.isRunning != true) animator?.start()
        } else {
            animator?.cancel()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimator()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimator()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimator()
    }

    // ---- drawing ----

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - dp(6f)
        if (radius <= 0f) return

        val ringColor = if (darkTheme) 0x99FFA58C.toInt() else 0x66C85035
        val faintRing = if (darkTheme) 0x55FFA58C else 0x33C85035
        val outerRing = if (darkTheme) 0xFFFFA58C.toInt() else 0xFFC85035.toInt()

        // Soft disc behind the rings.
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            cx - radius, cy - radius, cx + radius, cy + radius,
            if (darkTheme) {
                intArrayOf(0xFF5E2F24.toInt(), 0xFF3A1B10.toInt())
            } else {
                intArrayOf(0xFFFFE9E0.toInt(), 0xFFFFF3EC.toInt())
            },
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null

        canvas.save()
        val clip = Path().apply { addCircle(cx, cy, radius, Path.Direction.CW) }
        canvas.clipPath(clip)

        // Sweep trail: fading wedges behind the leading edge,
        // always rotating the same direction.
        if (sweeping) {
            val steps = 28
            val trailDegrees = 70f
            for (i in steps downTo 1) {
                val start = sweepAngle - trailDegrees * i / steps
                val alpha = (46f * (1f - i.toFloat() / steps)).toInt()
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(alpha, 0xF9, 0x8D, 0x73)
                canvas.drawArc(
                    RectF(cx - radius, cy - radius, cx + radius, cy + radius),
                    start, trailDegrees / steps + 0.6f, true, paint
                )
            }
            // Bright leading edge.
            val rad = Math.toRadians(sweepAngle.toDouble())
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f)
            paint.color = if (darkTheme) 0xFFFFC0AC.toInt() else 0xFFC85035.toInt()
            canvas.drawLine(
                cx, cy,
                cx + radius * cos(rad).toFloat(),
                cy + radius * sin(rad).toFloat(),
                paint
            )
        }

        // Cross lines (vertical, horizontal, both diagonals).
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1f)
        paint.color = faintRing
        for (deg in intArrayOf(0, 45, 90, 135)) {
            val rad = Math.toRadians(deg.toDouble())
            val dx = radius * cos(rad).toFloat()
            val dy = radius * sin(rad).toFloat()
            canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, paint)
        }

        // Concentric rings, clearly visible.
        paint.strokeWidth = dp(1.2f)
        for (fraction in floatArrayOf(0.34f, 0.56f, 0.78f)) {
            paint.color = ringColor
            canvas.drawCircle(cx, cy, radius * fraction, paint)
        }
        paint.strokeWidth = dp(1.8f)
        paint.color = outerRing
        canvas.drawCircle(cx, cy, radius - dp(1f), paint)

        // Tick marks around the rim.
        paint.strokeWidth = dp(1.4f)
        paint.color = ringColor
        for (deg in 0 until 360 step 15) {
            val rad = Math.toRadians(deg.toDouble())
            val inner = radius - dp(if (deg % 45 == 0) 9f else 6f)
            canvas.drawLine(
                cx + inner * cos(rad).toFloat(),
                cy + inner * sin(rad).toFloat(),
                cx + (radius - dp(2f)) * cos(rad).toFloat(),
                cy + (radius - dp(2f)) * sin(rad).toFloat(),
                paint
            )
        }
        canvas.restore()

        drawCentreIcon(canvas, cx, cy, radius * 0.34f)
        drawBlips(canvas, cx, cy, radius)
    }

    /** App icon in a full circle, glyph small with padding. */
    private fun drawCentreIcon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            intArrayOf(0xFFFFB199.toInt(), 0xFFF98D73.toInt(), 0xFFEE7757.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1f)
        paint.color = 0x66FFFFFF
        canvas.drawCircle(cx, cy, r - dp(0.5f), paint)

        // Paper plane + dotted orbit, scaled down inside the
        // circle so nothing touches the edge (same proportions
        // as the shrunken launcher glyph).
        val s = r / 54f * 0.82f
        fun x(v: Float) = cx + (v - 54f) * s
        fun y(v: Float) = cy + (v - 54f) * s

        paint.style = Paint.Style.FILL
        paint.color = 0xD9FFFFFF.toInt()
        val orbitDots = arrayOf(
            22.7f to 64f, 21.4f to 58.3f, 21.2f to 52.4f,
            22f to 46.6f, 23.8f to 41f, 26.6f to 35.8f,
            30.3f to 31.3f, 34.7f to 27.4f, 39.8f to 24.4f,
            45.3f to 22.3f, 51f to 21.3f, 56.9f to 21.3f,
            62.7f to 22.3f, 68.2f to 24.4f, 72.7f to 27.4f,
            77.7f to 31.2f, 81.4f to 35.8f, 84.2f to 41f
        )
        for ((dx, dy) in orbitDots) {
            canvas.drawCircle(x(dx), y(dy), 1.3f * s, paint)
        }
        paint.color = Color.WHITE
        canvas.drawCircle(x(26.7f), y(70.3f), 2.94f * s, paint)

        fun poly(color: Int, vararg pts: Float) {
            val path = Path()
            path.moveTo(x(pts[0]), y(pts[1]))
            var i = 2
            while (i < pts.size) {
                path.lineTo(x(pts[i]), y(pts[i + 1]))
                i += 2
            }
            path.close()
            paint.color = color
            canvas.drawPath(path, paint)
        }
        poly(0xFFFFFFFF.toInt(), 74.93f, 32.21f, 36.18f, 50.19f, 52.44f, 57.46f)
        poly(0xFFFFD8CA.toInt(), 74.93f, 32.21f, 52.44f, 57.46f, 60.40f, 72.33f)
        poly(0xFFFFC0AC.toInt(), 52.44f, 57.46f, 60.40f, 72.33f, 56.25f, 56.42f)
    }

    private fun drawBlips(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        blipCenters.clear()
        blipLabelRects.clear()
        if (peers.isEmpty()) return

        // First phone bottom-right, the rest spread around.
        val angles = floatArrayOf(45f, 135f, -45f, -135f, 90f, 0f, 180f, -90f)
        val fractions = floatArrayOf(0.78f, 0.78f, 0.78f, 0.78f, 0.56f, 0.56f, 0.56f, 0.56f)

        peers.forEachIndexed { index, peer ->
            val angle = angles[index % angles.size]
            val fraction = fractions[index % fractions.size]
            val rad = Math.toRadians(angle.toDouble())
            val bx = cx + radius * fraction * cos(rad).toFloat()
            val by = cy + radius * fraction * sin(rad).toFloat()
            blipCenters.add(floatArrayOf(bx, by))

            // Glow rings around the blip.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.4f)
            paint.color = 0x88F98D73.toInt()
            canvas.drawCircle(bx, by, dp(21f), paint)
            paint.color = 0x44F98D73
            canvas.drawCircle(bx, by, dp(27f), paint)

            // Brand badge.
            val badge = brandBadgeFor(peer.name)
            paint.style = Paint.Style.FILL
            paint.color = badge.color
            canvas.drawCircle(bx, by, dp(15f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f)
            paint.color = Color.WHITE
            canvas.drawCircle(bx, by, dp(15f), paint)

            if (badge.initial != null) {
                textPaint.color = Color.WHITE
                textPaint.textSize = dp(15f)
                val baseline = by - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText(badge.initial, bx, baseline, textPaint)
            } else {
                // Generic phone glyph.
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1.8f)
                paint.color = Color.WHITE
                val rect = RectF(bx - dp(5f), by - dp(8.5f), bx + dp(5f), by + dp(8.5f))
                canvas.drawRoundRect(rect, dp(2f), dp(2f), paint)
                paint.style = Paint.Style.FILL
                canvas.drawCircle(bx, by + dp(5.5f), dp(1.1f), paint)
            }

            // Name label pill under the badge, clamped on-screen.
            val label = peer.name.ifBlank { "Phone" }
            textPaint.textSize = dp(13f)
            val textWidth = textPaint.measureText(label)
            val pillW = textWidth + dp(22f)
            val pillH = dp(27f)
            var left = bx - pillW / 2f
            left = left.coerceIn(dp(2f), (width - pillW - dp(2f)).coerceAtLeast(dp(2f)))
            var top = by + dp(20f)
            if (top + pillH > height - dp(2f)) top = by - dp(20f) - pillH
            val pill = RectF(left, top, left + pillW, top + pillH)
            blipLabelRects.add(pill)
            paint.style = Paint.Style.FILL
            paint.color = if (darkTheme) 0xFFFFF3EC.toInt() else Color.WHITE
            canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, paint)
            if (!darkTheme) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1f)
                paint.color = 0xFFFFD8CA.toInt()
                canvas.drawRoundRect(pill, pillH / 2f, pillH / 2f, paint)
            }
            textPaint.color = 0xFF351A12.toInt()
            val baseline = pill.centerY() -
                (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, pill.centerX(), baseline, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP && onPeerTap != null) {
            val hitRadius = dp(30f)
            for (i in blipCenters.indices) {
                val c = blipCenters[i]
                val dx = event.x - c[0]
                val dy = event.y - c[1]
                val inLabel = blipLabelRects.getOrNull(i)
                    ?.contains(event.x, event.y) == true
                if (dx * dx + dy * dy <= hitRadius * hitRadius || inLabel) {
                    performClick()
                    onPeerTap?.invoke(i)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
