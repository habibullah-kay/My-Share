
package com.habibitservice.myshare

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.AttributeSet
import android.view.View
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
    val pkg: String? = null,
    val durationMs: Long = 0L,
    val folderKey: String = "",
    val folderName: String = "",
    val title: String = "",
    val albumId: Long = -1L
)

// One folder in the Folders view: its entries (newest first),
// a cover entry for the thumbnail, and the combined size.
internal class FolderInfo(
    val key: String,
    val name: String,
    val pathLabel: String,
    val entries: List<Entry>,
    val cover: Entry?,
    val totalSize: Long
)

// Inflated from item_file_grid.xml, so the (Context, AttributeSet)
// constructor must exist or LayoutInflater crashes on the first
// grid cell (this was the Send-tap crash).
internal class Square @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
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

/**
 * Half-circle (semicircle) progress gauge carrying the app-icon
 * motif, per the confirmed mockup: a light coral track, a dotted
 * orbit trail along the remaining arc, a coral gradient progress
 * arc, and a small coral badge with a white paper plane riding at
 * the tip of the arc, rotated along its direction.
 * Percent/status text is overlaid by the layout.
 */
class HalfCircleGauge @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var percent: Int = 0
        set(v) {
            val clamped = v.coerceIn(0, 100)
            if (field == clamped) return
            field = clamped
            animateTo(clamped.toFloat())
        }

    // Smoothly displayed value; the plane rides this, so motion
    // stays fluid between the throttled progress updates.
    private var shown = 0f
    private var animator: ValueAnimator? = null

    private fun animateTo(target: Float) {
        animator?.cancel()
        if (!isAttachedToWindow) {
            shown = target
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(shown, target).apply {
            duration = 280
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        shown = percent.toFloat()
        super.onDetachedFromWindow()
    }

    private val density = resources.displayMetrics.density

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#FFE7DE")
    }

    private val orbit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#F5A68D")
    }

    private val progress = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }

    private val planeWhite = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val planeShade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFD8CA")
    }

    private val planeFold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFC0AC")
    }

    private val arc = RectF()
    private val planePath = Path()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        progress.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f,
            intArrayOf(
                Color.parseColor("#FFB199"),
                Color.parseColor("#F98D73"),
                Color.parseColor("#E96F52")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        badge.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(
                Color.parseColor("#FFB199"),
                Color.parseColor("#F98D73"),
                Color.parseColor("#EE7757")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val stroke = 12f * density
        track.strokeWidth = stroke
        progress.strokeWidth = stroke
        orbit.strokeWidth = 5f * density
        orbit.pathEffect = DashPathEffect(
            floatArrayOf(0.1f, 11f * density), 0f
        )

        // Inset leaves room for the plane badge at the arc tip.
        val inset = 16f * density
        val diameter = minOf(
            width - inset * 2,
            (height - inset) * 2
        )
        if (diameter <= 0f) return

        val left = (width - diameter) / 2f
        val top = inset
        arc.set(left, top, left + diameter, top + diameter)

        // Semicircle: from 180 degrees sweeping 180 to the right.
        c.drawArc(arc, 180f, 180f, false, track)
        c.drawArc(arc, 180f, 180f, false, orbit)
        if (shown > 0f) {
            c.drawArc(arc, 180f, 180f * shown / 100f, false, progress)
        }

        // Paper-plane badge riding the tip of the progress arc.
        val angleDeg = 180.0 + 180.0 * shown / 100.0
        val angleRad = Math.toRadians(angleDeg)
        val radius = diameter / 2f
        val tipX = arc.centerX() + (radius * cos(angleRad)).toFloat()
        val tipY = arc.centerY() + (radius * sin(angleRad)).toFloat()
        val badgeR = 13f * density

        c.drawCircle(tipX, tipY, badgeR, badge)
        badgeRing.strokeWidth = 2f * density
        c.drawCircle(tipX, tipY, badgeR - density, badgeRing)

        // Plane points along the arc's tangent direction.
        c.save()
        c.translate(tipX, tipY)
        c.rotate((angleDeg + 90.0).toFloat())
        val u = badgeR / 20f
        drawPlane(c, u)
        c.restore()
    }

    // Paper plane from the app icon, nose pointing +x, in units
    // where the badge radius is 20.
    private fun drawPlane(c: Canvas, u: Float) {
        fun poly(paint: Paint, vararg pts: Float) {
            planePath.reset()
            planePath.moveTo(pts[0] * u, pts[1] * u)
            var i = 2
            while (i < pts.size) {
                planePath.lineTo(pts[i] * u, pts[i + 1] * u)
                i += 2
            }
            planePath.close()
            c.drawPath(planePath, paint)
        }

        poly(planeWhite, 13f, 0f, -11f, -9f, -3f, 0f)
        poly(planeShade, 13f, 0f, -3f, 0f, -7f, 10f)
        poly(planeFold, -3f, 0f, -7f, 10f, -1f, 3f)
    }
}

