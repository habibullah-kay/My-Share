package com.habibitservice.myshare

/**
 * Process-wide transfer state, deliberately kept OUT of MainActivity.
 *
 * The transfer threads, the foreground service and whichever activity
 * instance is currently alive all read/write this object, so minimising
 * the app, turning the screen off or the activity being destroyed and
 * recreated does not lose the transfer or its progress. The UI rebinds
 * to this state when it comes back.
 *
 * Progress is tracked at two levels:
 *  - the file currently running (its own bytes and percent), and
 *  - the whole queue (completed files/bytes plus the current file).
 *
 * Both levels use logical file bytes. In particular, a delta transfer
 * reports the matched bytes as already done and only the changed
 * blocks move over the wire, while a dedup-skipped file is marked
 * complete instantly. High-water marks keep the displayed percents
 * from jumping backwards when a connection drops and the current
 * file is resumed or (on Nearby) sent again from the start.
 */
internal object TransferSession {

    enum class State {
        IDLE, WAITING, TRANSFERRING, PAUSED, RECONNECTING, DONE, FAILED, CANCELLED
    }

    enum class QueueStatus {
        PENDING, RUNNING, DONE, SKIPPED, REMOVED
    }

    class QueueItem(
        val index: Int,
        val name: String,
        val size: Long,
        @Volatile var status: QueueStatus = QueueStatus.PENDING,
        @Volatile var doneBytes: Long = 0L
    )

    @Volatile var state: State = State.IDLE
    @Volatile var sending: Boolean = true
    @Volatile var message: String = ""

    // Current-file progress.
    @Volatile var fileName: String = ""
    @Volatile var currentBytesDone: Long = 0L
    @Volatile var currentBytesTotal: Long = 0L

    // Whole-queue progress. queueCompletedBytes counts only files
    // already finished/skipped; overallBytesDone adds the current
    // file's logical progress on top of it.
    @Volatile var completedFiles: Int = 0
    @Volatile var totalFiles: Int = 0
    @Volatile var queueCompletedBytes: Long = 0L
    @Volatile var overallBytesDone: Long = 0L
    @Volatile var overallBytesTotal: Long = 0L

    @Volatile var queueItems: List<QueueItem> = emptyList()
    @Volatile var queueVersion: Int = 0
    @Volatile var currentQueueIndex: Int = -1

    @Volatile var speedMbps: Double = 0.0
    @Volatile var averageSpeedMbps: Double = 0.0
    @Volatile var etaSeconds: Long = 0L

    // Legacy mirrors of the overall progress, kept in sync for any
    // reader that only needs one number (notification, rebind).
    @Volatile var filesLabel: String = ""
    @Volatile var totalBytes: Long = 0L
    @Volatile var doneBytes: Long = 0L

    val active: Boolean
        get() = state == State.WAITING || state == State.TRANSFERRING ||
            state == State.PAUSED || state == State.RECONNECTING

    val paused: Boolean
        get() = state == State.PAUSED

    @Volatile var cancelled: Boolean = false

    // Set when the running file alone is removed with the row cross.
    // Transfer threads abort that file; the engine clears this before
    // moving to the next file. The whole transfer is not cancelled.
    @Volatile var currentCancelRequested: Boolean = false

    // Transport-specific controls, registered by MainActivity.
    @Volatile var onPause: (() -> Unit)? = null
    @Volatile var onResume: (() -> Unit)? = null
    @Volatile var onCancel: (() -> Unit)? = null

    // Closes the current Direct socket/channels to unblock I/O on cancel.
    @Volatile var socketCloser: (() -> Unit)? = null

    private val gate = Object()
    private val lock = Any()

    // Monotonic-display and average-speed bookkeeping. Guarded by lock.
    private var currentKey: String = ""
    private var completedKey: String = ""
    private var currentHighWater: Long = 0L
    private var overallHighWater: Long = 0L
    private var lastRawOverall: Long = 0L
    private var lastUpdateMs: Long = 0L
    private var activeMs: Long = 0L
    private var countedBytes: Long = 0L
    private val removedIndices = mutableSetOf<Int>()

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    fun start(sending: Boolean) {
        synchronized(lock) {
            if (active && this.sending == sending) return
            this.sending = sending
            cancelled = false
            state = State.WAITING
            clearProgressLocked()
        }
    }

