package com.habibitservice.myshare

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView

// ---------- Swipe level indicator (volume / brightness) ----------
//
// Round indicator in the CENTRE of the screen (preview29,
// user request): dark glass circle, coral Glass Orb icon,
// percent under it, and a coral arc ring around the edge
// showing the level. Volume and brightness share this same
// round centre look; the swipe gestures themselves are
// unchanged. Only this circle animates (pop/fade in, arc
// follows the finger, fade out) — the rest of the player
// stays still.

// Coral arc ring drawn around the indicator circle.
private class LevelRingView(context: Context) : View(context) {
    var fraction: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val density =
        context.resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#40FFFFFF")
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#F98D73")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 8f * density
        val rect = RectF(
            inset, inset, width - inset, height - inset
        )
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        if (fraction > 0f) {
            canvas.drawArc(
                rect, -90f, fraction * 360f, false, arcPaint
            )
        }
    }
}

internal class LevelIndicator(
    private val context: Context,
    parent: FrameLayout
) {
    private val density =
        context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val ring = LevelRingView(context)
    private val icon = appIconView(
        context, AppIcon.VOLUME, 46, "#FFFFFF", insetDp = 5
    )
    private val percent = TextView(context).apply {
        textSize = 17f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    private val box = FrameLayout(context).apply {
        background =
            android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable
                    .Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#E62B1A12"),
                    Color.parseColor("#CC140B09")
                )
            ).apply {
                shape =
                    android.graphics.drawable.GradientDrawable
                        .OVAL
                setStroke(dp(1), Color.parseColor("#66F98D73"))
            }
        elevation = dp(12).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(
                view: View, outline: Outline
            ) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        alpha = 0f
        visibility = View.INVISIBLE
        isClickable = false
        isFocusable = false
    }

    init {
        box.addView(
            ring,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        box.addView(
            icon,
            FrameLayout.LayoutParams(dp(46), dp(46)).apply {
                gravity = Gravity.CENTER
                bottomMargin = dp(30)
            }
        )
        box.addView(
            percent,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                topMargin = dp(38)
            }
        )
        // Centre of the screen, not either side (preview29).
        parent.addView(
            box,
            FrameLayout.LayoutParams(dp(140), dp(140)).apply {
                gravity = Gravity.CENTER
            }
        )
    }

    // side is kept for the existing callers (audio volume,
    // video right-volume / left-brightness) but no longer
    // moves the indicator: it always shows in the centre.
    fun show(iconKind: AppIcon, fraction: Float, side: Int) {
        val f = fraction.coerceIn(0f, 1f)
        icon.setIcon(iconKind)
        percent.text = "${(f * 100).toInt()}%"
        ring.fraction = f
        box.animate().cancel()
        if (box.visibility != View.VISIBLE) {
            box.visibility = View.VISIBLE
            box.alpha = 0f
            box.scaleX = 0.85f
            box.scaleY = 0.85f
            box.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(180)
                .setInterpolator(OvershootInterpolator(1.4f))
                .start()
        } else {
            box.alpha = 1f
            box.scaleX = 1f
            box.scaleY = 1f
        }
    }

    fun hideSoon() {
        box.animate().cancel()
        box.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f)
            .setStartDelay(650).setDuration(300)
            .withEndAction { box.visibility = View.INVISIBLE }
            .start()
    }
}

// ---------- Volume / brightness level helpers ----------

internal fun volumeFraction(context: Context): Float {
    return try {
        val am = context.getSystemService(Context.AUDIO_SERVICE)
            as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) 0f
        else am.getStreamVolume(AudioManager.STREAM_MUSIC)
            .toFloat() / max
    } catch (_: Exception) {
        0f
    }
}

internal fun setVolumeFraction(context: Context, fraction: Float) {
    try {
        val am = context.getSystemService(Context.AUDIO_SERVICE)
            as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val level = (fraction.coerceIn(0f, 1f) * max)
            .toInt().coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
    } catch (_: Exception) {
    }
}

internal fun brightnessFraction(activity: Activity): Float {
    val window = activity.window.attributes.screenBrightness
    if (window in 0f..1f) return window
    return try {
        Settings.System.getInt(
            activity.contentResolver,
            Settings.System.SCREEN_BRIGHTNESS
        ) / 255f
    } catch (_: Exception) {
        0.5f
    }
}

internal fun setBrightnessFraction(
    activity: Activity,
    fraction: Float
) {
    try {
        val attrs = activity.window.attributes
        attrs.screenBrightness =
            fraction.coerceIn(0.01f, 1f)
        activity.window.attributes = attrs
    } catch (_: Exception) {
    }
}
