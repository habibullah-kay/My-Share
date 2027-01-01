package com.habibitservice.myshare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

// Background layers for the Now Playing screen (mockup
// v9): the full-screen cover, a black-glass shade over it
// (transparent at the top, near-black at the bottom, with
// a faint diagonal glass shine), and — for tracks with no
// cover art — the coral-circles cover from the mockup.

internal class BlackGlassView(context: Context) : View(context) {

    // 0 black glass (approved default), 1 coral glass,
    // 2 clear cover (light shade only). The theme button
    // cycles these; the choice is persisted by the caller.
    var style: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val colors = when (style) {
            1 -> intArrayOf(
                Color.parseColor("#262A140E"),
                Color.parseColor("#59351A12"),
                Color.parseColor("#E6351A12")
            )
            2 -> intArrayOf(
                Color.parseColor("#14000000"),
                Color.parseColor("#33000000"),
                Color.parseColor("#99000000")
            )
            else -> intArrayOf(
                Color.parseColor("#1A000000"),
                Color.parseColor("#4D000000"),
                Color.parseColor("#E6000000")
            )
        }
        shadePaint.shader = LinearGradient(
            0f, 0f, 0f, h, colors,
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, shadePaint)
        if (style == 2) return
        // Diagonal glass shine: two soft white bands.
        shinePaint.alpha = if (style == 1) 14 else 11
        val band = Path().apply {
            moveTo(w * 0.08f, 0f)
            lineTo(w * 0.52f, 0f)
            lineTo(w * 0.10f, h)
            lineTo(-w * 0.30f, h)
            close()
        }
        canvas.drawPath(band, shinePaint)
        shinePaint.alpha = if (style == 1) 9 else 7
        val band2 = Path().apply {
            moveTo(w * 0.62f, 0f)
            lineTo(w * 0.78f, 0f)
            lineTo(w * 0.36f, h)
            lineTo(w * 0.22f, h)
            close()
        }
        canvas.drawPath(band2, shinePaint)
    }
}

// Cover for a track with no album art: coral ground, two
// big soft coral circles, a dark disc with a music note
// and a thin ring, as in mockup v9's sample cover.
internal class NoArtCoverView(context: Context) : View(context) {

    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#8A3B28")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#66FFFFFF")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        groundPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.parseColor("#9C4630"),
                Color.parseColor("#6E2C1C"),
                Color.parseColor("#3A1A10")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, groundPaint)
        // Two overlapping coral circles, upper half.
        circlePaint.shader = RadialGradient(
            w * 0.18f, h * 0.30f, w * 0.62f,
            intArrayOf(
                Color.parseColor("#F2A488"),
                Color.parseColor("#E58A6C")
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.18f, h * 0.30f, w * 0.58f, circlePaint)
        circlePaint.shader = RadialGradient(
            w * 0.95f, h * 0.38f, w * 0.55f,
            intArrayOf(
                Color.parseColor("#EE9C7E"),
                Color.parseColor("#DE7F61")
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.98f, h * 0.38f, w * 0.52f, circlePaint)
        circlePaint.shader = null
        // Dark disc + ring + music note, centre-upper.
        val cx = w / 2f
        val cy = h * 0.325f
        val discR = w * 0.215f
        ringPaint.strokeWidth = w * 0.006f
        canvas.drawCircle(cx, cy, discR * 1.52f, ringPaint)
        canvas.drawCircle(cx, cy, discR, discPaint)
        val glyph = discR * 1.05f
        canvas.save()
        canvas.translate(cx - glyph / 2f, cy - glyph / 2f)
        drawPlayerGlyph(
            canvas, PlayerGlyph.MUSIC, glyph, Color.WHITE
        )
        canvas.restore()
        // Soft shadow where the circles meet the shade.
        val fade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, h * 0.52f, 0f, h * 0.72f,
                intArrayOf(
                    Color.parseColor("#00000000"),
                    Color.parseColor("#66000000")
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(
            RectF(0f, h * 0.52f, w, h * 0.72f), fade
        )
    }
}
