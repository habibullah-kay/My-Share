package com.habibitservice.myshare

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView

// Smooth, short animations for the audio/video players
// (2026-12-20): every change moves — open/close, icon
// swaps, track change, seek, bars, sheet, menu, rotate.
// All durations ≤320ms and hardware-friendly properties
// only (alpha/translation/scale), so nothing lags.

private val easeOut = DecelerateInterpolator(1.6f)
private val pop = OvershootInterpolator(1.8f)

// Staggered fade + rise when a player opens.
internal fun animEnter(vararg views: View) {
    views.forEachIndexed { i, v ->
        v.animate().cancel()
        v.alpha = 0f
        v.translationY = 36f
        v.animate().alpha(1f).translationY(0f)
            .setStartDelay(i * 45L).setDuration(300)
            .setInterpolator(easeOut).start()
    }
}

// Player close: slide down + fade, then run the exit.
internal fun animExit(root: View, then: () -> Unit) {
    if (root.tag == "exiting") return
    root.tag = "exiting"
    root.animate().cancel()
    root.animate().alpha(0f).translationY(70f)
        .setDuration(220).setInterpolator(easeOut)
        .withEndAction { then() }.start()
}

// Button press feedback: quick squash, spring back.
internal fun animPress(v: View) {
    v.animate().cancel()
    v.scaleX = 0.92f
    v.scaleY = 0.92f
    v.animate().scaleX(1f).scaleY(1f)
        .setDuration(180).setInterpolator(easeOut).start()
}

// Play/pause (and repeat) icon swap: shrink out, swap,
// pop back in. No-op animation when the icon is unchanged.
internal fun animIconSwap(
    btn: AppIconView, icon: AppIcon, color: String? = null
) {
    // Latest request wins. The old code returned early when
    // the icon already matched, leaving a pending swap
    // animation alive: its end action then overwrote the
    // correct icon (autoplay running, button showing Play).
    btn.tag = icon
    btn.animate().cancel()
    if (btn.icon == icon) {
        btn.setIcon(icon, color)
        btn.scaleX = 1f
        btn.scaleY = 1f
        btn.alpha = 1f
        return
    }
    btn.animate().scaleX(0.8f).scaleY(0.8f).alpha(0.4f)
        .setDuration(90).setInterpolator(easeOut)
        .withEndAction {
            if (btn.tag != icon) return@withEndAction
            btn.setIcon(icon, color)
            btn.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(180).setInterpolator(easeOut).start()
        }.start()
}

// Force a play/pause button to match real playback now,
// cancelling any pending swap that would overwrite it.
internal fun syncPlayIcon(btn: AppIconView, playing: Boolean) {
    val want = if (playing) AppIcon.PAUSE else AppIcon.PLAY
    if (btn.icon == want) return
    btn.tag = want
    btn.animate().cancel()
    btn.setIcon(want)
    btn.scaleX = 1f; btn.scaleY = 1f; btn.alpha = 1f
}

// Track title/artist change: slide + fade to the new text.
internal fun animTextSwap(tv: TextView, newText: String) {
    if (tv.text.toString() == newText) return
    tv.animate().cancel()
    tv.animate().alpha(0f).translationX(-28f)
        .setDuration(130).setInterpolator(easeOut)
        .withEndAction {
            tv.text = newText
            tv.translationX = 28f
            tv.animate().alpha(1f).translationX(0f)
                .setDuration(220).setInterpolator(easeOut).start()
        }.start()
}

// Album art track change: slide/fade the frame, and
// crossfade the bitmap in when it finishes loading.
internal fun animArtChange(artWrap: View, direction: Int) {
    artWrap.animate().cancel()
    artWrap.animate().alpha(0.25f)
        .translationX(-46f * direction).scaleX(0.96f)
        .scaleY(0.96f).setDuration(150)
        .setInterpolator(easeOut)
        .withEndAction {
            artWrap.translationX = 46f * direction
            artWrap.animate().alpha(1f).translationX(0f)
                .scaleX(1f).scaleY(1f).setDuration(280)
                .setInterpolator(easeOut).start()
        }.start()
}

internal fun animArtLoaded(art: ImageView, bg: ImageView) {
    art.animate().cancel()
    art.alpha = 0f
    art.animate().alpha(1f).setDuration(320)
        .setInterpolator(easeOut).start()
    bg.animate().cancel()
    bg.alpha = 0f
    bg.animate().alpha(1f).setDuration(420)
        .setInterpolator(easeOut).start()
}

// Seek bar glide to a target (double-tap ±10s, reset).
internal fun animSeekTo(seek: SeekBar, target: Int) {
    val from = seek.progress
    if (from == target) return
    ValueAnimator.ofInt(from, target).apply {
        duration = 260
        interpolator = easeOut
        addUpdateListener {
            seek.progress = it.animatedValue as Int
        }
        start()
    }
}

