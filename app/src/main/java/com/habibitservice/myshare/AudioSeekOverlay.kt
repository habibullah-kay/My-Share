package com.habibitservice.myshare

import android.content.Context
import android.graphics.Color
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

// ---------- Double-tap ±10s seek (audio + video) ----------
//
// Shared by the Now Playing disc and the video stage: a
// double-tap on the left half seeks back 10s, on the right
// half forward 10s, with a brief "-10s" / "+10s" pill fading
// out on the tapped side. Single taps are reported through
// onSingleTap (video uses it for play/pause + controls; the
// audio disc passes none).
//
// The overlay pill is added to `parent`, which must be the
// same size as the tap target and must not rotate (the audio
// disc spins, so the player wraps it in a still container).

internal class DoubleTapSeek(
    context: Context,
    private val parent: FrameLayout,
    private val onSeek: (deltaMs: Int) -> Unit,
    private val onSingleTap: (() -> Unit)? = null,
    // Vertical swipe (volume/brightness): start x, then
    // total dy as fraction of height (up = positive).
    private val onSwipeStart: ((x: Float) -> Unit)? = null,
    private val onSwipeMove: ((dyFraction: Float) -> Unit)? = null,
    private val onSwipeEnd: (() -> Unit)? = null,
    // Video pinch zoom + pan while zoomed; double-tap
    // resets zoom instead of seeking when zoomed.
    private val onPinch: ((scaleFactor: Float) -> Unit)? = null,
    private val onPan: ((dx: Float, dy: Float) -> Unit)? = null,
    private val isZoomed: (() -> Boolean)? = null,
    private val onZoomReset: (() -> Unit)? = null,
    // Long-press hold = 2x speed until released.
    private val onLongPressStart: (() -> Unit)? = null,
    private val onLongPressEnd: (() -> Unit)? = null
) {
    private val density = context.resources.displayMetrics.density
    private var gestureMoved = false
    private var longPressing = false
    private var swiping = false
    // Two-finger pan while zoomed (preview29): moving the
    // zoomed video takes two fingers, never one. The centroid
    // of the two pointers is tracked so pinch zoom and pan
    // work in the same gesture.
    private var twoFingerPanning = false
    private var centroidX = 0f
    private var centroidY = 0f
    // After one of two fingers lifts, the remaining finger
    // must not start a one-finger gesture mid-touch.
    private var singleSuppressed = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private val pill = TextView(context).apply {
        textSize = 17f
        setTextColor(Color.WHITE)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable()
            .apply {
                setColor(Color.parseColor("#99000000"))
                cornerRadius = 999f
            }
        val padH = (18 * density).toInt()
        val padV = (10 * density).toInt()
        setPadding(padH, padV, padH, padV)
        alpha = 0f
        visibility = View.INVISIBLE
        isClickable = false
        isFocusable = false
    }

    init {
        parent.addView(
            pill,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER
            }
        )
    }

    // Install on the tap target (the parent itself, or a view
    // filling it). Consumes touches on that view; children
    // with their own listeners (buttons, seek bar) still win.
    fun installOn(target: View) {
        val detector = GestureDetector(
            target.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onLongPress(e: MotionEvent) {
                    if (!gestureMoved) {
                        longPressing = true
                        onLongPressStart?.invoke()
                    }
                }

                override fun onSingleTapConfirmed(
                    e: MotionEvent
                ): Boolean {
                    if (!gestureMoved) onSingleTap?.invoke()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isZoomed?.invoke() == true) {
                        onZoomReset?.invoke()
                        return true
                    }
                    val back = e.x < target.width / 2f
                    val delta = if (back) -10_000 else 10_000
                    onSeek(delta)
                    showPill(back)
                    return true
                }
            }
        )
        val scaleDetector = ScaleGestureDetector(
            target.context,
            object : ScaleGestureDetector
                .SimpleOnScaleGestureListener() {
                override fun onScale(
                    d: ScaleGestureDetector
                ): Boolean {
                    gestureMoved = true
                    onPinch?.invoke(d.scaleFactor)
                    return true
                }
            }
        )
        target.isClickable = true
        target.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureMoved = false
                    swiping = false
                    twoFingerPanning = false
                    singleSuppressed = false
                    downX = event.x
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    gestureMoved = true
                    if (swiping) {
                        swiping = false
                        onSwipeEnd?.invoke()
                    }
                    if (event.pointerCount >= 2 &&
                        isZoomed?.invoke() == true &&
                        onPan != null
                    ) {
                        twoFingerPanning = true
                        centroidX =
                            (event.getX(0) + event.getX(1)) / 2f
                        centroidY =
                            (event.getY(0) + event.getY(1)) / 2f
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // One finger of a two-finger gesture lifted:
                    // pan ends, and the finger still down does
                    // not take over as a one-finger pan/swipe.
                    if (twoFingerPanning ||
                        event.pointerCount >= 2
                    ) {
                        twoFingerPanning = false
                        singleSuppressed = true
                        gestureMoved = true
                        if (swiping) {
                            swiping = false
                            onSwipeEnd?.invoke()
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount >= 2 &&
                        onPan != null &&
                        isZoomed?.invoke() == true
                    ) {
                        // Two-finger pan, combined with the
                        // pinch zoom the scale detector is
                        // applying from the same events. Also
                        // starts mid-gesture when a pinch has
                        // just zoomed in past 1x.
                        val cx =
                            (event.getX(0) + event.getX(1)) / 2f
                        val cy =
                            (event.getY(0) + event.getY(1)) / 2f
                        if (!twoFingerPanning) {
                            twoFingerPanning = true
                            gestureMoved = true
                        } else {
                            onPan.invoke(
                                cx - centroidX, cy - centroidY
                            )
                        }
                        centroidX = cx
                        centroidY = cy
                    } else if (event.pointerCount >= 2) {
                        // Zoomed back out to 1x: pan stops.
                        twoFingerPanning = false
                    } else if (event.pointerCount == 1 &&
                        !scaleDetector.isInProgress &&
                        !singleSuppressed
                    ) {
                        // One finger never pans the zoomed
                        // video; it only does the vertical
                        // volume/brightness swipe (and taps).
                        val dx = event.x - downX
                        val dy = event.y - downY
                        val threshold = 24 * density
                        if (!swiping &&
                            (kotlin.math.abs(dx) > threshold ||
                                kotlin.math.abs(dy) > threshold)
                        ) {
                            gestureMoved = true
                            if (kotlin.math.abs(dy) >
                                kotlin.math.abs(dx) &&
                                onSwipeMove != null
                            ) {
                                swiping = true
                                onSwipeStart?.invoke(downX)
                            }
                        }
                        if (swiping && target.height > 0) {
                            onSwipeMove?.invoke(
                                -dy / target.height
                            )
                        }
                        lastX = event.x
                        lastY = event.y
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (longPressing) {
                        longPressing = false
                        onLongPressEnd?.invoke()
                    }
                    if (swiping) onSwipeEnd?.invoke()
                    swiping = false
                    twoFingerPanning = false
                    singleSuppressed = false
                }
            }
            detector.onTouchEvent(event)
            true
        }
    }

    private fun showPill(back: Boolean) {
        pill.text = if (back) "-10s" else "+10s"
        val params = pill.layoutParams as FrameLayout.LayoutParams
        params.gravity = Gravity.CENTER_VERTICAL or
            if (back) Gravity.START else Gravity.END
        params.leftMargin = if (back) (28 * density).toInt() else 0
        params.rightMargin = if (back) 0 else (28 * density).toInt()
        pill.layoutParams = params
        pill.animate().cancel()
        pill.visibility = View.VISIBLE
        pill.alpha = 1f
        pill.scaleX = 1f
        pill.scaleY = 1f
        pill.animate()
            .alpha(0f)
            .scaleX(1.25f)
            .scaleY(1.25f)
            .setStartDelay(450)
            .setDuration(450)
            .withEndAction { pill.visibility = View.INVISIBLE }
            .start()
    }
}
