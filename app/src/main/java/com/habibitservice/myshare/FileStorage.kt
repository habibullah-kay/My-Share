
package com.habibitservice.myshare

import android.content.ContentValues
import android.content.Intent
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
import android.widget.Toast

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
        val limit = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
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
    show("Deleted incomplete files: ${files.size} (${sizeText(total)})")
}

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


// ---------- Save location (Settings -> General) ----------
//
// Default stays Download/My Share. Only when the user picks a
// folder in Settings does saving move to that document tree.
// Partial/resume files always stay in app storage; only the
// finished file is written to the chosen folder.

internal const val SAVE_LOCATION_REQUEST = 42

private const val PREF_SAVE_TREE_URI = "save_tree_uri"

internal fun MainActivity.storedSaveTreeUri(): Uri? =
    prefs.getString(PREF_SAVE_TREE_URI, null)
        ?.takeIf { it.isNotEmpty() }
        ?.let { Uri.parse(it) }

internal fun MainActivity.hasTreePermission(uri: Uri): Boolean =
    contentResolver.persistedUriPermissions.any {
        it.uri == uri && it.isReadPermission && it.isWritePermission
    }

/** The chosen folder, only while its permission is still held. */
internal fun MainActivity.customSaveTreeUri(): Uri? =
    storedSaveTreeUri()?.takeIf { hasTreePermission(it) }

internal fun MainActivity.hasCustomSaveLocation(): Boolean =
    customSaveTreeUri() != null

private fun MainActivity.treeDisplayName(uri: Uri): String {
    try {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            uri,
            DocumentsContract.getTreeDocumentId(uri)
        )
        contentResolver.query(
            docUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getString(0)?.takeIf { it.isNotEmpty() }
                    ?.let { return it }
            }
        }
    } catch (_: Exception) {
    }
    return "Chosen folder"
}

private fun MainActivity.treeDisplayPath(uri: Uri): String {
    try {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val path = docId.substringAfter(':', "")
        if (path.isNotEmpty()) return path
    } catch (_: Exception) {
    }
    return treeDisplayName(uri)
}

/** Folder name for "Saved ..." messages. */
internal fun MainActivity.saveLocationName(): String =
    customSaveTreeUri()?.let { treeDisplayName(it) } ?: folderName

/** Settings row subtitle: current location + reset hint. */
internal fun MainActivity.saveLocationSubtitle(): String {
    val custom = customSaveTreeUri()
    return when {
        custom != null ->
            treeDisplayPath(custom) +
                "\nLong-press to use Download/$folderName"

        storedSaveTreeUri() != null ->
            "Download/$folderName" +
                "\nFolder access was lost. Tap to choose again"

        else -> "Download/$folderName"
    }
}

internal fun MainActivity.chooseSaveLocation() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        )
        if (Build.VERSION.SDK_INT >= 26) {
            storedSaveTreeUri()?.let {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, it)
            }
        }
    }
    try {
        startActivityForResult(intent, SAVE_LOCATION_REQUEST)
    } catch (_: Exception) {
        Toast.makeText(
            this,
            "No folder picker is available on this phone.",
            Toast.LENGTH_LONG
        ).show()
    }
}

internal fun MainActivity.onSaveLocationPicked(data: Intent?) {
    val uri = data?.data ?: return
    val flags = (data.flags and
        (Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION))

    try {
        contentResolver.takePersistableUriPermission(uri, flags)
    } catch (_: Exception) {
        Toast.makeText(
            this,
            "That folder could not be kept. " +
                "Files will save to Download/$folderName.",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    val old = storedSaveTreeUri()
    prefs.edit().putString(PREF_SAVE_TREE_URI, uri.toString()).apply()
    if (old != null && old != uri && hasTreePermission(old)) {
        try {
            contentResolver.releasePersistableUriPermission(
                old,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }

    Toast.makeText(
        this,
        "Save location: ${treeDisplayPath(uri)}",
        Toast.LENGTH_LONG
    ).show()
    if (screen == "settings") showSettings()
}

/** Long-press on the settings row: back to Download/My Share. */
internal fun MainActivity.resetSaveLocation(): Boolean {
    val old = storedSaveTreeUri() ?: return false
    prefs.edit().remove(PREF_SAVE_TREE_URI).apply()
    if (hasTreePermission(old)) {
        try {
            contentResolver.releasePersistableUriPermission(
                old,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }
    Toast.makeText(
        this,
        "Save location: Download/$folderName",
        Toast.LENGTH_LONG
    ).show()
    if (screen == "settings") showSettings()
    return true
}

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
