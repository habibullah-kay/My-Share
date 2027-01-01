package com.habibitservice.myshare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.min

// Plain line icons for the Now Playing screen, drawn to
// match the reference the user supplied (2026-12-26):
// thin white glyphs, no orb behind them. The repeat loop
// keeps a small gap before its arrow, as corrected on the
// mockup (v8/v9). Colours stay the app's coral family;
// the glyph colour itself is passed by the caller.

internal enum class PlayerGlyph {
    CHEVRON_DOWN, THEME, DOTS, HEART, EQ, PLAYLIST,
    REPLAY10, FORWARD10, SHUFFLE, PREV, NEXT,
    REPEAT, REPEAT_ONE, PLAY, PAUSE, CHECK_BADGE, MUSIC
}

internal class PlayerGlyphView(
    context: Context,
    glyph: PlayerGlyph,
    color: String = "#FFFFFF"
) : View(context) {

    var glyph: PlayerGlyph = glyph
        private set
    private var glyphColor: Int = Color.parseColor(color)
    // Heart: filled when favourite, outline when not.
    var filled: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    fun setGlyph(glyph: PlayerGlyph, color: String? = null) {
        this.glyph = glyph
        if (color != null) glyphColor = Color.parseColor(color)
        invalidate()
    }

    fun setGlyphColor(color: String) {
        glyphColor = Color.parseColor(color)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        val size = min(w, h).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate(
            paddingLeft + (w - size) / 2f,
            paddingTop + (h - size) / 2f
        )
        drawPlayerGlyph(canvas, glyph, size, glyphColor, filled)
        canvas.restore()
    }
}

// Helper to build a tappable glyph button of a fixed dp
// size; padding insets the glyph inside the touch area.
internal fun playerGlyphButton(
    context: Context,
    glyph: PlayerGlyph,
    sizeDp: Int,
    insetDp: Int,
    color: String = "#FFFFFF",
    description: String,
    action: () -> Unit
): PlayerGlyphView {
    val density = context.resources.displayMetrics.density
    val size = (sizeDp * density).toInt()
    val inset = (insetDp * density).toInt()
    return PlayerGlyphView(context, glyph, color).apply {
        setPadding(inset, inset, inset, inset)
        layoutParams =
            android.widget.LinearLayout.LayoutParams(size, size)
        isClickable = true
        isFocusable = true
        contentDescription = description
        setOnClickListener { action() }
    }
}

// All coordinates are in a 24-unit box, like AppIcons.
private class GlyphPen(
    private val canvas: Canvas,
    sizePx: Float,
    color: Int,
    strokeUnits: Float = 1.9f
) {
    private val s = sizePx / 24f
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeUnits * s
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        canvas.drawLine(x1 * s, y1 * s, x2 * s, y2 * s, stroke)

    fun poly(
        vararg pts: Float,
        close: Boolean = false,
        filled: Boolean = false
    ) {
        val path = Path()
        path.moveTo(pts[0] * s, pts[1] * s)
        var i = 2
        while (i < pts.size) {
            path.lineTo(pts[i] * s, pts[i + 1] * s)
            i += 2
        }
        if (close) path.close()
        canvas.drawPath(path, if (filled) fill else stroke)
    }

    fun path(build: Path.(Float) -> Unit, filled: Boolean = false) {
        val p = Path()
        p.build(s)
        canvas.drawPath(p, if (filled) fill else stroke)
    }

    fun circle(cx: Float, cy: Float, r: Float, filled: Boolean = false) =
        canvas.drawCircle(
            cx * s, cy * s, r * s, if (filled) fill else stroke
        )

    fun arc(
        cx: Float, cy: Float, r: Float,
        start: Float, sweep: Float
    ) = canvas.drawArc(
        RectF(
            (cx - r) * s, (cy - r) * s,
            (cx + r) * s, (cy + r) * s
        ),
        start, sweep, false, stroke
    )

    fun text(value: String, cx: Float, cy: Float, sizeUnits: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fill.color
            textSize = sizeUnits * s
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val fm = paint.fontMetrics
        canvas.drawText(
            value, cx * s,
            cy * s - (fm.ascent + fm.descent) / 2f, paint
        )
    }
}

