package com.habibitservice.myshare

import android.os.SystemClock
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest

// ---------- Range bookkeeping (resume with parallel streams) ----------

internal fun splitRanges(size: Long, streams: Int): List<Pair<Long, Long>> {
    if (size <= 0) return listOf(0L to 0L)
    val count = minOf(streams.toLong(), maxOf(1L, size)).toInt()
    val base = size / count
    val ranges = mutableListOf<Pair<Long, Long>>()
    var start = 0L
    for (i in 0 until count) {
        val end = if (i == count - 1) size else start + base
        ranges += start to end
        start = end
    }
    return ranges
}

internal fun metaFile(partial: File): File =
    File(partial.parentFile, partial.name + ".meta")

internal fun readMeta(partial: File, size: Long, streams: Int): LongArray? {
    val meta = metaFile(partial)
    if (!meta.exists() || !partial.exists()) return null
    return try {
        DataInputStream(meta.inputStream().buffered()).use { input ->
            if (input.readInt() != DirectTransfer.META_MAGIC) return null
            if (input.readLong() != size) return null
            if (input.readInt() != streams) return null
            val received = LongArray(streams) { input.readLong() }
            val ranges = splitRanges(size, streams)
            for (i in received.indices) {
                val length = ranges[i].second - ranges[i].first
                if (received[i] < 0 || received[i] > length) return null
            }
            received
        }
    } catch (_: Exception) {
        null
    }
}

internal fun writeMeta(partial: File, size: Long, received: LongArray) {
    try {
        DataOutputStream(
            BufferedOutputStream(FileOutputStream(metaFile(partial)))
        ).use { out ->
            out.writeInt(DirectTransfer.META_MAGIC)
            out.writeLong(size)
            out.writeInt(received.size)
            received.forEach { out.writeLong(it) }
        }
    } catch (_: Exception) {
    }
}

// ---------- Receiving ----------

internal fun MainActivity.receiveFile(
    input: DataInputStream,
    out: DataOutputStream,
    buffer: ByteArray
) {
    // Protocol v1 receiver (old sender): single stream, offset resume.
    val name = safeName(input.readUTF())
    val size = input.readLong()
    val modified = input.readLong()

    val partial = partialFile(name, size, modified)
    var offset = if (partial.exists()) partial.length() else 0L
    if (offset > size) {
        partial.delete()
        offset = 0L
    }

    val free = partial.parentFile?.usableSpace ?: 0L
    if (free < (size - offset) + (32L shl 20)) {
        synchronized(sendLock) {
            out.writeByte(3)
            out.writeLong(-1L)
            out.flush()
        }
        val need = sizeText(size - offset)
        runOnUiThread { show("Not enough space: free at least $need and try again") }
        return
    }

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.ensureFileQueue(size, name)
    TransferSession.transferring()

    val start = SystemClock.elapsedRealtime()
    var got = offset
    var smoothed = 0.0

    try {
        synchronized(sendLock) {
            out.writeByte(3)
            out.writeLong(offset)
            out.flush()
        }
        if (offset > 0) {
            val from = sizeText(offset)
            runOnUiThread { show("Resuming from $from") }
        }

        try {
            var last = 0L
            FileOutputStream(partial, true).use { stream ->
                while (got < size) {
                    if (!TransferSession.awaitIfPaused()) {
                        throw IOException("Cancelled")
                    }
                    val want = minOf(buffer.size.toLong(), size - got).toInt()
                    val n = input.read(buffer, 0, want)
                    if (n < 0) throw EOFException()
                    stream.write(buffer, 0, n)
                    got += n

                    val now = SystemClock.elapsedRealtime()
                    if (now - last > 200) {
                        last = now
                        val seconds = maxOf((now - start) / 1000.0, 0.3)
                        val instant = (got - offset) / 1048576.0 / seconds
                        smoothed = if (smoothed == 0.0) instant
                        else smoothed * 0.7 + instant * 0.3
                        updateTransfer(
                            false, name, got, size, smoothed,
                            "direct-recv|${TransferSession.completedFiles}|$name|$size",
                            TransferSession.nextPendingIndex()
                                ?: TransferSession.completedFiles
                        )
                    }
                }
            }
        } catch (e: Exception) {
            failNote = "Receive incomplete: ${sizeText(got)} / ${sizeText(size)} saved"
            throw e
        }

        finishReceive(name, size, partial, out, start, offset)
    } finally {
        reportReceiving(false)
    }
}

