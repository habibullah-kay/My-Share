package com.habibitservice.myshare

import android.app.AlertDialog
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- Transfer screen ----------

internal fun MainActivity.beginTransfer(sending: Boolean) {
    // A sending screen must never inherit the pre-send status
    // ("Connected. Now tap Send"): there is no Send button here.
    if (sending) lastMessage = ""
    clearRefs()

    val v = inflateScreen(R.layout.activity_transfer)

    tTitle = v.findViewById(R.id.txtTransferTitle)
    tNote = v.findViewById(R.id.txtTransferSubtitle)
    tStatus = v.findViewById(R.id.txtTransferStatus)
    tCurrentPercent = v.findViewById(R.id.txtCurrentFilePercent)
    tOverallPercent = v.findViewById(R.id.txtOverallPercent)
    tGaugeCurrent = v.findViewById(R.id.gaugeCurrentFile)
    tGaugeOverall = v.findViewById(R.id.gaugeAllFiles)
    tCurrentSpeed = v.findViewById(R.id.txtCurrentSpeed)
    tCurrentEta = v.findViewById(R.id.txtCurrentEta)
    tCurrentSize = v.findViewById(R.id.txtCurrentSize)
    tOverallSpeed = v.findViewById(R.id.txtOverallSpeed)
    tOverallEta = v.findViewById(R.id.txtOverallEta)
    tOverallSize = v.findViewById(R.id.txtOverallSize)
    tQueueList = v.findViewById(R.id.queueList)
    renderedQueueVersion = -1
    queueRowViews.clear()

    tTitle?.text = if (sending) "Sending files" else "Waiting for files"
    tStatus?.text = if (sending) "Sending" else "Waiting"

    // Responsive gauges: two fixed 164dp gauges plus 20dp screen
    // padding and 16dp of margins need 384dp of width, so on
    // narrower phones (360dp and below, or a large display-size
    // setting) they overflowed and looked oversized. Shrink both
    // gauges to the width actually available, keeping the
    // 164:140 ratio, and scale the percent text with them.
    val metrics = resources.displayMetrics
    val screenWidthDp = metrics.widthPixels / metrics.density
    val gaugeWidthDp = minOf(
        164f,
        ((screenWidthDp - 40f - 16f) / 2f).coerceAtLeast(110f)
    )
    val gaugeHeightDp = gaugeWidthDp * 140f / 164f
    for (frameId in intArrayOf(
        R.id.gaugeCurrentFrame, R.id.gaugeOverallFrame
    )) {
        v.findViewById<View>(frameId)?.layoutParams =
            LinearLayout.LayoutParams(
                dp(gaugeWidthDp.toInt()), dp(gaugeHeightDp.toInt())
            )
    }
    if (gaugeWidthDp < 164f) {
        val percentSp = (28f * gaugeWidthDp / 164f)
            .coerceAtLeast(19f)
        tCurrentPercent?.textSize = percentSp
        tOverallPercent?.textSize = percentSp
    }

    // Foreground service + session: transfer survives minimising,
    // screen off and activity recreation from here on.
    startTransferSession(sending)
    maybeBatteryWarning()

    tPause = v.findViewById(R.id.btnPauseTransfer)
    tPause?.setOnClickListener {
        if (TransferSession.paused) {
            TransferSession.requestResume()
        } else {
            TransferSession.requestPause()
        }
        refreshPauseButton()
        refreshTransferUi(sending, force = true)
    }
    refreshPauseButton()

    v.findViewById<View>(R.id.btnCancelTransfer).setOnClickListener {
        if (TransferSession.active) {
            AlertDialog.Builder(this)
                .setTitle("Cancel transfer?")
                .setMessage(
                    "The current transfer will stop. In Wi-Fi Direct mode " +
                        "the partial file is kept, so sending again continues " +
                        "where it stopped."
                )
                .setPositiveButton("Cancel transfer") { _, _ ->
                    TransferSession.requestCancel()
                }
                .setNegativeButton("Keep going", null)
                .show()
        } else {
            confirmCancel()
        }
    }

    setScreen("transfer", v)
    applyStatus()
    refreshTransferUi(sending, force = true)
}

/**
 * Reports logical progress of the running file. The queue totals were
 * declared separately (sender queue / receiver manifest), so this
 * only advances the current-file level; TransferSession derives the
 * overall level from completed files plus this file.
 */
internal fun MainActivity.updateTransfer(
    sending: Boolean,
    name: String,
    currentDone: Long,
    currentTotal: Long,
    speed: Double,
    currentKey: String,
    queueIndex: Int = -1
) {
    // Session first (notification + rebind read from here), then UI.
    TransferSession.updateCurrent(
        name, currentDone, currentTotal, speed, currentKey, queueIndex
    )
    refreshTransferUi(sending)
}

/** Marks the running file complete and renders immediately. */
internal fun MainActivity.completeTransferFile(
    sending: Boolean,
    skipped: Boolean = false
) {
    TransferSession.markCurrentComplete(skipped)
    refreshTransferUi(sending, force = true)
}

