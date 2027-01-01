package com.habibitservice.myshare

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.TimeUnit

// ---------- Sending ----------

internal fun MainActivity.sendFile() {
    val list = items

    if (list.isEmpty()) {
        CrashLog.note(this, "sendFile: no items staged")
        show("Select files first")
        return
    }

    // Same self-heal as startSending: a send thread that
    // died (crash/Error) left sendingNow=true and every
    // later auto-send returned silently, receiver waiting
    // at 0% until EOF.
    if (sendingNow && !TransferSession.active) {
        CrashLog.note(this, "sendFile: stale sendingNow cleared")
        sendingNow = false
    }
    if (sendingNow) {
        CrashLog.note(this, "sendFile: already sending, skipped")
        return
    }
    intentionalStop = false
    lastMessage = ""

    if (useDirect) {
        sendDirect(list)
        return
    }

    if (endpoint == null) {
        show("Connect first")
        return
    }

    // On reconnect the remaining queue and its original totals are
    // still here; keep them so overall progress continues instead
    // of restarting from the remainder.
    val continuingNearby = nearbyQueue.isNotEmpty() &&
        nearbyTotal > 0 && TransferSession.active

    beginTransfer(true)

    if (!continuingNearby) {
        nearbyQueue = list.toMutableList()
        nearbyQueueIndices = list.indices.toMutableList()
        nearbyTotal = list.size
        nearbyTotalBytes = list.sumOf { maxOf(it.size, 0L) }
        nearbyDoneBytes = 0L
        nearbyDone = 0
        nearbyManifestSent = false
        TransferSession.setQueueItems(
            list.mapIndexed { index, item ->
                TransferSession.QueueItem(index, item.name, item.size)
            },
            0, 0L,
            preserveStatuses = false
        )
    } else {
        TransferSession.beginQueue(
            nearbyTotal, nearbyTotalBytes, nearbyDone, nearbyDoneBytes
        )
    }
    nearbyPaused = false
    sendingNow = true
    // The queue was declared after beginTransfer rendered an
    // empty list; repaint now so the files show immediately.
    refreshTransferUi(true, force = true)

    sendNextNearby()
}