internal fun MainActivity.receiveFileV2(
    input: DataInputStream,
    out: DataOutputStream,
    v3: Boolean
) {
    val name = safeName(input.readUTF())
    val size = input.readLong()
    val modified = input.readLong()
    val proposed = input.readInt().coerceIn(1, TransferConfig.PARALLEL_STREAMS)

    var senderHash: ByteArray? = null
    var noDelta = !v3
    if (v3) {
        val options = input.readByte().toInt()
        noDelta = options and 2 != 0
        if (options and 1 != 0) {
            senderHash = ByteArray(32).also { input.readFully(it) }
        }
    }

    TransferSession.ensureFileQueue(size, name)
    CrashLog.note(
        this,
        "recv header name=$name size=$size proposed=$proposed " +
            "v3=$v3 senderHash=${senderHash != null}"
    )
    if (size > TransferConfig.DEDUP_MAX_BYTES) {
        CrashLog.note(
            this,
            "recv large file: dedup/delta skipped, streaming now"
        )
        show("Receiving: $name")
    }

    // Dedup / delta decision (Direct only). Cheap pre-check first:
    // a same-named file must actually exist in the save folder.
    // History alone never causes a skip.
    if (false && v3 && size > 0) { // dedup/delta disabled: stream now
        val candidate = findReceivedCandidate(name)
        val historyHint = readHistory().any {
            !it.sent && it.name == name && it.size == size
        }
        if (candidate != null && (candidate.size == size || !noDelta)) {
            if (senderHash == null) {
                // Ask the sender for the file hash (it caches it, so
                // this extra pass happens at most once per file).
                synchronized(sendLock) {
                    out.writeByte(5)
                    out.writeInt(-3)
                    out.flush()
                }
                val marker = input.readByte().toInt()
                if (marker != 11) throw IOException("Missing file hash")
                senderHash = ByteArray(32).also { input.readFully(it) }
            }

            // Dedup: identical size + SHA-256 already on this device.
            if (candidate.size == size) {
                val existing = candidateHash(candidate)
                if (existing != null &&
                    MessageDigest.isEqual(existing, senderHash)
                ) {
                    synchronized(sendLock) {
                        out.writeByte(5)
                        out.writeInt(-2)
                        out.flush()
                    }
                    runOnUiThread {
                        if (screen != "transfer") beginTransfer(false)
                    }
                    updateTransfer(
                        false, name, size, size, 0.0,
                        "direct-recv|${TransferSession.completedFiles}|$name|$size",
                        TransferSession.nextPendingIndex()
                            ?: TransferSession.completedFiles
                    )
                    completeTransferFile(false, skipped = true)
                    show("Already on device — skipped: $name")
                    TransferSession.waiting("Already on device — skipped")
                    return
                }
            }

            // Delta: older version of the same-named file exists.
            if (!noDelta && size >= TransferConfig.DELTA_MIN_BYTES &&
                candidate.size > 0
            ) {
                val handled = receiveDelta(
                    input, out, name, size, modified, candidate, senderHash
                )
                if (handled) return
                // Delta aborted by sender: fall through to full transfer.
            }
        } else if (historyHint) {
            // History says we received it before but the file is gone:
            // transfer normally, never skip on history alone.
        }
    }

    // Data sockets may still be connecting; give them a moment.
    if (proposed > 1) {
        var waited = 0
        while (dataChannels.size < proposed && waited < 20) {
            Thread.sleep(100)
            waited++
        }
    }

    val streams = if (proposed > 1 && dataChannels.size >= 2) {
        minOf(proposed, dataChannels.size)
    } else {
        1
    }
    val ranges = splitRanges(size, streams)
    val partial = partialFile(name, size, modified)

    var received = readMeta(partial, size, streams)
    if (received == null) {
        received = LongArray(streams)
        if (streams == 1 && partial.exists()) {
            // Single-stream partial from an earlier session: append.
            received[0] = minOf(partial.length(), size)
        } else if (partial.exists()) {
            // Layout changed (different stream count): restart clean
            // rather than guess which bytes are valid.
            partial.delete()
            metaFile(partial).delete()
        }
    }

    val alreadyHave = received.sum()
    val remaining = size - alreadyHave
    val free = partial.parentFile?.usableSpace ?: 0L
    if (free < remaining + (32L shl 20)) {
        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(0)
            out.flush()
        }
        val need = sizeText(remaining)
        runOnUiThread { show("Not enough space: free at least $need and try again") }
        return
    }

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.transferring()

    val start = SystemClock.elapsedRealtime()
    val digests = Array(streams) { MessageDigest.getInstance("SHA-256") }
    val receivedNow = received.copyOf()
    val progressLock = Any()
    var lastUi = 0L
    var smoothed = 0.0
    var lastMeta = 0L

    fun reportProgress() {
        val now = SystemClock.elapsedRealtime()
        synchronized(progressLock) {
            if (now - lastMeta > 2000) {
                lastMeta = now
                writeMeta(partial, size, receivedNow)
            }
            if (now - lastUi <= 200) return
            lastUi = now
            val done = receivedNow.sum()
            val seconds = maxOf((now - start) / 1000.0, 0.3)
            val instant = (done - alreadyHave) / 1048576.0 / seconds
            smoothed = if (smoothed == 0.0) instant
            else smoothed * 0.7 + instant * 0.3
            updateTransfer(
                false, name, done, size, smoothed,
                "direct-recv|${TransferSession.completedFiles}|$name|$size",
                TransferSession.nextPendingIndex()
                    ?: TransferSession.completedFiles
            )
        }
    }

    try {
        // Prepare the partial file for positional range writes.
        RandomAccessFile(partial, "rw").use { raf ->
            if (raf.length() < size) raf.setLength(size)
        }
        writeMeta(partial, size, receivedNow)

        CrashLog.note(
            this,
            "recv reply streams=$streams alreadyHave=$alreadyHave"
        )
        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(streams)
            for (i in ranges.indices) {
                out.writeLong(ranges[i].first + receivedNow[i])
            }
            out.flush()
        }

        if (alreadyHave > 0) {
            val from = sizeText(alreadyHave)
            runOnUiThread { show("Resuming from $from") }
        }

        try {
            if (streams == 1) {
                val buffer = ByteArray(TransferConfig.STREAM_BUFFER)
                var position = receivedNow[0]
                RandomAccessFile(partial, "rw").use { raf ->
                    raf.seek(position)
                    while (position < size) {
                        if (!TransferSession.awaitIfPaused()) {
                            throw IOException("Cancelled")
                        }
                        val want = minOf(
                            buffer.size.toLong(), size - position
                        ).toInt()
                        val n = input.read(buffer, 0, want)
                        if (n < 0) throw EOFException()
                        digests[0].update(buffer, 0, n)
                        raf.write(buffer, 0, n)
                        position += n
                        receivedNow[0] = position
                        reportProgress()
                    }
                }
            } else {
                val errors = arrayOfNulls<Exception>(streams)
                val fileChannel = RandomAccessFile(partial, "rw").channel
                val threads = ranges.mapIndexed { index, range ->
                    Thread {
                        try {
                            val channel = dataChannels[index]
                            val buffer = ByteBuffer.allocateDirect(
                                TransferConfig.STREAM_BUFFER
                            )
                            var position = range.first + receivedNow[index]
                            while (position < range.second) {
                                if (!TransferSession.awaitIfPaused()) {
                                    throw IOException("Cancelled")
                                }
                                buffer.clear()
                                buffer.limit(
                                    minOf(
                                        buffer.capacity().toLong(),
                                        range.second - position
                                    ).toInt()
                                )
                                val n = channel.read(buffer)
                                if (n < 0) throw EOFException()
                                buffer.flip()
                                digests[index].update(buffer.duplicate())
                                var written = 0
                                while (buffer.hasRemaining()) {
                                    written += fileChannel.write(
                                        buffer, position + written
                                    )
                                }
                                position += n
                                receivedNow[index] = position - range.first
                                reportProgress()
                            }
                        } catch (e: Exception) {
                            errors[index] = e
                        }
                    }.apply { start() }
                }
                threads.forEach { it.join() }
                try { fileChannel.close() } catch (_: Exception) {}
                errors.firstOrNull { it != null }?.let { throw it }
            }
        } catch (e: Exception) {
            writeMeta(partial, size, receivedNow)
            failNote = "Receive incomplete: " +
                "${sizeText(receivedNow.sum())} / ${sizeText(size)} saved"
            throw e
        }

        writeMeta(partial, size, receivedNow)

        // Session hashes, computed while streaming on both sides.
        val marker = input.readByte().toInt()
        if (marker != 7) throw IOException("Missing integrity check")
        var hashesOk = true
        for (i in 0 until streams) {
            val expected = ByteArray(32)
            input.readFully(expected)
            if (!MessageDigest.isEqual(digests[i].digest(), expected)) {
                hashesOk = false
            }
        }

        if (!hashesOk) {
            partial.delete()
            metaFile(partial).delete()
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(2)
                out.flush()
            }
            show("File was damaged in transfer. Asking the sender to send it again…")
            TransferSession.waiting()
            return
        }

        finishReceive(name, size, partial, out, start, alreadyHave)
    } finally {
        reportReceiving(false)
    }
}

