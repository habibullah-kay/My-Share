package com.habibitservice.myshare

private typealias State = TransferSession.State
private typealias QueueStatus = TransferSession.QueueStatus

/**
 * Reports logical progress of the running file. [key] identifies
 * the file within the queue so a retry/resume of the same file
 * keeps its high-water mark while the next file starts fresh.
 */
internal fun TransferSession.updateCurrent(
    name: String,
    done: Long,
    total: Long,
    speed: Double,
    key: String,
    queueIndex: Int = -1
) {
    synchronized(lock) {
        if (totalFiles == 0) {
            totalFiles = 1
            overallBytesTotal = maxOf(total, 0L)
        }
        val safeTotal = maxOf(total, 0L)
        val safeDone = done.coerceIn(0L, maxOf(safeTotal, done))
        val now = nowMs()

        if (key != currentKey) {
            currentKey = key
            completedKey = ""
            currentHighWater = safeDone
            // Bytes already present at the first report (resume
            // offset, delta-matched blocks) are not counted as
            // moved by this session for the average speed.
            lastRawOverall = queueCompletedBytes + safeDone
            lastUpdateMs = now
        } else {
            currentHighWater = maxOf(currentHighWater, safeDone)
        }

        if (queueStartedMs == 0L) queueStartedMs = now
        if (queueIndex >= 0) currentQueueIndex = queueIndex
        fileName = name
        currentBytesTotal = safeTotal
        currentBytesDone = currentHighWater.coerceAtMost(
            maxOf(safeTotal, currentHighWater)
        )
        // Declared totals come from sender-side sizes; if the
        // actual file is larger, grow the overall total instead
        // of letting the percent overflow.
        overallBytesTotal = maxOf(
            overallBytesTotal,
            queueCompletedBytes + safeTotal
        )

        val queueItem = queueItems.firstOrNull {
            it.index == currentQueueIndex
        }
        if (queueItem != null &&
            queueItem.status != QueueStatus.REMOVED &&
            queueItem.status != QueueStatus.DONE &&
            queueItem.status != QueueStatus.SKIPPED
        ) {
            if (queueItem.status != QueueStatus.RUNNING) {
                queueItem.status = QueueStatus.RUNNING
                queueVersion++
            }
            queueItem.doneBytes = currentBytesDone
        }

        val rawOverall = queueCompletedBytes + currentBytesDone
        overallHighWater = maxOf(overallHighWater, rawOverall)
        overallBytesDone = overallHighWater.coerceAtMost(
            maxOf(overallBytesTotal, overallHighWater)
        )
        speedMbps = if (paused) 0.0 else maxOf(speed, 0.0)

        updateAverageLocked(rawOverall, now)
        publishLocked()

        if (active && state != State.PAUSED) state = State.TRANSFERRING
    }
}

/**
 * Marks the current file finished (saved, sent or dedup-skipped)
 * exactly once per file key, advancing the queue counters.
 */
internal fun TransferSession.markCurrentComplete(skipped: Boolean = false) {
    synchronized(lock) {
        if (currentKey.isEmpty() || completedKey == currentKey) return
        completedKey = currentKey
        queueItems.firstOrNull { it.index == currentQueueIndex }
            ?.let { item ->
                item.status = if (skipped) {
                    QueueStatus.SKIPPED
                } else {
                    QueueStatus.DONE
                }
                item.doneBytes = item.size
                queueVersion++
            }
        currentHighWater = currentBytesTotal
        currentBytesDone = currentBytesTotal
        if (totalFiles > 0) {
            completedFiles = minOf(totalFiles, completedFiles + 1)
        }
        queueCompletedBytes += currentBytesTotal
        overallBytesTotal = maxOf(overallBytesTotal, queueCompletedBytes)
        overallHighWater = maxOf(overallHighWater, queueCompletedBytes)
        overallBytesDone = overallHighWater.coerceAtMost(
            maxOf(overallBytesTotal, overallHighWater)
        )
        lastRawOverall = queueCompletedBytes
        lastUpdateMs = nowMs()
        if (queueComplete && queueFinishedMs == 0L) {
            queueFinishedMs = nowMs()
        }
        publishLocked()
    }
}

internal fun TransferSession.updateAverageLocked(rawOverall: Long, now: Long) {
    val dt = now - lastUpdateMs
    val moved = rawOverall - lastRawOverall
    if (state == State.TRANSFERRING && dt in 1..2_000 && moved > 0) {
        // Cap counted bytes by what the reported speed could
        // plausibly have moved, so instant logical jumps
        // (dedup skip, delta-matched blocks) do not inflate
        // the average.
        val cap = if (speedMbps > 0.05) {
            (speedMbps * 1048576.0 * (dt / 1000.0) * 1.75 +
                1048576.0).toLong()
        } else {
            0L
        }
        val counted = minOf(moved, cap)
        if (counted > 0) {
            countedBytes += counted
            activeMs += dt
        }
    }
    lastRawOverall = maxOf(lastRawOverall, rawOverall)
    lastUpdateMs = now
    averageSpeedMbps = if (activeMs > 0) {
        countedBytes / 1048576.0 / (activeMs / 1000.0)
    } else {
        0.0
    }
    recalcEtaLocked()
}

