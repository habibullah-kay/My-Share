package com.habibitservice.myshare

import android.os.SystemClock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// ---------- Delta transfer (Direct only, single stream) ----------
//
// Block-aligned delta: the receiver hashes its existing copy block by
// block (while copying it to the partial file in the same pass), the
// sender transmits only blocks whose hashes differ, the receiver
// writes them into the copy and verifies the FULL SHA-256. Any
// mismatch or protocol problem falls back to a full transfer.
// Insertions that shift all later content reduce the benefit (blocks
// no longer align); correctness is never affected.

internal fun deltaBlockSizeFor(size: Long): Int = when {
    size <= 16L * 1024 * 1024 -> 256 * 1024
    size <= 256L * 1024 * 1024 -> 512 * 1024
    else -> 1024 * 1024
}

/**
 * Returns true when the file was fully handled (saved, or fallback
 * requested via ack 3). Returns false when the sender aborted delta
 * and the caller should continue with a normal full transfer.
 */
internal fun MainActivity.receiveDelta(
    input: DataInputStream,
    out: DataOutputStream,
    name: String,
    size: Long,
    modified: Long,
    candidate: ReceivedCandidate,
    senderHash: ByteArray
): Boolean {
    val blockSize = deltaBlockSizeFor(maxOf(size, candidate.size))
    val partial = partialFile(name, size, modified)
    val start = SystemClock.elapsedRealtime()

    reportReceiving(true)
    runOnUiThread { if (screen != "transfer") beginTransfer(false) }
    TransferSession.transferring()
    show("Sending only changed parts: $name")

    try {
        // Hash candidate blocks while copying it to the partial file.
        val blockHashes = mutableListOf<ByteArray>()
        var copiedBytes = 0L
        var lastCopyUi = 0L
        val source = openCandidate(candidate)
            ?: return false
        source.use { stream ->
            FileOutputStream(partial).use { target ->
                val buffer = ByteArray(blockSize)
                while (true) {
                    var filled = 0
                    while (filled < blockSize) {
                        val n = stream.read(buffer, filled, blockSize - filled)
                        if (n < 0) break
                        filled += n
                    }
                    if (filled == 0) break
                    val digest = MessageDigest.getInstance("SHA-256")
                    digest.update(buffer, 0, filled)
                    blockHashes += digest.digest()
                    target.write(buffer, 0, filled)
                    copiedBytes += filled
                    val nowMs = SystemClock.elapsedRealtime()
                    if (nowMs - lastCopyUi > 500 &&
                        candidate.size > 0
                    ) {
                        lastCopyUi = nowMs
                        val pct = copiedBytes * 100 / candidate.size
                        show(
                            "Checking changed parts… $pct% ($name)"
                        )
                    }
                    if (filled < blockSize) break
                }
            }
        }
        RandomAccessFile(partial, "rw").use { it.setLength(size) }
        metaFile(partial).delete()

        synchronized(sendLock) {
            out.writeByte(5)
            out.writeInt(-4)
            out.writeInt(blockSize)
            out.writeInt(blockHashes.size)
            blockHashes.forEach { out.write(it) }
            out.flush()
        }

        when (val marker = input.readByte().toInt()) {
            13 -> {
                // Sender decided too much changed; full transfer next.
                partial.delete()
                show("Too much changed. Receiving the full file…")
                TransferSession.waiting()
                return false
            }
            12 -> Unit
            else -> throw IOException("Delta protocol error ($marker)")
        }

        val changedCount = input.readInt()
        val totalBlocks = ((size + blockSize - 1) / blockSize).toInt()
        var receivedBytes = 0L
        var lastUi = 0L

        RandomAccessFile(partial, "rw").use { raf ->
            val buffer = ByteArray(TransferConfig.STREAM_BUFFER)
            repeat(changedCount) {
                val index = input.readInt()
                val length = input.readInt()
                if (index < 0 || index >= totalBlocks || length < 0 ||
                    length > blockSize
                ) {
                    throw IOException("Delta block out of range")
                }
                raf.seek(index.toLong() * blockSize)
                var remaining = length
                while (remaining > 0) {
                    if (!TransferSession.awaitIfPaused()) {
                        throw IOException("Cancelled")
                    }
                    val n = input.read(
                        buffer, 0, minOf(buffer.size, remaining)
                    )
                    if (n < 0) throw EOFException()
                    raf.write(buffer, 0, n)
                    remaining -= n
                    receivedBytes += n
                }

                val now = SystemClock.elapsedRealtime()
                if (now - lastUi > 200) {
                    lastUi = now
                    val matched = size - changedCount.toLong() * blockSize
                    val done = (maxOf(matched, 0L) + receivedBytes)
                        .coerceAtMost(size)
                    val seconds = maxOf((now - start) / 1000.0, 0.3)
                    updateTransfer(
                        false, name, done, size,
                        receivedBytes / 1048576.0 / seconds,
                        "direct-recv|${TransferSession.completedFiles}|$name|$size",
                        TransferSession.nextPendingIndex()
                            ?: TransferSession.completedFiles
                    )
                }
            }
        }

        // Full-file verification is mandatory for delta.
        val marker = input.readByte().toInt()
        if (marker != 7) throw IOException("Missing integrity check")
        val expected = ByteArray(32).also { input.readFully(it) }
        val actual = partial.inputStream().buffered().use {
            HashCache.hashStream(it)
        }

        if (!MessageDigest.isEqual(actual, expected) ||
            !MessageDigest.isEqual(actual, senderHash)
        ) {
            partial.delete()
            synchronized(sendLock) {
                out.writeByte(2)
                out.writeByte(3)
                out.flush()
            }
            show("Changed-parts copy did not verify. Receiving the full file…")
            TransferSession.waiting()
            return true
        }

        HashCache.put(
            this,
            "recv|${partial.absolutePath}|$size|${partial.lastModified()}",
            actual
        )
        finishReceive(name, size, partial, out, start, 0L)
        return true
    } finally {
        reportReceiving(false)
    }
}

