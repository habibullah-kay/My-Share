package com.habibitservice.myshare

import android.content.ContentValues
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import android.widget.Toast

private fun mimeForName(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(ext)
        ?: "application/octet-stream"
}

/**
 * Write the finished file into the chosen document tree.
 * Integrity was already verified in-stream during receive, so
 * there is no extra read-back pass here — that only added a
 * full re-read after 100%. Returns the actual saved name
 * (the provider may rename on a clash).
 */
private fun MainActivity.saveToCustomTree(
    treeUri: Uri,
    name: String,
    write: (OutputStream) -> Unit
): String {
    val parentUri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri)
    )
    val created = DocumentsContract.createDocument(
        contentResolver,
        parentUri,
        mimeForName(name),
        name
    ) ?: throw IOException("Could not create file")

    try {
        val stream = contentResolver.openOutputStream(created, "w")
            ?: throw IOException("Could not open file")
        stream.use { write(it) }
    } catch (e: Exception) {
        try {
            DocumentsContract.deleteDocument(contentResolver, created)
        } catch (_: Exception) {
        }
        throw e
    }

    return try {
        contentResolver.query(
            created,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getString(0)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } ?: name
    } catch (_: Exception) {
        name
    }
}


/**
 * Save a received file. Default: Download/My Share, unchanged.
 * With a chosen folder: write there (verified); if access was
 * lost or the write fails, fall back to the default folder with
 * a plain message. Callers' write lambdas re-open their source,
 * so a fallback re-write is safe.
 */
internal fun MainActivity.saveToMyShare(
    rawName: String,
    write: (OutputStream) -> Unit
): String {
    val name = safeName(rawName)
    val custom = customSaveTreeUri()

    if (custom != null) {
        try {
            return saveToCustomTree(custom, name, write)
        } catch (_: Exception) {
            val saved = saveToDefaultFolder(name, write)
            runOnUiThread {
                Toast.makeText(
                    this,
                    "Could not save to the chosen folder. " +
                        "Saved to Download/$folderName instead.",
                    Toast.LENGTH_LONG
                ).show()
            }
            return saved
        }
    }

    if (storedSaveTreeUri() != null) {
        // Folder was chosen before but access is gone.
        prefs.edit().remove(PREF_SAVE_TREE_URI).apply()
        val saved = saveToDefaultFolder(name, write)
        runOnUiThread {
            Toast.makeText(
                this,
                "Folder access was lost. " +
                    "Saved to Download/$folderName instead.",
                Toast.LENGTH_LONG
            ).show()
        }
        return saved
    }

    return saveToDefaultFolder(name, write)
}

@Suppress("DEPRECATION")
private fun MainActivity.saveToDefaultFolder(
    rawName: String,
    write: (OutputStream) -> Unit
): String {
    val name = safeName(rawName)

    if (Build.VERSION.SDK_INT >= 29) {
        val mime = mimeForName(name)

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
        ) ?: throw IOException("Could not create file")

        try {
            val stream = contentResolver.openOutputStream(uri)
                ?: throw IOException("Could not open file")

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
            "Could not create the My Share folder, please allow storage permission"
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


/** Fastest available copy: sendfile-style channel transfer. */
internal fun copyFast(source: File, target: OutputStream) {
    val input = java.io.FileInputStream(source)
    input.use { stream ->
        val outChannel = (target as? FileOutputStream)?.channel
        if (outChannel != null) {
            val inChannel = stream.channel
            var position = 0L
            val size = inChannel.size()
            while (position < size) {
                val moved = inChannel.transferTo(
                    position, size - position, outChannel
                )
                if (moved <= 0) break
                position += moved
            }
            if (position >= size) return
            // Fall through to a buffered copy of the remainder.
            stream.channel.position(position)
        }
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            target.write(buffer, 0, n)
        }
    }
}

/**
 * Move a finished, already hash-verified partial file into the
 * save location with as little extra work as possible:
 * pre-Android-10 default folder is a same-volume rename;
 * MediaStore/custom folder use a fast channel copy (scoped
 * storage does not allow renaming into Download). No read-back
 * verification — integrity was checked while streaming.
 * The partial is deleted only after a successful save.
 */
internal fun MainActivity.saveFinishedPartial(
    partial: File,
    rawName: String
): String {
    val name = safeName(rawName)

    if (customSaveTreeUri() == null &&
        storedSaveTreeUri() == null &&
        Build.VERSION.SDK_INT < 29
    ) {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            ),
            folderName
        )
        if (dir.exists() || dir.mkdirs()) {
            val target = uniqueFile(dir, name)
            if (partial.renameTo(target)) {
                // Media scan is asynchronous; it never blocks
                // the completion UI.
                MediaScannerConnection.scanFile(
                    this,
                    arrayOf(target.absolutePath),
                    null,
                    null
                )
                return target.name
            }
        }
        // Rename not possible: fall through to the copy path.
    }

    val saved = saveToMyShare(name) { target ->
        copyFast(partial, target)
    }
    partial.delete()
    return saved
}
