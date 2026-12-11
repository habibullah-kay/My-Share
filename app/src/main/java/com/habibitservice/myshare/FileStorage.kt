
package com.habibitservice.myshare

import android.content.ContentValues
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

internal fun MainActivity.safeName(raw: String): String {
    var s = raw.replace(
        Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"),
        "_"
    ).trim()

    if (s.isEmpty() || s == "." || s == "..") {
        s = "file_${System.currentTimeMillis()}"
    }

    if (s.length > 150) {
        val dot = s.lastIndexOf('.')
        s = if (dot > 0 && s.length - dot <= 10) {
            s.take(140) + s.substring(dot)
        } else {
            s.take(150)
        }
    }

    return s
}

internal fun MainActivity.fileName(uri: Uri): String {
    try {
        contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && it.moveToFirst()) {
                return safeName(it.getString(column))
            }
        }
    } catch (_: Exception) {
    }

    return "file_${System.currentTimeMillis()}"
}

internal fun MainActivity.fileSize(uri: Uri): Long {
    try {
        contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.SIZE)

            if (column >= 0 && it.moveToFirst() && !it.isNull(column)) {
                return it.getLong(column)
            }
        }
    } catch (_: Exception) {
    }

    return -1L
}

internal fun MainActivity.fileModified(uri: Uri): Long {
    try {
        contentResolver.query(uri, null, null, null, null)?.use {
            val column = it.getColumnIndex(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )

            if (column >= 0 && it.moveToFirst() && !it.isNull(column)) {
                return it.getLong(column)
            }
        }
    } catch (_: Exception) {
    }

    return 0L
}

// অসম্পূর্ণ ফাইল সংরক্ষণ

internal fun MainActivity.partialDir(): File {
    val base = getExternalFilesDir("partial")
        ?: File(filesDir, "partial")

    base.mkdirs()
    return base
}

internal fun MainActivity.partialFile(
    name: String,
    size: Long,
    modified: Long
): File {
    val bytes = MessageDigest.getInstance("SHA-1")
        .digest("$name|$size|$modified".toByteArray())

    val hex = bytes.joinToString("") {
        "%02x".format(it)
    }.take(24)

    return File(partialDir(), "$hex.part")
}

internal fun MainActivity.cleanOldPartials() {
    try {
        val limit = System.currentTimeMillis() -
            7L * 24 * 3600 * 1000

        partialDir().listFiles()?.forEach {
            if (it.lastModified() < limit) it.delete()
        }
    } catch (_: Exception) {
    }
}

internal fun MainActivity.clearPartials() {
    val files = partialDir().listFiles() ?: emptyArray()
    val total = files.sumOf { it.length() }

    files.forEach { it.delete() }

    show("অসম্পূর্ণ ফাইল মুছেছে: ${files.size} টি (${sizeText(total)})")
}

// ফাইলের নাম একই হলে নতুন নাম তৈরি

internal fun MainActivity.uniqueFile(
    dir: File,
    name: String
): File {
    var file = File(dir, name)

    if (!file.exists()) return file

    val dot = name.lastIndexOf('.')
    val base = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""

    var i = 1

    while (file.exists()) {
        file = File(dir, "$base ($i)$ext")
        i++
    }

    return file
}

// Download/My Share ফোল্ডারে ফাইল সেভ

@Suppress("DEPRECATION")
internal fun MainActivity.saveToMyShare(
    rawName: String,
    write: (OutputStream) -> Unit
): String {
    val name = safeName(rawName)

    if (Build.VERSION.SDK_INT >= 29) {
        val ext = name.substringAfterLast('.', "").lowercase()

        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/" + folderName
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri = contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values
        ) ?: throw IOException("ফাইল তৈরি করা যায়নি")

        try {
            val stream = contentResolver.openOutputStream(uri)
                ?: throw IOException("ফাইল খোলা যায়নি")

            stream.use { write(it) }

            val finished = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }

            contentResolver.update(uri, finished, null, null)
        } catch (e: Exception) {
            try {
                contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
            }

            throw e
        }

        return name
    }

    val dir = File(
        Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS
        ),
        folderName
    )

    if (!dir.exists() && !dir.mkdirs()) {
        throw IOException(
            "My Share ফোল্ডার বানানো যায়নি, Storage পারমিশন দিন"
        )
    }

    val target = uniqueFile(dir, name)

    try {
        FileOutputStream(target).use { write(it) }
    } catch (e: Exception) {
        target.delete()
        throw e
    }

    MediaScannerConnection.scanFile(
        this,
        arrayOf(target.absolutePath),
        null,
        null
    )

    return target.name
}