/**
 * Sender side of delta. Returns (bytes sent, ack code) like
 * sendDirectOne, or null when delta was aborted and the caller
 * should continue with a normal full transfer on the same link.
 */
internal fun MainActivity.sendDelta(
    item: Item,
    out: DataOutputStream,
    channel: java.nio.channels.FileChannel,
    size: Long,
    fullHash: ByteArray,
    onProgress: (itemDone: Long, itemSize: Long) -> Unit
): Pair<Long, Int>? {
    val blockSize = deltaBlockSize
    val receiverHashes = deltaBlockHashes
    if (blockSize <= 0) return null

    val totalBlocks = ((size + blockSize - 1) / blockSize).toInt()
    val changed = mutableListOf<Int>()
    var matchedBytes = 0L

    // Compare aligned blocks; hash while reading each block once.
    val buffer = ByteBuffer.allocateDirect(blockSize)
    for (index in 0 until totalBlocks) {
        if (!TransferSession.awaitIfPaused()) throw IOException("Cancelled")
        val start = index.toLong() * blockSize
        val length = minOf(blockSize.toLong(), size - start).toInt()
        buffer.clear()
        buffer.limit(length)
        var read = 0
        while (read < length) {
            val n = channel.read(buffer, start + read)
            if (n < 0) throw IOException("File changed during transfer")
            read += n
        }
        buffer.flip()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(buffer.duplicate())
        val mine = digest.digest()
        val theirs = receiverHashes.getOrNull(index)
        if (theirs != null && length == blockSize &&
            MessageDigest.isEqual(mine, theirs)
        ) {
            matchedBytes += length
        } else if (theirs != null && index == totalBlocks - 1 &&
            MessageDigest.isEqual(mine, theirs)
        ) {
            matchedBytes += length
        } else {
            changed += index
        }
    }

    val changedBytes = changed.sumOf {
        minOf(blockSize.toLong(), size - it.toLong() * blockSize)
    }

    if (changedBytes > size * TransferConfig.DELTA_ABORT_RATIO) {
        synchronized(sendLock) {
            out.writeByte(13)
            out.flush()
        }
        show("Too much changed. Sending the full file…")
        return null
    }

    show("Sending only changed parts: ${item.name}")

    val ackWait = CountDownLatch(1)
    ackLatch = ackWait

    synchronized(sendLock) {
        out.writeByte(12)
        out.writeInt(changed.size)
        out.flush()
    }

    var sent = 0L
    val sendBuffer = ByteBuffer.allocateDirect(TransferConfig.STREAM_BUFFER)
    for (index in changed) {
        val start = index.toLong() * blockSize
        val length = minOf(blockSize.toLong(), size - start).toInt()
        synchronized(sendLock) {
            out.writeInt(index)
            out.writeInt(length)
            out.flush()
        }
        var position = start
        val end = start + length
        while (position < end) {
            if (!TransferSession.awaitIfPaused()) {
                throw IOException("Cancelled")
            }
            sendBuffer.clear()
            sendBuffer.limit(
                minOf(sendBuffer.capacity().toLong(), end - position).toInt()
            )
            val n = channel.read(sendBuffer, position)
            if (n < 0) throw IOException("File changed during transfer")
            sendBuffer.flip()
            val bytes = ByteArray(sendBuffer.remaining())
            sendBuffer.get(bytes)
            synchronized(sendLock) { out.write(bytes) }
            position += n
            sent += n
            onProgress(
                (matchedBytes + sent).coerceAtMost(size), size
            )
        }
        synchronized(sendLock) { out.flush() }
    }

    synchronized(sendLock) {
        out.writeByte(7)
        out.write(fullHash)
        out.flush()
    }

    var acked = false
    var waited = 0
    while (!acked && waited < 600 && dataOut != null) {
        acked = ackWait.await(1, TimeUnit.SECONDS)
        waited++
    }
    if (!acked) throw IOException("No confirmation received")

    return sent to ackCode
}
