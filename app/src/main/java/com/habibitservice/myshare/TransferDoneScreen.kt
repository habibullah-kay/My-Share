package com.habibitservice.myshare

import android.content.Intent
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

// ---------- Transfer-done screen (preview29) ----------
//
// Shown instead of the gauge screen once a transfer completes
// (mockup-transfer-done-v1.png): big Glass Orb check, peer line,
// total size / time / average speed cards, the finished file
// list at 100%, Open folder / Send more, and a big Done button.
// No Pause/Cancel here. While files are still moving the gauge
// screen is unchanged; this screen only replaces it after the
// queue is complete and the session has settled (DONE, or the
// receiver back to WAITING after the last file is saved), so
// Open folder never opens ahead of the saved file.

private class DoneFile(
    val name: String,
    val size: Long,
    val skipped: Boolean
)

/**
 * Called from every transfer UI refresh. When the queue is
 * complete, schedules the switch to the done screen after a
 * short beat (the gauges show 100% first) and waits for the
 * session to settle before switching. A new queue, a cancel or
 * leaving the transfer screen abandons the switch.
 */
internal fun MainActivity.scheduleTransferDone(sending: Boolean) {
    if (transferDonePending || screen != "transfer") return
    val session = TransferSession
    val hasDone = session.queueItems.any {
        it.status == TransferSession.QueueStatus.DONE ||
            it.status == TransferSession.QueueStatus.SKIPPED
    } || (session.state == TransferSession.State.DONE &&
        session.completedFiles > 0)
    if (!hasDone) return
    transferDonePending = true
    Handler(Looper.getMainLooper()).postDelayed(
        { transferDoneCheck(sending, 0) }, 350L
    )
}

private fun MainActivity.transferDoneCheck(
    sending: Boolean,
    attempt: Int
) {
    val session = TransferSession
    val complete = session.queueComplete ||
        session.state == TransferSession.State.DONE
    val stopped = session.state == TransferSession.State.FAILED ||
        session.state == TransferSession.State.CANCELLED
    if (isFinishing || isDestroyed || screen != "transfer" ||
        !complete || stopped
    ) {
        transferDonePending = false
        return
    }
    val settled = session.state == TransferSession.State.DONE ||
        session.state == TransferSession.State.WAITING
    if (!settled && attempt < 40) {
        // Still saving/acking the last file: wait, do not show
        // Completed ahead of the file landing in the folder.
        Handler(Looper.getMainLooper()).postDelayed(
            { transferDoneCheck(sending, attempt + 1) }, 500L
        )
        return
    }
    transferDonePending = false
    if (!settled) {
        CrashLog.note(
            this,
            "transfer done screen shown while state=" +
                "${session.state} after wait"
        )
    }
    showTransferDone(sending)
}

/** Peer phone name from whichever transport named it, or "". */
private fun MainActivity.peerDisplayName(): String {
    val candidates = listOf(
        pairName,
        peerDeviceInfo.substringBefore(" ("),
        niceName(lastNearbyName),
        lastDirectDevice?.deviceName ?: ""
    )
    return candidates.firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.startsWith("MS|") }
        ?: ""
}

private fun doneSizeText(bytes: Long): String = when {
    bytes >= 1073741824L ->
        String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    bytes >= 104857600L ->
        String.format(Locale.US, "%.0f MB", bytes / 1048576.0)
    bytes >= 1048576L ->
        String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L ->
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    bytes > 0L -> "$bytes B"
    else -> "0 KB"
}

private fun doneTimeText(elapsedMs: Long): String {
    if (elapsedMs <= 0L) return "—"
    val seconds = (elapsedMs + 500L) / 1000L
    return if (seconds < 3600L) {
        String.format(
            Locale.US, "%d:%02d", seconds / 60L, seconds % 60L
        )
    } else {
        String.format(
            Locale.US, "%d:%02d:%02d",
            seconds / 3600L, (seconds % 3600L) / 60L, seconds % 60L
        )
    }
}