// Top/bottom control bars slide in/out (video).
internal fun animBar(v: View, show: Boolean, fromTop: Boolean) {
    val off = if (fromTop) -90f else 90f
    v.animate().cancel()
    if (show) {
        if (v.visibility != View.VISIBLE) {
            v.visibility = View.VISIBLE
            v.alpha = 0f
            v.translationY = off
        }
        v.animate().alpha(1f).translationY(0f)
            .setDuration(260).setInterpolator(easeOut).start()
    } else {
        v.animate().alpha(0f).translationY(off)
            .setDuration(220).setInterpolator(easeOut)
            .withEndAction {
                if (v.alpha < 0.05f) v.visibility = View.GONE
            }.start()
    }
}

// Playlist sheet slides up/down from the bottom.
internal fun animSheet(sheet: View, show: Boolean) {
    sheet.animate().cancel()
    if (show) {
        sheet.visibility = View.VISIBLE
        sheet.post {
            sheet.translationY = sheet.height.toFloat()
            sheet.alpha = 0.6f
            sheet.animate().translationY(0f).alpha(1f)
                .setDuration(300).setInterpolator(easeOut)
                .start()
        }
    } else {
        sheet.animate()
            .translationY(sheet.height.toFloat()).alpha(0.6f)
            .setDuration(240).setInterpolator(easeOut)
            .withEndAction { sheet.visibility = View.GONE }
            .start()
    }
}

// Centre play/pause flash: pop in, settle, fade away.
internal fun animCentrePop(v: View, stay: Boolean) {
    v.animate().cancel()
    v.visibility = View.VISIBLE
    v.alpha = 0f
    v.scaleX = 0.9f
    v.scaleY = 0.9f
    v.animate().alpha(1f).scaleX(1f).scaleY(1f)
        .setDuration(180).setInterpolator(easeOut)
        .withEndAction {
            if (!stay) {
                v.animate().alpha(0f).scaleX(1.05f)
                    .scaleY(1.05f).setStartDelay(450)
                    .setDuration(280)
                    .setInterpolator(easeOut)
                    .withEndAction {
                        if (v.alpha < 0.05f) {
                            v.visibility = View.GONE
                        }
                    }.start()
            }
        }.start()
}

// ⋮ menu dialog: scale + fade in from the top-right.
internal fun animShowDialog(dialog: AlertDialog) {
    dialog.show()
    val decor = dialog.window?.decorView ?: return
    decor.post {
        decor.pivotX = decor.width.toFloat()
        decor.pivotY = 0f
        decor.alpha = 0f
        decor.scaleX = 0.92f
        decor.scaleY = 0.92f
        decor.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(220).setInterpolator(easeOut).start()
    }
}

// Rotate/fullscreen: brief scale settle on the stage so
// the orientation change does not feel like a hard cut.
internal fun animRotateSettle(stage: View) {
    stage.animate().cancel()
    stage.alpha = 0.3f
    stage.scaleX = 0.93f
    stage.scaleY = 0.93f
    stage.animate().alpha(1f).scaleX(1f).scaleY(1f)
        .setDuration(320).setInterpolator(easeOut).start()
}

// Next/prev press: slide toward the track direction,
// spring back with overshoot.
internal fun animSlidePress(v: View, direction: Int) {
    v.animate().cancel()
    v.animate().translationX(8f * direction)
        .scaleX(0.88f).scaleY(0.88f)
        .setDuration(110).setInterpolator(easeOut)
        .withEndAction {
            v.animate().translationX(0f)
                .scaleX(1f).scaleY(1f)
                .setDuration(200).setInterpolator(easeOut)
                .start()
        }.start()
}

// Toggle buttons (repeat, subtitle, equalizer,
// rotate, playlist): spin-pop so state change shows.
internal fun animTogglePop(v: View, spin: Boolean = false) {
    // Only this button moves, gently: no spin, no jump,
    // no overshoot — those read as the whole player shaking.
    v.animate().cancel()
    v.rotation = 0f
    v.translationY = 0f
    v.animate().scaleX(0.9f).scaleY(0.9f)
        .setDuration(100).setInterpolator(easeOut)
        .withEndAction {
            v.animate().scaleX(1f).scaleY(1f)
                .setDuration(180).setInterpolator(easeOut)
                .start()
        }.start()
}

// Fullscreen enter/exit: ONLY the video stage scales/
// fades; bars, title and buttons stay perfectly still.
internal fun animFullscreenChange(
    root: View?, entering: Boolean, then: () -> Unit
) {
    if (root == null) { then(); return }
    root.animate().cancel()
    root.animate().alpha(0.35f)
        .scaleX(0.94f).scaleY(0.94f)
        .setDuration(190).setInterpolator(easeOut)
        .withEndAction {
            then()
            root.scaleX = 0.96f
            root.scaleY = 0.96f
            root.animate().alpha(1f)
                .scaleX(1f).scaleY(1f)
                .setDuration(360).setInterpolator(pop)
                .start()
        }.start()
}