    /**
     * Declares the queue being transferred. Called by the sender with
     * its full queue and by the receiver when the queue manifest
     * arrives. Re-declaring the same queue after a reconnect (same
     * totals, completed count not going backwards) preserves the
     * high-water marks and average-speed history; anything else is
     * treated as a new queue.
     */
    fun beginQueue(
        totalFiles: Int,
        totalBytes: Long,
        completedFiles: Int = 0,
        completedBytes: Long = 0L
    ) {
        synchronized(lock) {
            val sameQueue = active &&
                totalFiles > 0 &&
                completedFiles >= this.completedFiles &&
                (queueItems.isNotEmpty() ||
                    (this.totalFiles == totalFiles &&
                        overallBytesTotal == totalBytes)) &&
                !(completedFiles == 0 && queueComplete &&
                    (this.totalFiles != totalFiles ||
                        overallBytesTotal != totalBytes))
            if (!sameQueue) {
                clearProgressLocked()
            }
            this.totalFiles = maxOf(totalFiles, 0)
            overallBytesTotal = maxOf(totalBytes, 0L)
            this.completedFiles = maxOf(this.completedFiles, completedFiles)
                .coerceAtMost(maxOf(this.totalFiles, 0))
            queueCompletedBytes = maxOf(queueCompletedBytes, completedBytes)
            if (overallBytesTotal > 0) {
                queueCompletedBytes =
                    queueCompletedBytes.coerceAtMost(overallBytesTotal)
            }
            overallHighWater = maxOf(overallHighWater, queueCompletedBytes)
            lastRawOverall = maxOf(lastRawOverall, queueCompletedBytes)
            publishLocked()
        }
    }

    /**
     * Receiver fallback when the sender did not declare a queue
     * (old peer): the current file is the whole queue. Also starts a
     * fresh one-file queue when a new file arrives after the previous
     * queue already completed.
     */
    fun ensureFileQueue(fileSize: Long, name: String = "") {
        synchronized(lock) {
            if (totalFiles == 0 || completedFiles >= totalFiles) {
                clearProgressLocked()
                totalFiles = 1
                overallBytesTotal = maxOf(fileSize, 0L)
                queueItems = listOf(
                    QueueItem(0, name, maxOf(fileSize, 0L))
                )
                queueVersion++
                publishLocked()
            }
        }
    }

    /**
     * Declares the full queue list. Re-declaring after a reconnect
     * preserves local statuses (especially REMOVED) by queue index,
     * so a file removed on either phone stays removed.
     */
    fun setQueueItems(
        items: List<QueueItem>,
        completedFiles: Int,
        completedBytes: Long,
        preserveStatuses: Boolean = true
    ) {
        synchronized(lock) {
            val preserve = preserveStatuses &&
                !(completedFiles == 0 && queueComplete)
            val oldByIndex = if (preserve) {
                queueItems.associateBy { it.index }
            } else {
                emptyMap()
            }
            val merged = items.sortedBy { it.index }.map { incoming ->
                val old = oldByIndex[incoming.index]
                val sameFile = old != null &&
                    old.name == incoming.name && old.size == incoming.size
                QueueItem(
                    incoming.index,
                    incoming.name,
                    incoming.size,
                    when {
                        incoming.index in removedIndices ->
                            QueueStatus.REMOVED
                        sameFile && old!!.status == QueueStatus.REMOVED ->
                            QueueStatus.REMOVED
                        sameFile && (old!!.status == QueueStatus.DONE ||
                            old.status == QueueStatus.SKIPPED) -> old.status
                        else -> incoming.status
                    },
                    when {
                        incoming.status == QueueStatus.DONE ||
                            incoming.status == QueueStatus.SKIPPED ->
                            incoming.size
                        sameFile -> old!!.doneBytes
                        else -> incoming.doneBytes
                    }
                )
            }
            queueItems = merged
            val activeItems = merged.filter {
                it.status != QueueStatus.REMOVED
            }
            totalFiles = activeItems.size
            overallBytesTotal = activeItems.sumOf { maxOf(it.size, 0L) }
            val finished = merged.filter {
                it.status == QueueStatus.DONE ||
                    it.status == QueueStatus.SKIPPED
            }
            this.completedFiles = maxOf(completedFiles, finished.size)
                .coerceAtMost(totalFiles)
            queueCompletedBytes = maxOf(
                completedBytes,
                finished.sumOf { maxOf(it.size, 0L) }
            ).coerceAtMost(overallBytesTotal)
            val current = merged.firstOrNull {
                it.index == currentQueueIndex &&
                    it.status != QueueStatus.REMOVED
            }
            overallBytesDone = queueCompletedBytes +
                (current?.doneBytes ?: 0L)
            overallHighWater = maxOf(
                queueCompletedBytes,
                minOf(overallHighWater, overallBytesTotal)
            )
            overallBytesDone = maxOf(overallBytesDone, overallHighWater)
                .coerceAtMost(maxOf(overallBytesTotal, overallBytesDone))
            lastRawOverall = maxOf(lastRawOverall, queueCompletedBytes)
            queueVersion++
            recalcEtaLocked()
            publishLocked()
        }
    }

