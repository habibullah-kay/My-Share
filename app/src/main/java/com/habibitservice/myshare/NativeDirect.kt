package com.habibitservice.myshare

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// ---------- C++ native engine on the Direct transport ----------
//
// Protocol v6: after the usual hello, a sender that can hand the
// native engine real file paths sends message 19 + a fresh token;
// the receiver acks with 21 and both sides detach the control
// socket fd into libmyshare_engine.so (MSCPP1: manifest, chunk
// resume bitmap, 4 parallel data streams, SHA-256 verdicts).
// The ack round-trip matters: neither side's buffered Kotlin
// reader may read ahead into native bytes. Peers below v6, and
// queues whose files have no readable path (some SAF picks),
// keep the Kotlin protocol unchanged. Nearby is untouched.

internal const val MSG_NATIVE_START = 19
internal const val MSG_NATIVE_ACK = 21

@Volatile
private var nativeLibraryOk: Boolean? = null

/** Loads the .so once; false on ABIs we do not ship (then v5). */
internal fun MainActivity.nativeAvailable(): Boolean {
    nativeLibraryOk?.let { return it }
    val ok = try {
        NativeTransfer.nativeSetPaused(false)
        true
    } catch (e: Throwable) {
        CrashLog.note(
            this,
            "native engine unavailable: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        false
    }
    nativeLibraryOk = ok
    return ok
}

/** Real readable paths for the whole queue, or null to fall back. */
internal fun MainActivity.resolveNativeFiles(
    list: List<Item>
): List<File>? {
    val files = ArrayList<File>(list.size)
    for (item in list) {
        var path = if (item.uri.scheme == "file") item.uri.path else null
        if (path == null) {
            try {
                contentResolver.query(
                    item.uri,
                    arrayOf(MediaStore.MediaColumns.DATA),
                    null, null, null
                )?.use { cursor ->
                    val column =
                        cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (column >= 0 && cursor.moveToFirst()) {
                        path = cursor.getString(column)
                    }
                }
            } catch (e: Exception) {
                CrashLog.note(
                    this,
                    "native path query failed ${item.name}: ${e.message}"
                )
            }
        }
        val file = path?.let { File(it) }
        if (file == null || !file.isFile || !file.canRead()) {
            CrashLog.note(
                this,
                "native fallback: no readable path for ${item.name}"
            )
            return null
        }
        files += file
    }
    return files
}

/**
 * Dups the control socket fd for the native engine, then closes
 * the Kotlin side. The engine owns the dup and closes it; the
 * original close cannot touch it. Returns -1 on failure.
 */
internal fun MainActivity.detachControlFd(): Int {
    val sock = socket ?: return -1
    return try {
        val pfd = ParcelFileDescriptor.fromSocket(sock)
        val dupFd = pfd.dup().detachFd()
        try { sock.close() } catch (_: Exception) {}
        // Release the wrapper so its finalizer cannot close the
        // (already closed) original fd number a second time.
        try { pfd.detachFd() } catch (_: Exception) {}
        dupFd
    } catch (e: Throwable) {
        CrashLog.note(
            this,
            "native fd detach failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        -1
    }
}

internal fun MainActivity.closeKotlinDataChannels() {
    dataChannels.forEach { try { it.close() } catch (_: Exception) {} }
    dataChannelMap.clear()
    dataChannels = emptyList()
}

/** Link teardown after the native engine owned (and closed) it. */
internal fun MainActivity.cleanupNativeLink() {
    synchronized(this) { controlGeneration++ }
    closeKotlinDataChannels()
    try { serverSocket?.close() } catch (_: Exception) {}
    try { serverChannel?.close() } catch (_: Exception) {}
    serverSocket = null
    serverChannel = null
    dataOut = null
    socket = null
    linking = false
    controlViaP2pGroup = false
    peerVersion = 1
    nativeEngineActive = false
    // Keep our own QR group (stable SSID); leave a joined group.
    if (qrGroupSsid.isEmpty()) {
        val manager = p2p
        val currentChannel = channel
        if (manager != null && currentChannel != null) {
            try { manager.removeGroup(currentChannel, null) }
            catch (_: Exception) {}
        }
    }
}

/**
 * Progress/log/manifest callback shared by native send/receive.
 * [names]/[sizes] are preset on the sender and filled by
 * onManifest on the receiver. Overall progress includes the
 * already-completed baseline of a continuing queue.
 */
internal class NativeCallback(
    private val activity: MainActivity,
    private val sending: Boolean,
    names: Array<String>,
    sizes: LongArray,
    private val queueIndices: List<Int>,
    private val baseDoneFiles: Int,
    private val baseDoneBytes: Long,
    private val stagingDir: File?,
    private val onFileDone: (Int) -> Unit
) : NativeTransfer.Callback {

    @Volatile var names: Array<String> = names
    @Volatile var sizes: LongArray = sizes
    private val doneMarked = BooleanArray(maxOf(names.size, 10000))
    private var lastOverall = -1L
    private var lastMs = 0L
    private var smoothed = 0.0

    override fun onManifest(
        names: Array<String>,
        sizes: LongArray
    ): Boolean {
        this.names = names
        this.sizes = sizes
        val total = sizes.sum()
        val free = stagingDir?.usableSpace ?: Long.MAX_VALUE
        if (free < total + (32L shl 20)) {
            activity.runOnUiThread {
                activity.show(
                    "Not enough space: free at least " +
                        "${activity.sizeText(total)} and try again"
                )
            }
            return false
        }
        TransferSession.start(false)
        TransferSession.setQueueItems(
            names.mapIndexed { index, name ->
                TransferSession.QueueItem(index, name, sizes[index])
            },
            0, 0L,
            preserveStatuses = false
        )
        activity.runOnUiThread {
            if (activity.screen != "transfer") {
                activity.beginTransfer(false)
            }
            activity.show("Receiving ${names.size} file(s)…")
            activity.refreshTransferUi(false, force = true)
        }
        return true
    }

    override fun onProgress(
        fileIndex: Int, fileDone: Long, fileTotal: Long,
        overallDone: Long, overallTotal: Long, resumedBytes: Long
    ) {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (lastOverall < 0 || overallDone < lastOverall) {
                // First report (may include resumed bytes) only
                // sets the speed baseline.
                lastOverall = overallDone
                lastMs = now
            } else if (now > lastMs) {
                val instant = (overallDone - lastOverall) /
                    1048576.0 / ((now - lastMs) / 1000.0)
                smoothed = if (smoothed == 0.0) instant
                else smoothed * 0.7 + instant * 0.3
                lastOverall = overallDone
                lastMs = now
            }
        }
        val name = names.getOrElse(fileIndex) { "File ${fileIndex + 1}" }
        val queueIndex = queueIndices.getOrElse(fileIndex) { fileIndex }
        synchronized(TransferSession.lock) {
            val session = TransferSession
            if (session.totalFiles == 0) {
                session.totalFiles = names.size
                session.overallBytesTotal = baseDoneBytes + overallTotal
            }
            val item = session.queueItems.firstOrNull {
                it.index == queueIndex
            }
            if (item != null &&
                item.status != TransferSession.QueueStatus.REMOVED
            ) {
                item.doneBytes = fileDone
                val next = when {
                    fileDone >= fileTotal ->
                        TransferSession.QueueStatus.DONE
                    else -> TransferSession.QueueStatus.RUNNING
                }
                if (item.status != next) {
                    item.status = next
                    session.queueVersion++
                }
            }
            session.currentQueueIndex = queueIndex
            session.fileName = name
            session.currentBytesDone = fileDone
            session.currentBytesTotal = fileTotal
            session.completedFiles = baseDoneFiles +
                doneMarked.count { it }
            session.queueCompletedBytes = baseDoneBytes +
                sizes.indices
                    .filter { doneMarked[it] }
                    .sumOf { sizes[it] }
            session.overallBytesTotal = maxOf(
                session.overallBytesTotal,
                baseDoneBytes + overallTotal
            )
            session.overallBytesDone = baseDoneBytes + overallDone
            session.overallHighWater = maxOf(
                session.overallHighWater, session.overallBytesDone
            )
            session.speedMbps =
                if (session.paused) 0.0 else smoothed
            session.recalcEtaLocked()
            session.publishLocked()
            if (session.active &&
                session.state != TransferSession.State.PAUSED
            ) {
                session.state = TransferSession.State.TRANSFERRING
            }
        }
        // Zero-size files never get a chunk report of their own.
        for (i in sizes.indices) {
            if (sizes[i] == 0L && !doneMarked[i] &&
                overallDone >= overallTotal
            ) {
                doneMarked[i] = true
                onFileDone(i)
            }
        }
        if (fileIndex in doneMarked.indices &&
            fileDone >= fileTotal && !doneMarked[fileIndex]
        ) {
            doneMarked[fileIndex] = true
            onFileDone(fileIndex)
        }
        activity.refreshTransferUi(sending)
    }

    override fun onLog(message: String) {
        CrashLog.note(activity, message)
    }
}

/**
 * Native send for the whole queue. Returns false only when the
 * Kotlin protocol can still take over (nothing native sent yet).
 */
internal fun MainActivity.sendDirectNative(
    list: List<Item>,
    indices: List<Int>
): Boolean {
    val generation = controlGeneration
    CrashLog.note(
        this,
        "native prepare peerVersion=$peerVersion gen=$generation " +
            "protocol=${if (peerVersion >= 7) 2 else 1}"
    )
    if (!nativeAvailable()) return false
    val files = resolveNativeFiles(list) ?: return false
    val host = socket?.inetAddress?.hostAddress ?: return false
    val out = dataOut ?: return false
    val token = randomText(24)
    CrashLog.note(
        this, "native files resolved=${files.size} host=$host"
    )

    nativeEngineActive = true
    closeKotlinDataChannels()
    val ackWait = CountDownLatch(1)
    nativeAckLatch = ackWait
    // Watchdog for the whole start handshake. Log
    // 2026-12-25: the start write blocked 48s (no ack
    // timeout could fire, it sits after the write), the
    // user cancelled, and the fallback then wrote a
    // Kotlin manifest onto the dead link. Closing the
    // socket unblocks a stuck write; 12s is the cap.
    val startDone = AtomicBoolean(false)
    Thread {
        Thread.sleep(12_000)
        if (!startDone.get() && generation == controlGeneration &&
            !intentionalStop && !TransferSession.cancelled
        ) {
            CrashLog.note(
                this,
                "native start watchdog: no ack in 12s, " +
                    "closing link gen=$generation"
            )
            try { socket?.close() } catch (e: Exception) {
                CrashLog.note(
                    this, "watchdog close failed: ${e.message}"
                )
            }
        }
    }.start()
    try {
        CrashLog.note(this, "native start writing gen=$generation")
        synchronized(sendLock) {
            // Stage logs: the 2026-12-26 stall sat between
            // "writing" and "sent" with no way to tell lock
            // wait from socket write. Now each stage logs.
            CrashLog.note(this, "native start lock acquired")
            // Device info must precede native start on the
            // wire, inside the same lock, or its bytes would
            // land inside the native protocol stream.
            sendDeviceInfoIfNeeded(out)
            out.writeByte(MSG_NATIVE_START)
            out.writeUTF(token)
            CrashLog.note(this, "native start bytes buffered")
            out.flush()
        }
        CrashLog.note(this, "native start sent, waiting ack")
    } catch (e: Exception) {
        startDone.set(true)
        // Real error, never "null": class + message.
        CrashLog.note(
            this,
            "native start send failed: " +
                "${e.javaClass.simpleName}: ${e.message} " +
                "gen=$generation current=$controlGeneration " +
                "intentional=$intentionalStop"
        )
        nativeEngineActive = false
        // Never fall back to the Kotlin manifest here:
        // the start byte may be half-written and the
        // receiver may already be in native receive, so
        // manifest bytes would corrupt both protocols.
        // Fallback is only for pre-write refusals above.
        if (!intentionalStop && !TransferSession.cancelled) {
            cleanupNativeLink()
            // A stalled start write (log 2026-12-26) retries
            // by itself: rejoin the QR group and resend.
            if (!scheduleNativeStartRetry(
                    list, indices, "start write failed"
                )
            ) {
                sendingNow = false
                failNote = "Connection lost before sending " +
                    "started. Please try again."
                show(failNote)
                endTransferSession(false, "Connection lost")
            }
        }
        return true
    }
    show("Connecting to the other phone…")
    val acked = ackWait.await(10, TimeUnit.SECONDS)
    startDone.set(true)
    if (!acked) {
        CrashLog.note(
            this,
            "native ack timeout peerVersion=$peerVersion " +
                "gen=$generation current=$controlGeneration"
        )
        cleanupNativeLink()
        if (!scheduleNativeStartRetry(
                list, indices, "ack timeout"
            )
        ) {
            sendingNow = false
            show(
                "The other phone did not respond. " +
                    "Please try again."
            )
            endTransferSession(false, "No response")
        }
        return true
    }
    CrashLog.note(this, "native ack ok gen=$generation")
    val fd = detachControlFd()
    if (fd < 0) {
        sendingNow = false
        show("Send failed. Please try again.")
        endTransferSession(false, "Send failed")
        cleanupNativeLink()
        return true
    }
    CrashLog.note(
        this,
        "native send start files=${list.size} host=$host"
    )
    show("Sending ${list.size} file(s)…")
    val begin = SystemClock.elapsedRealtime()
    val callback = NativeCallback(
        this, true,
        list.map { it.name }.toTypedArray(),
        LongArray(list.size) { files[it].length() },
        indices,
        directQueueCompletedFiles,
        directQueueCompletedBytes,
        null
    ) { index ->
        val item = list[index]
        directCurrentQueueIndex =
            indices.getOrElse(index) { index }
        completeTransferFile(true)
        directQueueCompletedFiles++
        directQueueCompletedBytes += maxOf(item.size, 0L)
        addHistory(item.name, item.size, true)
        runOnUiThread { items = items - item }
    }
    val error = try {
        NativeTransfer.nativeSend(
            fd, host, token,
            files.map { it.absolutePath }.toTypedArray(),
            list.map { it.name }.toTypedArray(),
            LongArray(list.size) { files[it].length() },
            LongArray(list.size) { list[it].modified },
            TransferConfig.PARALLEL_STREAMS,
            // MSCPP2 session protocol to a v7 peer, MSCPP1
            // unchanged to a preview26 (v6) peer.
            if (peerVersion >= 7) 2 else 1,
            callback
        )
    } catch (e: Throwable) {
        "native engine error: ${e.javaClass.simpleName}: ${e.message}"
    }
    sendingNow = false
    directCurrentQueueIndex = -1
    if (error.isEmpty()) {
        val seconds = maxOf(
            (SystemClock.elapsedRealtime() - begin) / 1000.0, 0.001
        )
        val speed = directQueueTotalBytes / 1048576.0 / seconds
        refreshTransferUi(true, force = true)
        show(
            "All files sent (${list.size}) • Average " +
                "%.1f MB/s".format(speed)
        )
        directRetryAttempts = 0
        endTransferSession(true, "All files sent")
    } else if (TransferSession.cancelled || intentionalStop) {
        CrashLog.note(this, "native send cancelled: $error")
        show("Transfer cancelled. Reconnect and send again to continue.")
        endTransferSession(false, "Transfer cancelled")
    } else {
        CrashLog.note(this, "native send failed: $error")
        failNote = "Send failed: $error"
        show(failNote + "\n" + resumeHint)
        endTransferSession(false, "Send failed")
    }
    cleanupNativeLink()
    return true
}

/** Staging folder the native receiver renames finished files into. */
internal fun MainActivity.nativeStagingDir(): File {
    val base = getExternalFilesDir("native-inbox")
        ?: File(filesDir, "native-inbox")
    base.mkdirs()
    return base
}

/**
 * Native receive, run on the control read thread after message
 * 19. Acks first (so the sender starts native only once this
 * side's buffered reader is out of the way), then hands the fd
 * to the engine and saves whatever landed in staging.
 */
internal fun MainActivity.receiveNative(
    token: String,
    out: DataOutputStream
) {
    nativeEngineActive = true
    receivingNow = true
    closeKotlinDataChannels()
    try {
        CrashLog.note(
            this,
            "native ack writing peerVersion=$peerVersion " +
                "gen=$controlGeneration"
        )
        synchronized(sendLock) {
            out.writeByte(MSG_NATIVE_ACK)
            out.flush()
        }
        CrashLog.note(this, "native ack sent")
    } catch (e: Exception) {
        CrashLog.note(
            this,
            "native ack send failed: " +
                "${e.javaClass.simpleName}: ${e.message}"
        )
        receivingNow = false
        cleanupNativeLink()
        return
    }
    val fd = detachControlFd()
    if (fd < 0) {
        receivingNow = false
        show("Receive failed. Please try again.")
        endTransferSession(false, "Receive failed")
        cleanupNativeLink()
        return
    }
    val staging = nativeStagingDir()
    CrashLog.note(this, "native receive start staging=${staging.path}")
    runOnUiThread {
        if (screen != "transfer") beginTransfer(false)
        show("Connected. Receiving files…")
    }
    val callback = NativeCallback(
        this, false,
        emptyArray(), LongArray(0),
        emptyList(), 0, 0L, staging
    ) { }
    val error = try {
        NativeTransfer.nativeReceive(
            fd, token, staging.absolutePath,
            TransferConfig.PARALLEL_STREAMS, callback
        )
    } catch (e: Throwable) {
        "native engine error: ${e.javaClass.simpleName}: ${e.message}"
    }
    receivingNow = false
    if (error.isEmpty()) {
        // Finished files sit in staging (plus any leftovers from
        // a crash after a previous receive): move them all into
        // the real save location and record history.
        val landed = staging.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.lastModified() }
            ?: emptyList()
        var savedMessage = "All files received"
        for (file in landed) {
            try {
                val size = file.length()
                val savedName = saveFinishedPartial(file, file.name)
                addHistory(savedName, size, false)
                savedMessage =
                    "Saved: ${saveLocationName()}/$savedName"
            } catch (e: Exception) {
                CrashLog.note(
                    this,
                    "native save failed ${file.name}: ${e.message}"
                )
                savedMessage = "Could not save ${file.name}.\n" +
                    "Free up space and ask the sender to send again"
            }
        }
        if (landed.size > 1) {
            savedMessage =
                "Saved ${landed.size} files to ${saveLocationName()}"
        }
        refreshTransferUi(false, force = true)
        show(savedMessage)
        endTransferSession(true, savedMessage)
    } else if (TransferSession.cancelled || intentionalStop) {
        CrashLog.note(this, "native receive cancelled: $error")
        show("Transfer cancelled. Reconnect to continue.")
        endTransferSession(false, "Transfer cancelled")
    } else {
        CrashLog.note(this, "native receive failed: $error")
        failNote = "Receive failed: $error"
        show(failNote + "\n" + resumeHint)
        endTransferSession(false, "Receive failed")
    }
    cleanupNativeLink()
}
