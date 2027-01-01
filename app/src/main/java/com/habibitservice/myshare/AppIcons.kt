package com.habibitservice.myshare

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// ---------- Glass Orb icons (set 3, preview7) ----------
// User-chosen set 3 from mockup-icons-v2.png: coral glass
// orb, white glyph, top highlight. Drawn on canvas; glyph
// in a 24-unit box inset inside the orb. The colour a
// caller passes now selects the orb state: saturated or
// white = full coral orb; muted brown/grey = pale orb with
// muted glyph (unselected tab, shuffle/repeat off), so
// state stays readable. Fully transparent colour draws
// nothing (unselected checkbox).
// API (also for player screens):
//   appIconView(context, AppIcon.PLAY, 28, "#FFFFFF")
//   appIconDrawable(context, AppIcon.SEND, 20, "#FFFFFF")
//   view.setIcon(AppIcon.PAUSE) / setIcon(icon, "#C85035")
//   textView.setAppIconStart(AppIcon.SEND, 18, "#FFFFFF")
//   fileIcon("song.mp3") -> MUSIC; entryIcon(kind)
// XML: <com.habibitservice.myshare.AppIconView
//   app:icon="folder" app:iconColor="#C85035" ... />
// Padding insets the drawing inside its tile/background.

internal enum class AppIcon {
    HOME, FOLDER, MENU, MUSIC, VIDEO, SETTINGS, HISTORY,
    INFO, IMAGE, DOCUMENT, APP, ARCHIVE, CHART, SLIDES,
    PHONE, CAMERA, SCAN, SEND, RECEIVE, UPLOAD, DOWNLOAD,
    PLAY, PAUSE, PREV, NEXT, SHUFFLE, REPEAT, REPEAT_ONE,
    SEARCH, CHECK, CLOSE, WARNING, CHEVRON_LEFT,
    CHEVRON_RIGHT, ARROW_UP, ARROW_DOWN, FULLSCREEN,
    VOLUME, VOLUME_OFF, BRIGHTNESS, REFRESH, CLEAN, LOG, GRID, LIST,
    CHEVRON_DOWN, DOTS, SHARE_OUT, SUBTITLE, EQUALIZER,
    ROTATE_SCREEN, PLAYLIST
}

internal const val ICON_CORAL = "#F98D73"
internal const val ICON_CORAL_DARK = "#C85035"

internal fun fileIcon(name: String): AppIcon =
    when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" ->
            AppIcon.IMAGE
        "mp4", "mkv", "avi", "mov", "3gp", "webm", "m4v" ->
            AppIcon.VIDEO
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" ->
            AppIcon.MUSIC
        "apk" -> AppIcon.APP
        "zip", "rar", "7z" -> AppIcon.ARCHIVE
        "xls", "xlsx", "csv", "ods" -> AppIcon.CHART
        "ppt", "pptx", "odp" -> AppIcon.SLIDES
        else -> AppIcon.DOCUMENT
    }

// Entry.kind: 0 image, 1 video, 2 audio, 3 document, 4 app.
internal fun entryIcon(kind: Int): AppIcon = when (kind) {
    0 -> AppIcon.IMAGE
    1 -> AppIcon.VIDEO
    2 -> AppIcon.MUSIC
    3 -> AppIcon.DOCUMENT
    4 -> AppIcon.APP
    else -> AppIcon.FOLDER
}

