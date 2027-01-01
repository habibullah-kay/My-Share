package com.habibitservice.myshare

import android.content.Context
import android.net.Uri
import java.io.InputStream
import java.nio.charset.Charset

// Embedded lyrics for the Song | Lyrics switch: reads the
// ID3v2 USLT frame from an MP3 (the common case) without
// loading the whole file. Returns null when the file has
// no lyrics tag; the screen then says so plainly instead
// of showing a dead tab.

internal fun loadEmbeddedLyrics(
    context: Context,
    uri: Uri
): String? {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            readId3Lyrics(input)
        }
    } catch (e: Exception) {
        CrashLog.note(
            context,
            "lyrics read failed: ${e.javaClass.simpleName} ${e.message}"
        )
        null
    }
}

private fun readId3Lyrics(input: InputStream): String? {
    val header = ByteArray(10)
    if (!readFully(input, header)) return null
    if (header[0] != 'I'.code.toByte() ||
        header[1] != 'D'.code.toByte() ||
        header[2] != '3'.code.toByte()
    ) {
        return null
    }
    val major = header[3].toInt() and 0xFF
    if (major !in 2..4) return null
    // Tag size is syncsafe (7 bits per byte).
    var tagSize = 0
    for (i in 6..9) {
        tagSize = (tagSize shl 7) or (header[i].toInt() and 0x7F)
    }
    if (tagSize <= 0 || tagSize > 64 * 1024 * 1024) return null
    // Extended header flag: skip it when present.
    var remaining = tagSize
    if (header[5].toInt() and 0x40 != 0) {
        val ext = ByteArray(4)
        if (!readFully(input, ext)) return null
        val extSize = if (major == 4) {
            syncsafe(ext)
        } else {
            int32(ext)
        }
        val skip = if (major == 4) extSize - 4 else extSize
        if (skip < 0 || !skipFully(input, skip.toLong())) {
            return null
        }
        remaining -= 4 + skip
    }
    val frameHeaderSize = if (major == 2) 6 else 10
    while (remaining > frameHeaderSize) {
        val fh = ByteArray(frameHeaderSize)
        if (!readFully(input, fh)) return null
        remaining -= frameHeaderSize
        val id: String
        val size: Int
        if (major == 2) {
            id = String(fh, 0, 3, Charsets.US_ASCII)
            size = ((fh[3].toInt() and 0xFF) shl 16) or
                ((fh[4].toInt() and 0xFF) shl 8) or
                (fh[5].toInt() and 0xFF)
        } else {
            id = String(fh, 0, 4, Charsets.US_ASCII)
            size = if (major == 4) {
                syncsafe(fh.copyOfRange(4, 8))
            } else {
                int32(fh.copyOfRange(4, 8))
            }
        }
        if (size <= 0 || size > remaining) return null
        if (id == "USLT" || id == "ULT") {
            val body = ByteArray(size)
            if (!readFully(input, body)) return null
            return parseUslt(body)
        }
        if (!skipFully(input, size.toLong())) return null
        remaining -= size
    }
    return null
}

private fun parseUslt(body: ByteArray): String? {
    if (body.size < 5) return null
    val encoding = body[0].toInt() and 0xFF
    val charset: Charset = when (encoding) {
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }
    // Bytes 1..3 are the language; then a null-terminated
    // descriptor (double null for UTF-16), then the text.
    var start = 4
    if (encoding == 1 || encoding == 2) {
        while (start + 1 < body.size &&
            !(body[start].toInt() == 0 &&
                body[start + 1].toInt() == 0)
        ) {
            start += 2
        }
        start += 2
    } else {
        while (start < body.size && body[start].toInt() != 0) {
            start++
        }
        start++
    }
    if (start >= body.size) return null
    val text = String(
        body, start, body.size - start, charset
    ).trim('\u0000', ' ', '\n', '\r')
    return text.ifEmpty { null }
}

private fun syncsafe(bytes: ByteArray): Int {
    var value = 0
    for (b in bytes) {
        value = (value shl 7) or (b.toInt() and 0x7F)
    }
    return value
}

private fun int32(bytes: ByteArray): Int {
    var value = 0
    for (b in bytes) {
        value = (value shl 8) or (b.toInt() and 0xFF)
    }
    return value
}

private fun readFully(input: InputStream, out: ByteArray): Boolean {
    var done = 0
    while (done < out.size) {
        val read = input.read(out, done, out.size - done)
        if (read < 0) return false
        done += read
    }
    return true
}

private fun skipFully(input: InputStream, count: Long): Boolean {
    var left = count
    val buffer = ByteArray(8192)
    while (left > 0) {
        val skipped = input.skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            val read = input.read(
                buffer, 0, minOf(buffer.size.toLong(), left).toInt()
            )
            if (read < 0) return false
            left -= read
        }
    }
    return true
}