private fun MainActivity.statCard(
    value: String,
    label: String
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    setBackgroundResource(R.drawable.bg_card)
    elevation = dp(2).toFloat()
    setPadding(dp(6), dp(10), dp(6), dp(10))
    addView(tv(value, 20f, "#C85035", true).apply {
        gravity = Gravity.CENTER
        maxLines = 1
    })
    addView(tv(label, 11f, "#7A625B", true).apply {
        gravity = Gravity.CENTER
        letterSpacing = 0.08f
        setPadding(0, dp(3), 0, 0)
    })
}

private fun MainActivity.doneFileRow(file: DoneFile): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        elevation = dp(2).toFloat()
        setPadding(dp(14), dp(13), dp(14), dp(13))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }

        addView(TextView(this@doneFileRow).apply {
            text = queueTypeLabel(file.name)
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.primary_dark))
            setBackgroundResource(R.drawable.bg_icon_container)
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        })

        val middle = LinearLayout(this@doneFileRow).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(8)
            }
        }
        middle.addView(tv(file.name, 15f, "#2B211E", true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        middle.addView(tv(
            doneSizeText(file.size) + " • " +
                if (file.skipped) "Already there" else "Done",
            13f, "#7A625B"
        ).apply { setPadding(0, dp(2), 0, 0) })
        addView(middle)

        addView(appIconView(
            this@doneFileRow, AppIcon.CHECK, 24, "#FFFFFF"
        ))
        addView(tv("100%", 14f, "#C85035", true).apply {
            setPadding(dp(6), 0, 0, 0)
        })
    }

private fun MainActivity.doneButton(
    label: String,
    backgroundRes: Int,
    textColor: String,
    heightDp: Int,
    action: () -> Unit
): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 16f
    setTypeface(typeface, android.graphics.Typeface.BOLD)
    setTextColor(android.graphics.Color.parseColor(textColor))
    setBackgroundResource(backgroundRes)
    stateListAnimator = null
    elevation = dp(3).toFloat()
    setPadding(dp(8), 0, dp(8), 0)
    layoutParams = LinearLayout.LayoutParams(
        0, dp(heightDp), 1f
    )
    setOnClickListener { action() }
}