internal fun TransferSession.recalcEtaLocked() {
    val remaining = overallBytesTotal - overallBytesDone
    val rate = when {
        averageSpeedMbps > 0.05 -> averageSpeedMbps
        speedMbps > 0.05 -> speedMbps
        else -> 0.0
    }
    etaSeconds = if (remaining > 0 && rate > 0.0 && !paused) {
        (remaining / 1048576.0 / rate).toLong()
    } else {
        0L
    }
}

internal fun TransferSession.publishLocked() {
    totalBytes = overallBytesTotal
    doneBytes = overallBytesDone
    filesLabel = if (totalFiles > 0) {
        "$completedFiles of $totalFiles files"
    } else {
        ""
    }
}

internal fun TransferSession.clearProgressLocked() {
    queueItems = emptyList()
    queueVersion++
    currentQueueIndex = -1
    currentCancelRequested = false
    fileName = ""
    currentBytesDone = 0L
    currentBytesTotal = 0L
    completedFiles = 0
    totalFiles = 0
    queueCompletedBytes = 0L
    overallBytesDone = 0L
    overallBytesTotal = 0L
    speedMbps = 0.0
    averageSpeedMbps = 0.0
    etaSeconds = 0L
    currentKey = ""
    completedKey = ""
    currentHighWater = 0L
    overallHighWater = 0L
    lastRawOverall = 0L
    lastUpdateMs = 0L
    queueStartedMs = 0L
    queueFinishedMs = 0L
    activeMs = 0L
    countedBytes = 0L
    removedIndices.clear()
    publishLocked()
}

internal fun TransferSession.transferring() {
    if (active && state != State.PAUSED) state = State.TRANSFERRING
}

internal fun TransferSession.waiting(message: String = "") {
    if (active && state != State.PAUSED) {
        state = State.WAITING
        speedMbps = 0.0
        etaSeconds = 0L
    }
    if (message.isNotEmpty()) this.message = message
}

internal fun TransferSession.reconnecting(message: String) {
    if (active && state != State.PAUSED) state = State.RECONNECTING
    this.message = message
    speedMbps = 0.0
    etaSeconds = 0L
}

/** Overall queue percent. */
internal fun TransferSession.percent(): Int =
    if (overallBytesTotal > 0) {
        (overallBytesDone * 100 / overallBytesTotal).toInt()
            .coerceIn(0, 100)
    } else {
        0
    }

/** Running file percent. */
internal fun TransferSession.currentPercent(): Int =
    if (currentBytesTotal > 0) {
        (currentBytesDone * 100 / currentBytesTotal).toInt()
            .coerceIn(0, 100)
    } else {
        0
    }

internal val TransferSession.queueComplete: Boolean
    get() = (totalFiles > 0 && completedFiles >= totalFiles) ||
        (queueItems.isNotEmpty() && queueItems.all {
            it.status == QueueStatus.DONE ||
                it.status == QueueStatus.SKIPPED ||
                it.status == QueueStatus.REMOVED
        })

internal fun TransferSession.requestPause() {
    if (!active || paused) return
    state = State.PAUSED
    speedMbps = 0.0
    etaSeconds = 0L
    try { onPause?.invoke() } catch (_: Exception) {}
}

internal fun TransferSession.requestResume() {
    if (!paused) return
    state = State.TRANSFERRING
    synchronized(gate) { gate.notifyAll() }
    try { onResume?.invoke() } catch (_: Exception) {}
}

internal fun TransferSession.requestCancel() {
    if (!active) return
    cancelled = true
    state = State.CANCELLED
    synchronized(gate) { gate.notifyAll() }
    try { onCancel?.invoke() } catch (_: Exception) {}
    try { socketCloser?.invoke() } catch (_: Exception) {}
}

/**
 * Blocks a transfer thread while paused. Returns false when the
 * transfer was cancelled and the thread should abort.
 */
internal fun TransferSession.awaitIfPaused(): Boolean {
    synchronized(gate) {
        while (paused && !cancelled && !currentCancelRequested) {
            try {
                gate.wait(500)
            } catch (_: InterruptedException) {
                return !cancelled && !currentCancelRequested
            }
        }
    }
    return !cancelled && !currentCancelRequested
}

internal fun TransferSession.finish(success: Boolean, message: String = "") {
    synchronized(lock) {
        if (success && totalFiles > 0) {
            completedFiles = totalFiles
            queueCompletedBytes = overallBytesTotal
            overallBytesDone = overallBytesTotal
            overallHighWater = overallBytesTotal
            currentBytesDone = currentBytesTotal
            queueItems.forEach { item ->
                if (item.status == QueueStatus.RUNNING) {
                    item.status = QueueStatus.DONE
                    item.doneBytes = item.size
                }
            }
            queueVersion++
        }
        if (success && queueFinishedMs == 0L) {
            queueFinishedMs = nowMs()
        }
        if (state != State.CANCELLED) {
            state = if (success) State.DONE else State.FAILED
        }
        speedMbps = 0.0
        etaSeconds = 0L
        publishLocked()
    }
    if (message.isNotEmpty()) this.message = message
    synchronized(gate) { gate.notifyAll() }
}

internal fun TransferSession.reset() {
    synchronized(lock) {
        state = State.IDLE
        cancelled = false
        message = ""
        clearProgressLocked()
    }
    synchronized(gate) { gate.notifyAll() }
}