private fun gaugeEtaText(
    remainingBytes: Long,
    speedMbps: Double,
    finished: Boolean,
    held: Boolean
): String {
    if (finished || remainingBytes <= 0L) return "0s left"
    if (held || speedMbps <= 0.05) return "—"
    val seconds = kotlin.math.ceil(
        remainingBytes / 1048576.0 / speedMbps
    ).toLong().coerceAtLeast(1L)
    return when {
        seconds < 60L -> "${seconds}s left"
        seconds < 3600L ->
            "${seconds / 60L}m ${seconds % 60L}s left"
        else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m left"
    }
}

private fun gaugeSizeText(bytes: Long): String = when {
    bytes >= 1073741824L ->
        String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    bytes >= 104857600L ->
        String.format(Locale.US, "%.0f MB", bytes / 1048576.0)
    bytes >= 1048576L ->
        String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes > 0L -> "${bytes / 1024L} KB"
    else -> "0 MB"
}

private fun gaugeSizeLine(done: Long, total: Long): String {
    val safeDone = if (total > 0L) done.coerceIn(0L, total) else 0L
    val totalText = if (total > 0L) gaugeSizeText(total) else "—"
    return "${gaugeSizeText(safeDone)} / $totalText"
}

internal fun MainActivity.refreshTransferUi(
    sending: Boolean,
    force: Boolean = false
) {
    val nowMs = android.os.SystemClock.elapsedRealtime()
    val finishedNow = TransferSession.queueComplete ||
        TransferSession.state == TransferSession.State.DONE
    if (!force && !finishedNow && nowMs - lastUiRenderMs < 150) return
    lastUiRenderMs = nowMs

    runOnUiThread {
        val session = TransferSession
        val overallPercent = session.percent()
        val currentPercent = session.currentPercent()
        val finished = session.queueComplete ||
            session.state == TransferSession.State.DONE

        // Completed: hand over to the transfer-done screen
        // (preview29). It waits for the session to settle, so
        // the gauges still paint 100% here first.
        if (finished && screen == "transfer" &&
            session.state != TransferSession.State.FAILED &&
            session.state != TransferSession.State.CANCELLED
        ) {
            scheduleTransferDone(sending)
        }

        // Two half-circle gauges: current file (left) and
        // all files overall (right), per the confirmed mockup.
        tGaugeCurrent?.percent = currentPercent
        tCurrentPercent?.text = "$currentPercent%"
        tGaugeOverall?.percent = overallPercent
        tOverallPercent?.text = "$overallPercent%"

        // Speed, time remaining and sizes live in the gauge itself,
        // under the percent. Both cards use the same EMA-smoothed wire
        // speed; the remaining byte counts are the same logical
        // counts behind the percents, so delta-matched bytes and
        // dedup-skipped files stay consistent with the gauges.
        val stopped = session.state == TransferSession.State.FAILED ||
            session.state == TransferSession.State.CANCELLED
        val speedText = when {
            finished -> "Done"
            session.paused -> "Paused"
            stopped -> "Stopped"
            else -> String.format(
                Locale.US, "%.1f MB/s", session.speedMbps
            )
        }
        tCurrentSpeed?.text = speedText
        tOverallSpeed?.text = speedText
        tCurrentEta?.text = gaugeEtaText(
            session.currentBytesTotal - session.currentBytesDone,
            session.speedMbps,
            finished,
            session.paused || stopped
        )
        tOverallEta?.text = gaugeEtaText(
            session.overallBytesTotal - session.overallBytesDone,
            session.speedMbps,
            finished,
            session.paused || stopped
        )
        tCurrentSize?.text = gaugeSizeLine(
            session.currentBytesDone, session.currentBytesTotal
        )
        tOverallSize?.text = gaugeSizeLine(
            session.overallBytesDone, session.overallBytesTotal
        )

        // The subtitle now carries status messages only; speed and
        // ETA are in the gauges above, not duplicated here.
        if (lastMessage.isEmpty()) {
            tNote?.text = if (finished) {
                "All files are done"
            } else {
                "Keep the devices connected"
            }
        }

        tTitle?.text = when {
            finished -> "Completed"
            sending -> "Sending files"
            session.state == TransferSession.State.WAITING &&
                session.totalFiles == 0 -> "Waiting for files"
            else -> "Receiving files"
        }

        tStatus?.text = when {
            finished -> "Done"
            session.paused -> "Paused"
            session.state == TransferSession.State.RECONNECTING ->
                "Reconnecting"
            session.state == TransferSession.State.WAITING -> "Waiting"
            sending -> "Sending"
            else -> "Receiving"
        }

        renderQueueList()
        refreshPauseButton()
    }
}

// ---------- Queue list ----------
//
// The full queue under the progress readouts. Pending files are
// faded, the running file carries its own progress bar and percent
// on its row, completed files show a check, and pending/running
// rows have a cross to remove that one file. The list is rebuilt
// only when queue membership/status changes (queueVersion); each
// progress tick updates just the running row.

// 0 = image, 1 = video, -1 = anything else (type tile).
private fun queueMediaKind(name: String): Int =
    when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> 0
        "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v" -> 1
        else -> -1
    }

