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

    // Wall-clock queue timing for the transfer-done screen
    // (total time + average speed). The native engine reports
    // progress without updateAverageLocked, so activeMs /
    // averageSpeedMbps alone would read zero on that path.
    @Volatile var queueStartedMs: Long = 0L
    @Volatile var queueFinishedMs: Long = 0L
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

    internal val gate = Object()
    internal val lock = Any()

    // Monotonic-display and average-speed bookkeeping. Guarded by lock.
    internal var currentKey: String = ""
    internal var completedKey: String = ""
    internal var currentHighWater: Long = 0L
    internal var overallHighWater: Long = 0L
    internal var lastRawOverall: Long = 0L
    internal var lastUpdateMs: Long = 0L
    internal var activeMs: Long = 0L
    internal var countedBytes: Long = 0L
    internal val removedIndices = mutableSetOf<Int>()

    internal fun nowMs(): Long = System.nanoTime() / 1_000_000L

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
            if (queueStartedMs == 0L && totalFiles > 0) {
                queueStartedMs = nowMs()
            }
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
                queueStartedMs = nowMs()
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
            if (!preserve) {
                // A brand-new queue: restart the done-screen
                // clock instead of inheriting the last one.
                queueStartedMs = nowMs()
                queueFinishedMs = 0L
            } else if (queueStartedMs == 0L) {
                queueStartedMs = nowMs()
            }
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
            if (queueStartedMs == 0L) queueStartedMs = nowMs()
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
            if (queueComplete && queueFinishedMs == 0L) {
                queueFinishedMs = nowMs()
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
}