internal class AppIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var icon: AppIcon = AppIcon.DOCUMENT
        private set
    var iconColor: Int = Color.parseColor(ICON_CORAL_DARK)
        private set

    init {
        if (attrs != null) {
            val a = context.obtainStyledAttributes(attrs, R.styleable.AppIconView)
            val index = a.getInt(R.styleable.AppIconView_icon, -1)
            if (index in AppIcon.values().indices) {
                icon = AppIcon.values()[index]
            }
            iconColor = a.getColor(R.styleable.AppIconView_iconColor, iconColor)
            a.recycle()
        }
        isClickable = false
        isFocusable = false
    }

    fun setIcon(icon: AppIcon, color: String? = null) {
        this.icon = icon
        if (color != null) iconColor = Color.parseColor(color)
        invalidate()
    }

    fun setIconColor(color: String) {
        iconColor = Color.parseColor(color)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val def = (24 * resources.displayMetrics.density).toInt() +
            paddingLeft + paddingRight
        setMeasuredDimension(
            resolveSize(def, widthMeasureSpec),
            resolveSize(def, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        val size = min(w, h).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate(paddingLeft + (w - size) / 2f,
            paddingTop + (h - size) / 2f)
        drawAppIcon(canvas, icon, size, iconColor, 255)
        canvas.restore()
    }
}

internal class AppIconDrawable(
    private val icon: AppIcon,
    private val color: Int,
    private val sizePx: Int
) : Drawable() {
    private var alphaValue = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = min(b.width(), b.height()).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate(b.left + (b.width() - size) / 2f,
            b.top + (b.height() - size) / 2f)
        drawAppIcon(canvas, icon, size, color, alphaValue)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        // Colour is fixed at creation; tint via a new drawable.
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx
}

internal fun appIconView(
    context: Context,
    icon: AppIcon,
    sizeDp: Int = 24,
    color: String = ICON_CORAL_DARK,
    insetDp: Int = 0
): AppIconView {
    val density = context.resources.displayMetrics.density
    val size = (sizeDp * density).toInt()
    val inset = (insetDp * density).toInt()
    return AppIconView(context).apply {
        setIcon(icon, color)
        setPadding(inset, inset, inset, inset)
        layoutParams = android.widget.LinearLayout.LayoutParams(size, size)
    }
}

internal fun appIconDrawable(
    context: Context,
    icon: AppIcon,
    sizeDp: Int = 20,
    color: String = ICON_CORAL_DARK
): AppIconDrawable {
    val size = (sizeDp * context.resources.displayMetrics.density).toInt()
    return AppIconDrawable(icon, Color.parseColor(color), size)
}

// Icon before the text of a button/label, centred with it.
internal fun TextView.setAppIconStart(
    icon: AppIcon,
    sizeDp: Int = 18,
    color: String = "#FFFFFF"
) {
    val d = appIconDrawable(context, icon, sizeDp, color)
    compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
    setCompoundDrawablesRelativeWithIntrinsicBounds(d, null, null, null)
}

// ---------- Drawing ----------

// Small helper: all coordinates are in the 24-unit box.
private class Pen(
    private val canvas: Canvas,
    sizePx: Float,
    color: Int,
    alpha: Int
) {
    private val s = sizePx / 24f
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.3f * s
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
        this.alpha = alpha
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
        this.alpha = alpha
    }

    fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        canvas.drawLine(x1 * s, y1 * s, x2 * s, y2 * s, stroke)

    fun poly(vararg pts: Float, close: Boolean = false,
             filled: Boolean = false) {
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

    fun circle(cx: Float, cy: Float, r: Float, filled: Boolean = false) =
        canvas.drawCircle(cx * s, cy * s, r * s, if (filled) fill else stroke)

    fun rect(x: Float, y: Float, w: Float, h: Float,
             radius: Float = 2f, filled: Boolean = false) =
        canvas.drawRoundRect(RectF(x * s, y * s, (x + w) * s, (y + h) * s),
            radius * s, radius * s, if (filled) fill else stroke)

    fun arc(cx: Float, cy: Float, r: Float, start: Float, sweep: Float) =
        canvas.drawArc(RectF((cx - r) * s, (cy - r) * s,
            (cx + r) * s, (cy + r) * s), start, sweep, false, stroke)

    fun textOne() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fill.color
            alpha = fill.alpha
            textSize = 8.5f * s
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("1", 12f * s, 15.2f * s, paint)
    }
}