internal fun MainActivity.finishReceive(
    name: String,
    size: Long,
    partial: File,
    out: DataOutputStream,
    start: Long,
    alreadyHave: Long
) {
    // Integrity was verified in-stream, so acknowledge and
    // complete immediately — the sender and the UI do not wait
    // for the final move into the save folder.
    synchronized(sendLock) {
        out.writeByte(2)
        out.writeByte(1)
        out.flush()
    }

    val seconds = maxOf((SystemClock.elapsedRealtime() - start) / 1000.0, 0.001)
    val average = (size - alreadyHave) / 1048576.0 / seconds

    updateTransfer(
        false, name, size, size, average,
        "direct-recv|${TransferSession.completedFiles}|$name|$size",
        TransferSession.nextPendingIndex()
            ?: TransferSession.completedFiles
    )
    completeTransferFile(false)
    directRetryAttempts = 0

    var savedName = name
    var message: String
    try {
        savedName = saveFinishedPartial(partial, name)
        metaFile(partial).delete()
        message = "Saved: ${saveLocationName()}/$savedName"
        addHistory(savedName, size, false)
    } catch (e: Exception) {
        // Partial is kept, so sending again resumes/completes
        // without re-transferring verified bytes unnecessarily.
        message = "Could not save the file.\n" +
            "Free up space and ask the sender to send again"
    }

    show(message)
    // Stay in the foreground service, ready for the next file.
    TransferSession.waiting(message)
}