internal fun MainActivity.sendDirect(
    list: List<Item>,
    continuing: Boolean = false
) {
    val out = dataOut

    if (out == null) {
        show("Connect first")
        return
    }

    if (!continuing || directQueueTotalFiles == 0) {
        directQueueTotalFiles = list.size
        directQueueTotalBytes = list.sumOf { maxOf(it.size, 0L) }
        directQueueCompletedFiles = 0
        directQueueCompletedBytes = 0L
        directQueueIndices = list.indices.toList()
    } else if (directQueueIndices.size != list.size) {
        directQueueIndices = if (directRetryIndices.size == list.size) {
            directRetryIndices
        } else {
            list.indices.map { directQueueCompletedFiles + it }
        }
    }
    directActiveList = list
    directActiveIndices = directQueueIndices

    sendingNow = true
    failNote = ""
    beginTransfer(true)
    if (continuing && TransferSession.queueItems.isNotEmpty()) {
        TransferSession.setQueueItems(
            TransferSession.queueItems,
            directQueueCompletedFiles,
            directQueueCompletedBytes
        )
    } else {
        TransferSession.setQueueItems(
            list.mapIndexed { position, item ->
                TransferSession.QueueItem(
                    directQueueIndices.getOrElse(position) { position },
                    item.name,
                    item.size
                )
            },
            directQueueCompletedFiles,
            directQueueCompletedBytes,
            preserveStatuses = continuing
        )
    }
    directQueueTotalFiles = TransferSession.totalFiles
    directQueueTotalBytes = TransferSession.overallBytesTotal
    TransferSession.transferring()
    // Queue declared after beginTransfer rendered an empty list:
    // repaint immediately, with a live status line, instead of
    // waiting for the first progress tick (which only comes
    // after the receiver replies to the first file header).
    show("Preparing ${list.size} file(s)…")
    refreshTransferUi(true, force = true)

    Thread {
        val total = directQueueTotalFiles
        val indices = directActiveIndices
        val begin = SystemClock.elapsedRealtime()
        var sessionBytes = 0L
        var currentIndex = 0
        var smoothed = 0.0
        var lastUi = 0L
        var lastSpeedMs = 0L
        var lastItemDone = -1L
        var lastSpeedIndex = -1
        val progressLock = Any()

        fun reportProgress(item: Item, itemDone: Long, itemSize: Long) {
            val now = SystemClock.elapsedRealtime()
            synchronized(progressLock) {
                if (now - lastUi <= 200) return
                lastUi = now
                // Current-file speed from logical progress deltas.
                // The first report of an attempt only sets the
                // baseline, so a resume offset or delta-matched
                // bytes do not appear as an instant speed spike.
                if (lastSpeedIndex != currentIndex ||
                    lastItemDone < 0 || itemDone < lastItemDone
                ) {
                    lastSpeedIndex = currentIndex
                    lastItemDone = itemDone
                    lastSpeedMs = now
                    smoothed = 0.0
                } else if (now > lastSpeedMs) {
                    val instant = (itemDone - lastItemDone) /
                        1048576.0 / ((now - lastSpeedMs) / 1000.0)
                    smoothed = if (smoothed == 0.0) instant
                    else smoothed * 0.7 + instant * 0.3
                    lastItemDone = itemDone
                    lastSpeedMs = now
                }
                updateTransfer(
                    true,
                    item.name,
                    itemDone,
                    itemSize,
                    smoothed,
                    "direct-send|${indices.getOrElse(currentIndex) { currentIndex }}|" +
                        "${item.uri}|${item.name}|${item.size}",
                    indices.getOrElse(currentIndex) { currentIndex }
                )
            }
        }

        try {
            // Give the hello handshake a brief chance; no hello means
            // an old peer and protocol v1.
            CrashLog.note(
                this,
                "send start files=${list.size} bytes=" +
                    "$directQueueTotalBytes peerVersion=$peerVersion"
            )
            show("Connecting to the other phone…")
            helloLatch?.await(2, TimeUnit.SECONDS)
            helloLatch = null
            CrashLog.note(
                this, "send hello done peerVersion=$peerVersion"
            )

            // Protocol v6: C++ engine when the peer announced it
            // and every file has a readable path; otherwise the
            // Kotlin protocol below runs unchanged.
            val sendGeneration = controlGeneration
            if (peerVersion >= 6 && sendDirectNative(list, indices)) {
                return@Thread
            }
            // Native refused before writing anything, so the
            // Kotlin protocol may take over — but only on
            // the same live link. Log 2026-12-25: fallback
            // ran after cancel closed the socket (gen 1->2,
            // peerVersion reset to 1) and wrote a manifest
            // into a dead channel.
            if (sendGeneration != controlGeneration ||
                dataOut !== out || intentionalStop ||
                TransferSession.cancelled
            ) {
                CrashLog.note(
                    this,
                    "send abort: link changed gen=$sendGeneration " +
                        "current=$controlGeneration " +
                        "intentional=$intentionalStop"
                )
                sendingNow = false
                return@Thread
            }
            CrashLog.note(
                this,
                "kotlin manifest writing peerVersion=$peerVersion " +
                    "gen=$controlGeneration"
            )

            // Queue manifest (protocol v4): the receiver shows the
            // same current-file and overall percents as the sender.
            // On reconnect this re-declares the original queue with
            // the already-completed baseline, so overall progress
            // continues instead of restarting from the remainder.
            if (peerVersion >= 5) {
                synchronized(sendLock) {
                    out.writeByte(16)
                    out.writeInt(directQueueTotalFiles)
                    out.writeLong(directQueueTotalBytes)
                    out.writeInt(directQueueCompletedFiles)
                    out.writeLong(directQueueCompletedBytes)
                    val entries = TransferSession.queueItems
                    out.writeInt(entries.size)
                    for (entry in entries) {
                        out.writeInt(entry.index)
                        out.writeUTF(entry.name)
                        out.writeLong(entry.size)
                        out.writeByte(
                            when (entry.status) {
                                TransferSession.QueueStatus.DONE -> 1
                                TransferSession.QueueStatus.SKIPPED -> 2
                                TransferSession.QueueStatus.REMOVED -> 3
                                else -> 0
                            }
                        )
                    }
                    out.flush()
                }
            } else if (peerVersion >= 4) {
                synchronized(sendLock) {
                    out.writeByte(15)
                    out.writeInt(directQueueTotalFiles)
                    out.writeLong(directQueueTotalBytes)
                    out.writeInt(directQueueCompletedFiles)
                    out.writeLong(directQueueCompletedBytes)
                    out.flush()
                }
            }

            CrashLog.note(
                this,
                "send manifest done peerVersion=$peerVersion " +
                    "gen=$controlGeneration viaP2p=$controlViaP2pGroup"
            )
            for ((index, item) in list.withIndex()) {
                currentIndex = index
                val queueIndex = indices.getOrElse(index) { index }
                if (TransferSession.isRemoved(queueIndex)) continue
                directCurrentQueueIndex = queueIndex
                var ack = 2
                var hashRetries = 0
                var noDelta = true

                while (ack == 2 || ack == 3) {
                    if (TransferSession.cancelled) {
                        throw IOException("Cancelled")
                    }
                    val sentSession = sendDirectOne(
                        item, out, noDelta,
                        onProgress = { itemDone, itemSize ->
                            reportProgress(item, itemDone, itemSize)
                        }
                    )
                    sessionBytes += sentSession.first
                    ack = sentSession.second

                    if (ack == 2 || ack == 3) {
                        // 2 = damaged in transfer, 3 = delta copy did
                        // not verify. Either way: full transfer, no delta.
                        noDelta = true
                        hashRetries++
                        if (hashRetries > 2) {
                            throw IOException(
                                "File kept arriving damaged: ${item.name}"
                            )
                        }
                        show("Sending the full file again…")
                    }
                }

                if (ack == 4) {
                    // Dedup: identical file already on the receiver.
                    reportProgress(item, maxOf(item.size, 0L), maxOf(item.size, 0L))
                    completeTransferFile(true, skipped = true)
                    directQueueCompletedFiles++
                    directQueueCompletedBytes += maxOf(item.size, 0L)
                    directCurrentQueueIndex = -1
                    directRetryAttempts = 0
                    show("Already on device — skipped: ${item.name}")
                    runOnUiThread { items = items - item }
                    continue
                }

                if (ack != 1) {
                    throw IOException(
                        "Not saved on the receiver's phone. " +
                            "Free up space and send again"
                    )
                }

                reportProgress(item, maxOf(item.size, 0L), maxOf(item.size, 0L))
                completeTransferFile(true)
                directQueueCompletedFiles++
                directQueueCompletedBytes += maxOf(item.size, 0L)
                directCurrentQueueIndex = -1
                directRetryAttempts = 0
                addHistory(item.name, item.size, true)
                runOnUiThread { items = items - item }
            }

            val seconds = maxOf(
                (SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001
            )
            val speed = sessionBytes / 1048576.0 / seconds
            refreshTransferUi(true, force = true)

            runOnUiThread {
                sendingNow = false
                show("All files sent ($total) • Average " +
                    "%.1f MB/s".format(speed))
            }
            endTransferSession(true, "All files sent")

        } catch (e: Throwable) {
            // Throwable, not Exception: an Error here killed
            // the thread with sendingNow stuck true and no
            // log line at all.
            CrashLog.note(
                this,
                "send failed: ${e.javaClass.simpleName}: ${e.message}"
            )
            sendingNow = false

            if (directCancelCurrentIndex >= 0 &&
                !TransferSession.cancelled && !intentionalStop
            ) {
                // The running file was removed with its row cross.
                // The link was closed to abort it cleanly; reconnect
                // and continue with the remaining queue. The partial
                // file stays on the receiver for a future resume.
                directCancelCurrentIndex = -1
                directCurrentQueueIndex = -1
                TransferSession.clearCurrentCancel()
                val remainingPairs = list.withIndex()
                    .filter { (position, _) ->
                        position > currentIndex &&
                            !TransferSession.isRemoved(
                                indices.getOrElse(position) { position }
                            )
                    }
                if (remainingPairs.isEmpty()) {
                    directRetryQueue = emptyList()
                    directRetryIndices = emptyList()
                    refreshTransferUi(true, force = true)
                    show("File removed. No files left in the queue.")
                    endTransferSession(true, "File removed")
                } else {
                    directRetryQueue = remainingPairs.map { it.value }
                    directRetryIndices = remainingPairs.map { pair ->
                        indices.getOrElse(pair.index) { pair.index }
                    }
                    val note = "File removed. Reconnecting to continue " +
                        "with the next file…"
                    TransferSession.reconnecting(note)
                    show(note)
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (directRetryQueue.isEmpty() || intentionalStop ||
                            TransferSession.cancelled
                        ) {
                            return@postDelayed
                        }
                        val device = lastDirectDevice ?: return@postDelayed
                        pairAddr = device.deviceAddress ?: ""
                        pairName = device.deviceName ?: ""
                        pairConnecting = false
                        searching = true
                        directSearch()
                    }, 1000)
                }
                return@Thread
            }

            if (TransferSession.cancelled || intentionalStop) {
                // cancelTransfer() already reported and ended the session.
                return@Thread
            }

            val remaining = list.subList(currentIndex, list.size)
            directRetryIndices = indices.subList(
                minOf(currentIndex, indices.size), indices.size
            )
            val canRetry = lastDirectDevice != null &&
                directRetryAttempts < TransferConfig.RECONNECT_ATTEMPTS

            if (canRetry) {
                directRetryAttempts++
                directRetryQueue = remaining
                val delaySec = when (directRetryAttempts) {
                    1 -> 5L
                    2 -> 10L
                    else -> 20L
                }
                val note = "Connection lost. Reconnecting in ${delaySec}s " +
                    "(attempt $directRetryAttempts/${TransferConfig.RECONNECT_ATTEMPTS})… " +
                    "the file will continue where it stopped."
                failNote = note
                TransferSession.reconnecting(note)
                show(note)

                Handler(Looper.getMainLooper()).postDelayed({
                    if (directRetryQueue.isEmpty() || intentionalStop ||
                        TransferSession.cancelled
                    ) {
                        return@postDelayed
                    }
                    val device = lastDirectDevice ?: return@postDelayed
                    pairAddr = device.deviceAddress ?: ""
                    pairName = device.deviceName ?: ""
                    pairConnecting = false
                    searching = true
                    directSearch()
                }, delaySec * 1000)
            } else {
                val note = "Send failed. Please try again."
                failNote = note
                show(note + "\n" + resumeHint)
                endTransferSession(false, note)
            }
        }
    }.start()
}