    /** Adds/updates one queue row (Nearby manifest arrives per file). */
    fun upsertQueueItem(item: QueueItem) {
        synchronized(lock) {
            if (item.index in removedIndices) {
                item.status = QueueStatus.REMOVED
            }
            val old = queueItems.firstOrNull { it.index == item.index }
            if (old != null && old.name == item.name &&
                old.size == item.size
            ) {
                if (item.index in removedIndices) {
                    old.status = QueueStatus.REMOVED
                } else if (old.status != QueueStatus.REMOVED &&
                    item.status != QueueStatus.PENDING
                ) {
                    old.status = item.status
                }
                if (item.doneBytes > old.doneBytes) {
                    old.doneBytes = item.doneBytes
                }
            } else {
                queueItems = (queueItems + item).sortedBy { it.index }
            }
            // Declared totals (from the QUEUE manifest) stay until
            // every row is known; never shrink them from a partial
            // list. Removal shrinks them explicitly.
            val activeItems = queueItems.filter {
                it.status != QueueStatus.REMOVED
            }
            totalFiles = maxOf(totalFiles, activeItems.size)
            overallBytesTotal = maxOf(
                overallBytesTotal,
                activeItems.sumOf { maxOf(it.size, 0L) }
            )
            queueVersion++
            publishLocked()
        }
    }

    fun queueItem(index: Int): QueueItem? =
        queueItems.firstOrNull { it.index == index }

    fun isRemoved(index: Int): Boolean =
        index in removedIndices ||
            queueItem(index)?.status == QueueStatus.REMOVED

    /** First file still expected to run, for receiver-side mapping. */
    fun nextPendingIndex(): Int? = queueItems.firstOrNull {
        it.status == QueueStatus.RUNNING ||
            it.status == QueueStatus.PENDING
    }?.index