internal fun queueTypeLabel(name: String): String {
    val ext = name.substringAfterLast('.', "")
        .uppercase(Locale.US)
        .filter { it.isLetterOrDigit() }
    return if (ext.isEmpty()) "FILE" else ext.take(4)
}

private fun MainActivity.renderQueueList() {
    val container = tQueueList ?: return
    val session = TransferSession

    if (renderedQueueVersion == session.queueVersion) {
        updateRunningQueueRow()
        return
    }
    renderedQueueVersion = session.queueVersion
    container.removeAllViews()
    queueRowViews.clear()

    if (session.queueItems.isEmpty()) {
        container.addView(TextView(this).apply {
            text = "Files will appear here"
            textSize = 14f
            setTextColor(getColor(R.color.text_secondary))
            alpha = 0.6f
            setPadding(dp(4), dp(8), dp(4), dp(8))
        })
        return
    }

    for (item in session.queueItems) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(
                if (item.status == TransferSession.QueueStatus.RUNNING) {
                    R.drawable.bg_card_selected
                } else {
                    R.drawable.bg_card
                }
            )
            elevation = dp(1).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
            alpha = when (item.status) {
                TransferSession.QueueStatus.PENDING -> 0.45f
                TransferSession.QueueStatus.REMOVED -> 0.35f
                else -> 1f
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Row tile: real image/video thumbnail where available
        // (sender side, matched from the picked items), otherwise
        // the coral type tile. Loading reuses the existing
        // thumbnail cache/pool and never blocks the UI tick.
        val tile = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        }
        val tileLabel = TextView(this).apply {
            text = queueTypeLabel(item.name)
            textSize = 11f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.primary_dark))
            setBackgroundResource(R.drawable.bg_icon_container)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val tileImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "File preview"
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tile.addView(tileLabel)
        tile.addView(tileImage)
        roundClip(tileImage, 14)
        val mediaKind = queueMediaKind(item.name)
        if (session.sending && mediaKind >= 0) {
            val source = items.firstOrNull {
                it.name == item.name && it.size == item.size
            } ?: picked.values.firstOrNull {
                it.name == item.name && it.size == item.size
            }
            if (source != null) {
                bindThumb(
                    tileImage,
                    Entry(source, "", mediaKind),
                    tileLabel,
                    queueTypeLabel(item.name)
                )
            }
        }
        top.addView(tile)

        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        middle.addView(TextView(this).apply {
            text = item.name
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        })
        val statusText = when (item.status) {
            TransferSession.QueueStatus.PENDING -> "Pending"
            TransferSession.QueueStatus.RUNNING -> "Running"
            TransferSession.QueueStatus.DONE -> "Done"
            TransferSession.QueueStatus.SKIPPED -> "Skipped"
            TransferSession.QueueStatus.REMOVED -> "Removed"
        }
        middle.addView(TextView(this).apply {
            text = "${sizeText(item.size)} • $statusText"
            textSize = 13f
            setTextColor(getColor(R.color.text_secondary))
        })
        top.addView(middle)

        val percent = when {
            item.status == TransferSession.QueueStatus.DONE ||
                item.status == TransferSession.QueueStatus.SKIPPED -> 100
            item.size > 0 ->
                (item.doneBytes * 100 / item.size).toInt()
                    .coerceIn(0, 100)
            else -> 0
        }
        top.addView(TextView(this).apply {
            tag = "percent"
            text = when (item.status) {
                TransferSession.QueueStatus.DONE -> "100%"
                TransferSession.QueueStatus.SKIPPED -> "Skipped"
                TransferSession.QueueStatus.REMOVED -> "Removed"
                else -> "$percent%"
            }
            if (item.status == TransferSession.QueueStatus.DONE ||
                item.status == TransferSession.QueueStatus.SKIPPED
            ) {
                setAppIconStart(AppIcon.CHECK, 14, "#C85035")
            }
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.primary_dark))
        })

        if (item.status == TransferSession.QueueStatus.PENDING ||
            item.status == TransferSession.QueueStatus.RUNNING
        ) {
            val index = item.index
            top.addView(appIconView(
                this, AppIcon.CLOSE, 40, ICON_CORAL_DARK, insetDp = 6
            ).apply {
                contentDescription = "Remove file"
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                    .apply { marginStart = dp(10) }
                setOnClickListener { removeQueueItem(index) }
            })
        }

        row.addView(top)
        row.addView(ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            tag = "progress"
            max = 100
            progress = percent
            progressDrawable = getDrawable(R.drawable.progress_bar)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(7)
            ).apply { topMargin = dp(10) }
        })

        container.addView(row)
        queueRowViews[item.index] = row
    }
}

private fun MainActivity.updateRunningQueueRow() {
    val session = TransferSession
    val row = queueRowViews[session.currentQueueIndex] ?: return
    val percent = session.currentPercent()
    (row.findViewWithTag<View>("progress") as? ProgressBar)?.progress =
        percent
    (row.findViewWithTag<View>("percent") as? TextView)?.text =
        "$percent%"
}