internal fun drawAppIcon(canvas: Canvas, icon: AppIcon,
                         sizePx: Float, color: Int, alpha: Int) {
    if (alpha <= 0 || Color.alpha(color) <= 0) return
    val hsv = FloatArray(3)
    Color.colorToHSV(color, hsv)
    // Muted caller colour = inactive state: pale orb.
    val muted = hsv[1] in 0.05f..0.42f && hsv[2] in 0.35f..0.85f
    val c = sizePx / 2f
    val r = sizePx / 2f
    // Coral glass body: light from the top-left.
    val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            c - r * 0.35f, c - r * 0.45f, r * 1.55f,
            if (muted) {
                intArrayOf(
                    Color.parseColor("#F8E7DE"),
                    Color.parseColor("#EFD8CC"),
                    Color.parseColor("#E2C4B6")
                )
            } else {
                intArrayOf(
                    Color.parseColor("#FFD6C2"),
                    Color.parseColor("#F9A583"),
                    Color.parseColor("#EE7E5C")
                )
            },
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        this.alpha = alpha
    }
    canvas.drawCircle(c, c, r, body)
    // Inner shadow along the bottom inside edge.
    val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = sizePx * 0.07f
        this.color = Color.parseColor(
            if (muted) "#C9A08E" else "#C85035"
        )
        this.alpha = (alpha * 0.35f).toInt()
    }
    val inset = sizePx * 0.045f
    canvas.drawArc(
        RectF(inset, inset, sizePx - inset, sizePx - inset),
        25f, 130f, false, inner
    )
    // Specular highlight: soft white ellipse near the top,
    // clipped to the orb (mockup's glass shine).
    canvas.save()
    val clip = Path().apply {
        addCircle(c, c, r, Path.Direction.CW)
    }
    canvas.clipPath(clip)
    val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Color.WHITE
        this.alpha = (alpha * if (muted) 0.45f else 0.55f).toInt()
    }
    canvas.drawOval(
        RectF(
            c - r * 0.52f, c - r * 0.92f,
            c + r * 0.52f, c - r * 0.38f
        ), shine
    )
    canvas.restore()
    // Fine rim so the orb reads on coral backgrounds too.
    val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, sizePx * 0.02f)
        this.color = Color.parseColor(
            if (muted) "#D8B4A4" else "#E8836B"
        )
        this.alpha = (alpha * 0.8f).toInt()
    }
    canvas.drawCircle(c, c, r - rim.strokeWidth / 2f, rim)
    // White glyph, inset inside the orb.
    val glyphSize = sizePx * 0.62f
    canvas.save()
    canvas.translate((sizePx - glyphSize) / 2f,
        (sizePx - glyphSize) / 2f)
    drawGlyph(
        canvas, icon, glyphSize,
        if (muted) Color.parseColor("#B98A7C") else Color.WHITE,
        alpha
    )
    canvas.restore()
}