internal fun drawPlayerGlyph(
    canvas: Canvas,
    glyph: PlayerGlyph,
    sizePx: Float,
    color: Int,
    filled: Boolean = false
) {
    val p = GlyphPen(canvas, sizePx, color)
    when (glyph) {
        PlayerGlyph.CHEVRON_DOWN ->
            p.poly(4.5f, 8.5f, 12f, 16f, 19.5f, 8.5f)
        PlayerGlyph.THEME -> {
            // T-shirt with a small swap arrow, as in the
            // reference's theme icon.
            p.path({ s ->
                moveTo(8.6f * s, 4.2f * s)
                lineTo(4f * s, 7.6f * s)
                lineTo(6.4f * s, 10.6f * s)
                lineTo(8.6f * s, 9.2f * s)
                lineTo(8.6f * s, 19.6f * s)
                lineTo(15.4f * s, 19.6f * s)
                lineTo(15.4f * s, 9.2f * s)
                lineTo(17.6f * s, 10.6f * s)
                lineTo(20f * s, 7.6f * s)
                lineTo(15.4f * s, 4.2f * s)
                quadTo(
                    14.4f * s, 6.2f * s,
                    12f * s, 6.2f * s
                )
                quadTo(
                    9.6f * s, 6.2f * s,
                    8.6f * s, 4.2f * s
                )
                close()
            })
            p.poly(13.4f, 21.6f, 17.4f, 21.6f)
            p.poly(15.9f, 20.3f, 17.6f, 21.6f, 15.9f, 22.9f)
        }
        PlayerGlyph.DOTS -> {
            p.circle(12f, 5f, 1.6f, filled = true)
            p.circle(12f, 12f, 1.6f, filled = true)
            p.circle(12f, 19f, 1.6f, filled = true)
        }
        PlayerGlyph.HEART -> p.path({ s ->
            moveTo(12f * s, 20.4f * s)
            cubicTo(
                5.6f * s, 15.8f * s, 3.4f * s, 12.4f * s,
                3.4f * s, 9.2f * s
            )
            cubicTo(
                3.4f * s, 6.4f * s, 5.5f * s, 4.4f * s,
                8.1f * s, 4.4f * s
            )
            cubicTo(
                9.8f * s, 4.4f * s, 11.2f * s, 5.3f * s,
                12f * s, 6.6f * s
            )
            cubicTo(
                12.8f * s, 5.3f * s, 14.2f * s, 4.4f * s,
                15.9f * s, 4.4f * s
            )
            cubicTo(
                18.5f * s, 4.4f * s, 20.6f * s, 6.4f * s,
                20.6f * s, 9.2f * s
            )
            cubicTo(
                20.6f * s, 12.4f * s, 18.4f * s, 15.8f * s,
                12f * s, 20.4f * s
            )
            close()
        }, filled = filled)
        PlayerGlyph.EQ -> {
            // Two sliders, left knob low, right knob high,
            // as in the reference.
            p.line(8f, 4.5f, 8f, 19.5f)
            p.line(16f, 4.5f, 16f, 19.5f)
            p.circle(8f, 15.5f, 2.7f)
            p.circle(16f, 8.5f, 2.7f)
        }
        PlayerGlyph.PLAYLIST -> {
            p.poly(
                3.5f, 5.5f, 8f, 8f, 3.5f, 10.5f,
                close = true, filled = true
            )
            p.line(10.5f, 8f, 20.5f, 8f)
            p.line(3.5f, 13.5f, 20.5f, 13.5f)
            p.line(3.5f, 18.5f, 20.5f, 18.5f)
        }
        PlayerGlyph.REPLAY10 -> {
            p.arc(12f, 12.6f, 7.6f, -55f, 295f)
            p.poly(6.2f, 2.8f, 4.4f, 6.6f, 8.6f, 6.4f)
            p.text("10", 12f, 13.2f, 7.2f)
        }
        PlayerGlyph.FORWARD10 -> {
            p.arc(12f, 12.6f, 7.6f, 235f, 295f)
            p.poly(17.8f, 2.8f, 19.6f, 6.6f, 15.4f, 6.4f)
            p.text("10", 12f, 13.2f, 7.2f)
        }
        PlayerGlyph.SHUFFLE -> {
            p.poly(4f, 6.5f, 9f, 6.5f, 15f, 17.5f, 19.5f, 17.5f)
            p.poly(16.8f, 14.8f, 19.8f, 17.5f, 16.8f, 20.2f)
            p.poly(4f, 17.5f, 9f, 17.5f, 12f, 12.8f)
            p.poly(13.8f, 9.8f, 15f, 6.5f, 19.5f, 6.5f)
            p.poly(16.8f, 3.8f, 19.8f, 6.5f, 16.8f, 9.2f)
        }
        PlayerGlyph.PREV -> {
            p.line(5.6f, 6f, 5.6f, 18f)
            p.poly(
                18.5f, 6f, 9.8f, 12f, 18.5f, 18f,
                close = true, filled = true
            )
        }
        PlayerGlyph.NEXT -> {
            p.line(18.4f, 6f, 18.4f, 18f)
            p.poly(
                5.5f, 6f, 14.2f, 12f, 5.5f, 18f,
                close = true, filled = true
            )
        }
        PlayerGlyph.REPEAT, PlayerGlyph.REPEAT_ONE -> {
            // Rounded-square loop with a small gap before
            // the arrow at the bottom-left (mockup v8/v9:
            // সামান্য ফাঁক, not a wide one).
            p.path({ s ->
                moveTo(11.2f * s, 19.4f * s)
                lineTo(16.9f * s, 19.4f * s)
                quadTo(
                    19.4f * s, 19.4f * s,
                    19.4f * s, 16.9f * s
                )
                lineTo(19.4f * s, 7.1f * s)
                quadTo(
                    19.4f * s, 4.6f * s,
                    16.9f * s, 4.6f * s
                )
                lineTo(7.1f * s, 4.6f * s)
                quadTo(
                    4.6f * s, 4.6f * s,
                    4.6f * s, 7.1f * s
                )
                lineTo(4.6f * s, 13.6f * s)
            })
            // Arrow head pointing down-left, just past the
            // small gap at the end of the loop.
            p.poly(8.6f, 14.6f, 5.2f, 18.2f, 9.6f, 18.6f)
            if (glyph == PlayerGlyph.REPEAT_ONE) {
                p.text("1", 12f, 12.2f, 8.6f)
            }
        }
        PlayerGlyph.PLAY -> p.poly(
            8.2f, 5.2f, 19.2f, 12f, 8.2f, 18.8f,
            close = true, filled = true
        )
        PlayerGlyph.PAUSE -> {
            p.path({ s ->
                addRoundRect(
                    RectF(6.6f * s, 5.4f * s, 10.2f * s, 18.6f * s),
                    1.4f * s, 1.4f * s, Path.Direction.CW
                )
            }, filled = true)
            p.path({ s ->
                addRoundRect(
                    RectF(13.8f * s, 5.4f * s, 17.4f * s, 18.6f * s),
                    1.4f * s, 1.4f * s, Path.Direction.CW
                )
            }, filled = true)
        }
        PlayerGlyph.CHECK_BADGE -> {
            val badge = GlyphPen(canvas, sizePx, color)
            badge.circle(12f, 12f, 10f, filled = true)
            val tick = GlyphPen(canvas, sizePx, Color.WHITE, 2.4f)
            tick.poly(7.4f, 12.6f, 10.6f, 15.8f, 16.8f, 8.6f)
        }
        PlayerGlyph.MUSIC -> {
            p.path({ s ->
                moveTo(9.2f * s, 18.2f * s)
                lineTo(9.2f * s, 5.4f * s)
                lineTo(19.2f * s, 3.8f * s)
                lineTo(19.2f * s, 16.2f * s)
            })
            p.circle(6.7f, 18.2f, 2.6f, filled = true)
            p.circle(16.7f, 16.2f, 2.6f, filled = true)
        }
    }
}