internal fun MainActivity.showTransferDone(sending: Boolean) {
    val session = TransferSession
    // Snapshot now: the session may reset for the next queue
    // while this screen is up, and it must keep showing the
    // transfer that just finished.
    val files = session.queueItems.filter {
        it.status == TransferSession.QueueStatus.DONE ||
            it.status == TransferSession.QueueStatus.SKIPPED
    }.map {
        DoneFile(
            it.name,
            maxOf(it.size, 0L),
            it.status == TransferSession.QueueStatus.SKIPPED
        )
    }.ifEmpty {
        if (session.fileName.isNotBlank()) {
            listOf(DoneFile(
                session.fileName,
                maxOf(session.currentBytesTotal, 0L),
                false
            ))
        } else {
            emptyList()
        }
    }
    val totalBytes = if (session.overallBytesTotal > 0L) {
        session.overallBytesTotal
    } else {
        files.sumOf { it.size }
    }
    val startedMs = session.queueStartedMs
    val finishedMs = if (session.queueFinishedMs > 0L) {
        session.queueFinishedMs
    } else {
        session.nowMs()
    }
    val elapsedMs = if (startedMs > 0L) {
        maxOf(finishedMs - startedMs, 0L)
    } else {
        0L
    }
    val avgText = if (totalBytes > 0L && elapsedMs > 0L) {
        String.format(
            Locale.US, "%.1f MB/s",
            totalBytes / 1048576.0 / (elapsedMs / 1000.0)
        )
    } else {
        "—"
    }
    val peer = peerDisplayName()
    val subtitle = when {
        sending && peer.isNotEmpty() -> "All files sent to $peer"
        sending -> "All files sent"
        peer.isNotEmpty() -> "All files received from $peer"
        else -> "All files received"
    }
    CrashLog.note(
        this,
        "transfer done screen sending=$sending files=${files.size} " +
            "bytes=$totalBytes elapsedMs=$elapsedMs peer=$peer"
    )

    clearRefs()

    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(24))
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    content.addView(tv("File Transfer", 24f, "#2B211E", true))

    val orb = appIconView(this, AppIcon.CHECK, 148, "#FFFFFF")
    orb.contentDescription = "Completed"
    orb.elevation = dp(14).toFloat()
    orb.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }
    orb.layoutParams = LinearLayout.LayoutParams(
        dp(148), dp(148)
    ).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = dp(28)
    }
    content.addView(orb)

    content.addView(tv("Completed", 34f, "#2B211E", true).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(20), 0, 0)
    })
    content.addView(tv(subtitle, 15f, "#7A625B").apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(7), dp(8), 0)
    })

    val stats = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) }
    }
    val statValues = listOf(
        doneSizeText(totalBytes) to "TOTAL SIZE",
        doneTimeText(elapsedMs) to "TIME",
        avgText to "AVG SPEED"
    )
    statValues.forEachIndexed { index, (value, label) ->
        stats.addView(statCard(value, label).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, dp(78), 1f
            ).apply {
                if (index > 0) marginStart = dp(6)
                if (index < statValues.lastIndex) marginEnd = dp(6)
            }
        })
    }
    content.addView(stats)

    content.addView(tv(
        "Files (${files.size})", 18f, "#2B211E", true
    ).apply { setPadding(0, dp(26), 0, dp(12)) })
    for (file in files) {
        content.addView(doneFileRow(file))
    }

    // Push the buttons to the bottom on tall phones, exactly
    // like the mockup; with many files they follow the list.
    content.addView(View(this).apply {
        minimumHeight = dp(14)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
    })

    val actions = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    actions.addView(doneButton(
        "Open folder",
        R.drawable.bg_secondary_button,
        "#C85035",
        58
    ) { openSaveFolder() }.apply {
        (layoutParams as LinearLayout.LayoutParams).marginEnd =
            dp(6)
    })
    actions.addView(doneButton(
        "Send more",
        R.drawable.bg_primary_button,
        "#FFFFFF",
        58
    ) { openSelect() }.apply {
        (layoutParams as LinearLayout.LayoutParams).marginStart =
            dp(6)
    })
    content.addView(actions)

    content.addView(Button(this).apply {
        text = "Done"
        isAllCaps = false
        textSize = 17f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(android.graphics.Color.WHITE)
        background = solid("#351A12", 20)
        stateListAnimator = null
        elevation = dp(4).toFloat()
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(64)
        ).apply { topMargin = dp(12) }
        setOnClickListener { showHome() }
    })

    val scroll = ScrollView(this).apply {
        setBackgroundColor(getColor(R.color.background))
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(content)
    }
    setScreen("transferDone", scroll)

    // Small pop on the check orb only, never the whole screen.
    orb.scaleX = 0.6f
    orb.scaleY = 0.6f
    orb.alpha = 0f
    orb.animate()
        .scaleX(1f)
        .scaleY(1f)
        .alpha(1f)
        .setDuration(420L)
        .setInterpolator(OvershootInterpolator(1.6f))
        .start()
}

/**
 * Opens the folder received files are saved to: the folder
 * chosen in Settings when one is set, otherwise
 * Download/My Share. If no app can open it, says so plainly
 * and logs the failure instead of doing nothing.
 */
internal fun MainActivity.openSaveFolder() {
    val custom = customSaveTreeUri()
    val folderLabel = if (custom != null) {
        saveLocationName()
    } else {
        "Download/$folderName"
    }
    try {
        val uri = if (custom != null) {
            DocumentsContract.buildDocumentUriUsingTree(
                custom,
                DocumentsContract.getTreeDocumentId(custom)
            )
        } else {
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:Download/$folderName"
            )
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(
                uri, DocumentsContract.Document.MIME_TYPE_DIR
            )
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        startActivity(intent)
        CrashLog.note(this, "open save folder: $folderLabel")
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "open save folder failed ($folderLabel): " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        Toast.makeText(
            this,
            "Could not open the folder. " +
                "Your files are in $folderLabel.",
            Toast.LENGTH_LONG
        ).show()
    }
}
