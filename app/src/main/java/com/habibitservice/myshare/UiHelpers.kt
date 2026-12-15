
package com.habibitservice.myshare

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

internal fun MainActivity.dp(v: Int): Int =
    (v * resources.displayMetrics.density).toInt()

internal fun MainActivity.solid(
    color: String,
    radius: Int,
    stroke: String? = null,
    strokeDp: Int = 0
) = GradientDrawable().apply {
    setColor(Color.parseColor(color))
    cornerRadius = dp(radius).toFloat()
    if (stroke != null) {
        setStroke(dp(strokeDp), Color.parseColor(stroke))
    }
}

internal fun MainActivity.gradient(
    top: String,
    bottom: String,
    radius: Int
) = GradientDrawable(
    GradientDrawable.Orientation.TOP_BOTTOM,
    intArrayOf(Color.parseColor(top), Color.parseColor(bottom))
).apply {
    cornerRadius = dp(radius).toFloat()
}

internal fun MainActivity.tv(
    text: String,
    size: Float,
    color: String,
    bold: Boolean = false
): TextView = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(Color.parseColor(color))
    if (bold) setTypeface(typeface, Typeface.BOLD)
}

internal fun MainActivity.lp(
    w: Int,
    h: Int,
    weight: Float = 0f
) = LinearLayout.LayoutParams(w, h, weight)

internal fun MainActivity.pill(
    label: String,
    top: String,
    bottom: String,
    action: () -> Unit
): TextView = tv(label, 18f, "#FFFFFF", true).apply {
    gravity = Gravity.CENTER
    background = gradient(top, bottom, 28)
    setPadding(dp(20), dp(15), dp(20), dp(15))
    setOnClickListener { action() }
}

internal fun MainActivity.iconButton(
    glyph: String,
    action: () -> Unit
): TextView = tv(glyph, 20f, "#FFFFFF").apply {
    gravity = Gravity.CENTER
    background = solid("#2EFFFFFF", 16, "#40FFFFFF", 1)
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
        leftMargin = dp(8)
    }
    setOnClickListener { action() }
}

internal fun MainActivity.loop(
    view: View,
    animator: ObjectAnimator
) {
    animator.repeatCount = ValueAnimator.INFINITE
    animator.repeatMode = ValueAnimator.REVERSE

    view.addOnAttachStateChangeListener(
        object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (!animator.isStarted) animator.start()
            }

            override fun onViewDetachedFromWindow(v: View) {
                animator.cancel()
            }
        }
    )

    animator.start()
}

internal fun MainActivity.pulse(view: View) {
    loop(
        view,
        ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.18f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.18f)
        ).setDuration(800)
    )
}

internal fun MainActivity.bob(
    view: View,
    delay: Long
) {
    val animator = ObjectAnimator.ofFloat(
        view,
        "translationY",
        0f,
        -dp(10).toFloat()
    ).setDuration(1300)

    animator.startDelay = delay
    loop(view, animator)
}

internal fun MainActivity.sizeText(bytes: Long): String =
    when {
        bytes < 0 -> "Unknown size"
        bytes >= 1073741824L ->
            "%.2f GB".format(bytes / 1073741824.0)

        bytes >= 1048576 ->
            "%.1f MB".format(bytes / 1048576.0)

        else -> "${bytes / 1024} KB"
    }

internal fun MainActivity.secText(seconds: Long): String =
    if (seconds < 60) {
        "$seconds sec"
    } else {
        "${seconds / 60} min ${seconds % 60} sec"
    }

internal fun MainActivity.fmtFiles(count: Int): String =
    "$count files"

internal fun MainActivity.deviceName(): String =
    try {
        Settings.Global.getString(
            contentResolver,
            "device_name"
        ) ?: Build.MODEL
    } catch (e: Exception) {
        Build.MODEL
    }