    /**
     * Removes a pending or running file from the queue and
     * immediately recalculates the overall totals/percent/ETA.
     * Returns the removed item, or null if it cannot be removed
     * (already done, skipped or removed).
     */
    fun removeQueueItem(index: Int): QueueItem? {
        synchronized(lock) {
            val item = queueItems.firstOrNull { it.index == index }
                ?: run {
                    // Removal arrived before the manifest row (Nearby
                    // payloads can race): remember it so the row is
                    // born removed when the manifest lands.
                    removedIndices += index
                    queueVersion++
                    return QueueItem(
                        index, "", 0L, QueueStatus.REMOVED
                    )
                }
            if (item.status == QueueStatus.DONE ||
                item.status == QueueStatus.SKIPPED ||
                item.status == QueueStatus.REMOVED
            ) {
                return null
            }
            removedIndices += index
            val wasRunning = item.status == QueueStatus.RUNNING ||
                index == currentQueueIndex
            item.status = QueueStatus.REMOVED
            totalFiles = maxOf(completedFiles, totalFiles - 1)
            overallBytesTotal = maxOf(
                queueCompletedBytes,
                overallBytesTotal - maxOf(item.size, 0L)
            )
            if (wasRunning) {
                currentCancelRequested = true
                currentQueueIndex = -1
                currentKey = ""
                completedKey = ""
                currentHighWater = 0L
                fileName = ""
                currentBytesDone = 0L
                currentBytesTotal = 0L
                speedMbps = 0.0
                overallBytesDone = queueCompletedBytes
                overallHighWater = queueCompletedBytes
                lastRawOverall = queueCompletedBytes
                lastUpdateMs = nowMs()
            } else {
                overallBytesDone = queueCompletedBytes + currentBytesDone
                overallHighWater = minOf(
                    overallHighWater,
                    maxOf(overallBytesDone, queueCompletedBytes)
                )
                overallBytesDone = maxOf(
                    overallBytesDone, overallHighWater
                )
            }
            queueVersion++
            recalcEtaLocked()
            publishLocked()
            synchronized(gate) { gate.notifyAll() }
            return item
        }
    }

    fun clearCurrentCancel() {
        currentCancelRequested = false
    }

    /**
     * Reports logical progress of the running file. [key] identifies
     * the file within the queue so a retry/resume of the same file
     * keeps its high-water mark while the next file starts fresh.
     */
    fun updateCurrent(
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
    fun markCurrentComplete(skipped: Boolean = false) {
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
            publishLocked()
        }
    }

    private fun updateAverageLocked(rawOverall: Long, now: Long) {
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

    private fun recalcEtaLocked() {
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

    private fun publishLocked() {
        totalBytes = overallBytesTotal
        doneBytes = overallBytesDone
        filesLabel = if (totalFiles > 0) {
            "$completedFiles of $totalFiles files"
        } else {
            ""
        }
    }

    private fun clearProgressLocked() {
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
        activeMs = 0L
        countedBytes = 0L
        removedIndices.clear()
        publishLocked()
    }

    fun transferring() {
        if (active && state != State.PAUSED) state = State.TRANSFERRING
    }

    fun waiting(message: String = "") {
        if (active && state != State.PAUSED) {
            state = State.WAITING
            speedMbps = 0.0
            etaSeconds = 0L
        }
        if (message.isNotEmpty()) this.message = message
    }

    fun reconnecting(message: String) {
        if (active && state != State.PAUSED) state = State.RECONNECTING
        this.message = message
        speedMbps = 0.0
        etaSeconds = 0L
    }

    /** Overall queue percent. */
    fun percent(): Int =
        if (overallBytesTotal > 0) {
            (overallBytesDone * 100 / overallBytesTotal).toInt()
                .coerceIn(0, 100)
        } else {
            0
        }

    /** Running file percent. */
    fun currentPercent(): Int =
        if (currentBytesTotal > 0) {
            (currentBytesDone * 100 / currentBytesTotal).toInt()
                .coerceIn(0, 100)
        } else {
            0
        }

    val queueComplete: Boolean
        get() = (totalFiles > 0 && completedFiles >= totalFiles) ||
            (queueItems.isNotEmpty() && queueItems.all {
                it.status == QueueStatus.DONE ||
                    it.status == QueueStatus.SKIPPED ||
                    it.status == QueueStatus.REMOVED
            })

    fun requestPause() {
        if (!active || paused) return
        state = State.PAUSED
        speedMbps = 0.0
        etaSeconds = 0L
        try { onPause?.invoke() } catch (_: Exception) {}
    }

    fun requestResume() {
        if (!paused) return
        state = State.TRANSFERRING
        synchronized(gate) { gate.notifyAll() }
        try { onResume?.invoke() } catch (_: Exception) {}
    }

    fun requestCancel() {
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
    fun awaitIfPaused(): Boolean {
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

    fun finish(success: Boolean, message: String = "") {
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

    fun reset() {
        synchronized(lock) {
            state = State.IDLE
            cancelled = false
            message = ""
            clearProgressLocked()
        }
        synchronized(gate) { gate.notifyAll() }
    }
}