private fun drawGlyph(canvas: Canvas, icon: AppIcon,
                      sizePx: Float, color: Int, alpha: Int) {
    val p = Pen(canvas, sizePx, color, alpha)
    when (icon) {
        AppIcon.HOME -> {
            p.poly(4f, 11f, 12f, 4f, 20f, 11f)
            p.poly(6f, 9.5f, 6f, 20f, 18f, 20f, 18f, 9.5f)
            p.poly(10f, 20f, 10f, 14.5f, 14f, 14.5f, 14f, 20f)
        }
        AppIcon.FOLDER -> p.poly(
            3f, 19f, 3f, 6f, 9f, 6f, 11f, 8.5f,
            21f, 8.5f, 21f, 19f, close = true
        )
        AppIcon.MENU -> {
            p.line(5f, 7f, 19f, 7f)
            p.line(5f, 12f, 19f, 12f)
            p.line(5f, 17f, 19f, 17f)
        }
        AppIcon.MUSIC -> {
            p.line(9.4f, 18f, 9.4f, 5f)
            p.line(19.4f, 16f, 19.4f, 3.5f)
            p.line(9.4f, 5f, 19.4f, 3.5f)
            p.circle(6.8f, 18f, 2.6f)
            p.circle(16.8f, 16f, 2.6f)
        }
        AppIcon.VIDEO -> {
            p.rect(3f, 6f, 13f, 12f, 2.5f)
            p.poly(16f, 10.5f, 21f, 7.5f, 21f, 16.5f, 16f, 13.5f, close = true)
            p.poly(7.5f, 9.5f, 12f, 12f, 7.5f, 14.5f, close = true, filled = true)
        }
        AppIcon.SETTINGS -> {
            p.circle(12f, 12f, 3.2f)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                p.line(
                    12f + 5.2f * cos(a).toFloat(),
                    12f + 5.2f * sin(a).toFloat(),
                    12f + 7.6f * cos(a).toFloat(),
                    12f + 7.6f * sin(a).toFloat()
                )
            }
        }
        AppIcon.HISTORY -> {
            p.circle(12f, 12f, 8.2f)
            p.line(12f, 12f, 12f, 7.6f)
            p.line(12f, 12f, 15.4f, 14f)
        }
        AppIcon.INFO -> {
            p.circle(12f, 12f, 8.5f)
            p.circle(12f, 8f, 0.4f, filled = true)
            p.line(12f, 11f, 12f, 16f)
        }
        AppIcon.IMAGE -> {
            p.rect(3.5f, 5f, 17f, 14f, 2.5f)
            p.circle(8.5f, 10f, 1.8f)
            p.poly(5f, 17f, 10f, 12.5f, 13.5f, 15.5f, 16f, 13.5f, 19.5f, 17f)
        }
        AppIcon.DOCUMENT -> {
            p.poly(7f, 3.5f, 14f, 3.5f, 18f, 7.5f, 18f, 20.5f, 7f, 20.5f, close = true)
            p.poly(14f, 3.5f, 14f, 7.5f, 18f, 7.5f)
            p.line(9.8f, 12f, 15.2f, 12f)
            p.line(9.8f, 15.5f, 15.2f, 15.5f)
        }
        AppIcon.APP -> {
            p.rect(6f, 9f, 12f, 9f, 2.5f)
            p.line(9f, 9f, 7.5f, 5.5f)
            p.line(15f, 9f, 16.5f, 5.5f)
            p.circle(9.8f, 13f, 0.5f, filled = true)
            p.circle(14.2f, 13f, 0.5f, filled = true)
            p.line(9.5f, 18f, 9.5f, 20.5f)
            p.line(14.5f, 18f, 14.5f, 20.5f)
        }
        AppIcon.ARCHIVE -> {
            p.rect(4f, 4.5f, 16f, 4.5f, 1.5f)
            p.poly(6f, 9f, 6f, 19.5f, 18f, 19.5f, 18f, 9f)
            p.line(10f, 13.5f, 14f, 13.5f)
        }
        AppIcon.CHART -> {
            p.poly(5f, 4f, 5f, 19f, 20f, 19f)
            p.line(9f, 19f, 9f, 13f)
            p.line(13f, 19f, 13f, 9f)
            p.line(17f, 19f, 17f, 15f)
        }
        AppIcon.SLIDES -> {
            p.rect(3.5f, 4.5f, 17f, 11f, 2f)
            p.poly(7f, 12.5f, 10.5f, 9f, 13.5f, 11f, 17f, 7.5f)
            p.poly(8f, 20.5f, 12f, 15.5f, 16f, 20.5f)
        }
        AppIcon.PHONE -> {
            p.rect(7f, 3f, 10f, 18f, 2.5f)
            p.line(10.5f, 18f, 13.5f, 18f)
        }
        AppIcon.CAMERA -> {
            p.rect(3f, 7f, 18f, 13f, 2.5f)
            p.poly(8.5f, 7f, 10f, 4.5f, 14f, 4.5f, 15.5f, 7f)
            p.circle(12f, 13.5f, 3.4f)
        }
        AppIcon.SCAN -> {
            p.poly(9f, 4f, 4f, 4f, 4f, 9f)
            p.poly(15f, 4f, 20f, 4f, 20f, 9f)
            p.poly(20f, 15f, 20f, 20f, 15f, 20f)
            p.poly(9f, 20f, 4f, 20f, 4f, 15f)
            p.line(7f, 12f, 17f, 12f)
        }
        AppIcon.SEND -> {
            p.poly(21f, 3f, 10.5f, 21f, 8f, 13.5f, 3f, 11f, close = true)
            p.line(8f, 13.5f, 21f, 3f)
        }
        AppIcon.RECEIVE, AppIcon.DOWNLOAD -> {
            p.line(12f, 4f, 12f, 15f)
            p.poly(7f, 10.5f, 12f, 15.5f, 17f, 10.5f)
            p.poly(4f, 16.5f, 4f, 20f, 20f, 20f, 20f, 16.5f)
        }
        AppIcon.UPLOAD -> {
            p.line(12f, 15f, 12f, 4.5f)
            p.poly(7f, 9.5f, 12f, 4.5f, 17f, 9.5f)
            p.poly(4f, 16.5f, 4f, 20f, 20f, 20f, 20f, 16.5f)
        }
        AppIcon.PLAY -> p.poly(
            8f, 5.5f, 19f, 12f, 8f, 18.5f,
            close = true, filled = true
        )
        AppIcon.PAUSE -> {
            p.rect(7f, 5.5f, 3.4f, 13f, 1.2f, filled = true)
            p.rect(13.6f, 5.5f, 3.4f, 13f, 1.2f, filled = true)
        }
        AppIcon.PREV -> {
            p.line(6f, 5.5f, 6f, 18.5f)
            p.poly(18f, 5.5f, 9.5f, 12f, 18f, 18.5f, close = true, filled = true)
        }
        AppIcon.NEXT -> {
            p.line(18f, 5.5f, 18f, 18.5f)
            p.poly(6f, 5.5f, 14.5f, 12f, 6f, 18.5f, close = true, filled = true)
        }
        AppIcon.SHUFFLE -> {
            p.poly(4f, 6.5f, 9f, 6.5f, 15f, 17.5f, 19.5f, 17.5f)
            p.poly(16.8f, 14.8f, 19.8f, 17.5f, 16.8f, 20.2f)
            p.poly(4f, 17.5f, 9f, 17.5f, 12f, 12.8f)
            p.poly(13.8f, 9.8f, 15f, 6.5f, 19.5f, 6.5f)
            p.poly(16.8f, 3.8f, 19.8f, 6.5f, 16.8f, 9.2f)
        }
        AppIcon.REPEAT -> {
            p.poly(5f, 9f, 17f, 9f)
            p.poly(14f, 5.8f, 17.2f, 9f, 14f, 12.2f)
            p.poly(19f, 15f, 7f, 15f)
            p.poly(10f, 11.8f, 6.8f, 15f, 10f, 18.2f)
        }
        AppIcon.REPEAT_ONE -> {
            p.poly(5f, 7.5f, 17f, 7.5f)
            p.poly(14f, 4.6f, 17.2f, 7.5f, 14f, 10.4f)
            p.poly(19f, 16.5f, 7f, 16.5f)
            p.poly(10f, 13.6f, 6.8f, 16.5f, 10f, 19.4f)
            p.textOne()
        }
        AppIcon.SEARCH -> {
            p.circle(10.5f, 10.5f, 6f)
            p.line(15f, 15f, 20f, 20f)
        }
        AppIcon.CHECK -> p.poly(5f, 12.5f, 10f, 17.5f, 19f, 6.5f)
        AppIcon.CLOSE -> {
            p.line(6f, 6f, 18f, 18f)
            p.line(18f, 6f, 6f, 18f)
        }
        AppIcon.WARNING -> {
            p.poly(12f, 4f, 21f, 20f, 3f, 20f, close = true)
            p.line(12f, 10f, 12f, 14.5f)
            p.circle(12f, 17.2f, 0.5f, filled = true)
        }
        AppIcon.CHEVRON_LEFT -> p.poly(14.5f, 5f, 8f, 12f, 14.5f, 19f)
        AppIcon.CHEVRON_RIGHT -> p.poly(9.5f, 5f, 16f, 12f, 9.5f, 19f)
        AppIcon.ARROW_UP -> {
            p.line(12f, 19f, 12f, 5.5f)
            p.poly(6.5f, 10.5f, 12f, 5f, 17.5f, 10.5f)
        }
        AppIcon.ARROW_DOWN -> {
            p.line(12f, 5f, 12f, 18.5f)
            p.poly(6.5f, 13.5f, 12f, 19f, 17.5f, 13.5f)
        }
        AppIcon.FULLSCREEN -> {
            p.poly(9f, 4f, 4f, 4f, 4f, 9f)
            p.poly(15f, 4f, 20f, 4f, 20f, 9f)
            p.poly(20f, 15f, 20f, 20f, 15f, 20f)
            p.poly(9f, 20f, 4f, 20f, 4f, 15f)
        }
        AppIcon.VOLUME -> {
            p.poly(4f, 10f, 8f, 10f, 13f, 5.5f, 13f, 18.5f, 8f, 14f, 4f, 14f, close = true)
            p.arc(14.5f, 12f, 3.5f, -55f, 110f)
            p.arc(14.5f, 12f, 6f, -55f, 110f)
        }
        AppIcon.VOLUME_OFF -> {
            p.poly(4f, 10f, 8f, 10f, 13f, 5.5f, 13f, 18.5f, 8f, 14f, 4f, 14f, close = true)
            p.line(16f, 9.5f, 21f, 14.5f)
            p.line(21f, 9.5f, 16f, 14.5f)
        }
        AppIcon.BRIGHTNESS -> {
            p.circle(12f, 12f, 4f)
            p.line(12f, 2.5f, 12f, 5f)
            p.line(12f, 19f, 12f, 21.5f)
            p.line(2.5f, 12f, 5f, 12f)
            p.line(19f, 12f, 21.5f, 12f)
            p.line(5.2f, 5.2f, 7f, 7f)
            p.line(17f, 17f, 18.8f, 18.8f)
            p.line(18.8f, 5.2f, 17f, 7f)
            p.line(7f, 17f, 5.2f, 18.8f)
        }
        AppIcon.REFRESH -> {
            p.arc(12f, 12f, 7.5f, -40f, 290f)
            p.poly(18f, 3.6f, 17.8f, 7.6f, 14.2f, 6.4f)
        }
        AppIcon.CLEAN -> {
            p.line(5f, 6.5f, 19f, 6.5f)
            p.poly(8.5f, 6.5f, 8.5f, 4f, 15.5f, 4f, 15.5f, 6.5f)
            p.poly(6.5f, 6.5f, 7.5f, 20f, 16.5f, 20f, 17.5f, 6.5f)
            p.line(10f, 10f, 10f, 16.5f)
            p.line(14f, 10f, 14f, 16.5f)
        }
        AppIcon.LOG -> {
            p.rect(6f, 3.5f, 12f, 17f, 2f)
            p.line(9f, 8.5f, 15f, 8.5f)
            p.line(9f, 12f, 15f, 12f)
            p.line(9f, 15.5f, 13f, 15.5f)
        }
        AppIcon.GRID -> {
            p.rect(4f, 4f, 7f, 7f, 1.8f)
            p.rect(13f, 4f, 7f, 7f, 1.8f)
            p.rect(4f, 13f, 7f, 7f, 1.8f)
            p.rect(13f, 13f, 7f, 7f, 1.8f)
        }
        AppIcon.LIST -> {
            p.circle(5.5f, 7f, 0.6f, filled = true)
            p.circle(5.5f, 12f, 0.6f, filled = true)
            p.circle(5.5f, 17f, 0.6f, filled = true)
            p.line(9.5f, 7f, 19f, 7f)
            p.line(9.5f, 12f, 19f, 12f)
            p.line(9.5f, 17f, 19f, 17f)
        }
        AppIcon.CHEVRON_DOWN ->
            p.poly(4f, 8f, 12f, 16f, 20f, 8f)
        AppIcon.DOTS -> {
            p.circle(12f, 5f, 1.7f, filled = true)
            p.circle(12f, 12f, 1.7f, filled = true)
            p.circle(12f, 19f, 1.7f, filled = true)
        }
        AppIcon.SHARE_OUT -> {
            p.poly(10f, 5f, 5f, 5f, 5f, 19f, 19f, 19f, 19f, 14f)
            p.line(13f, 11f, 20f, 4f)
            p.poly(14.5f, 4f, 20.5f, 4f, 20.5f, 10f)
        }
        AppIcon.SUBTITLE -> {
            p.rect(2.5f, 5.5f, 19f, 13f, 2.5f)
            p.line(5.5f, 10.5f, 11f, 10.5f)
            p.line(13f, 10.5f, 18.5f, 10.5f)
            p.line(5.5f, 14.5f, 15f, 14.5f)
        }
        AppIcon.EQUALIZER -> {
            p.line(6f, 4f, 6f, 20f)
            p.line(12f, 4f, 12f, 20f)
            p.line(18f, 4f, 18f, 20f)
            p.circle(6f, 9f, 2.3f, filled = true)
            p.circle(12f, 15f, 2.3f, filled = true)
            p.circle(18f, 7f, 2.3f, filled = true)
        }
        AppIcon.ROTATE_SCREEN -> {
            p.arc(12f, 12f, 8f, -60f, 290f)
            p.poly(17.5f, 2.8f, 20.2f, 6.8f, 15.8f, 7.4f)
        }
        AppIcon.PLAYLIST -> {
            p.line(3f, 6f, 15f, 6f)
            p.line(3f, 12f, 15f, 12f)
            p.line(3f, 18f, 10f, 18f)
            p.poly(15f, 13.5f, 21f, 17f, 15f, 20.5f,
                close = true, filled = true)
        }
    }
}
