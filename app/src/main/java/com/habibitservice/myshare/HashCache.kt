package com.habibitservice.myshare

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * SHA-256 cache for dedup/delta, stored in app-private storage.
 * Keyed by identity + size + modified time, so a changed file never
 * reuses a stale hash. Capped; oldest entries are dropped.
 */
internal object HashCache {

    private const val MAX_ENTRIES = 500
    private var loaded = false
    private val map = LinkedHashMap<String, String>()

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val file = File(context.filesDir, "hash-cache.tsv")
            if (!file.exists()) return
            file.readLines().forEach { line ->
                val tab = line.lastIndexOf('\t')
                if (tab > 0) {
                    map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun get(context: Context, key: String): ByteArray? {
        load(context)
        val hex = map[key] ?: return null
        return try {
            ByteArray(hex.length / 2) {
                hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun put(context: Context, key: String, hash: ByteArray) {
        load(context)
        map[key] = hash.joinToString("") { "%02x".format(it) }
        while (map.size > MAX_ENTRIES) {
            map.remove(map.keys.first())
        }
        try {
            val file = File(context.filesDir, "hash-cache.tsv")
            file.writeText(
                map.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            )
        } catch (_: Exception) {
        }
    }

    fun hashStream(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(512 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) digest.update(buffer, 0, n)
        }
        return digest.digest()
    }
}

internal data class ReceivedCandidate(
    val uri: Uri?,
    val file: File?,
    val name: String,
    val size: Long,
    val modified: Long
) {
    fun cacheKey(): String =
        "recv|${uri ?: file?.absolutePath}|$size|$modified"
}

/**
 * Finds a previously received file with this exact name in the
 * current save folder: the chosen folder when one is set in
 * Settings, otherwise Download/My Share. Transfer history is used
 * only as a hint that such a file may exist; dedup/delta always
 * require the real file, never history alone.
 */
internal fun MainActivity.findReceivedCandidate(
    name: String
): ReceivedCandidate? {
    val safe = safeName(name)

    val customTree = customSaveTreeUri()
    if (customTree != null) {
        return findCandidateInTree(customTree, safe)
    }

    if (Build.VERSION.SDK_INT >= 29) {
        try {
            val projection = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.DATE_MODIFIED,
                MediaStore.Downloads.RELATIVE_PATH
            )
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                arrayOf(safe),
                "${MediaStore.Downloads.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                val modCol = cursor.getColumnIndexOrThrow(
                    MediaStore.Downloads.DATE_MODIFIED
                )
                val pathCol = cursor.getColumnIndexOrThrow(
                    MediaStore.Downloads.RELATIVE_PATH
                )
                while (cursor.moveToNext()) {
                    val path = cursor.getString(pathCol) ?: ""
                    if (!path.contains(folderName)) continue
                    val uri = Uri.withAppendedPath(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        cursor.getLong(idCol).toString()
                    )
                    return ReceivedCandidate(
                        uri = uri,
                        file = null,
                        name = safe,
                        size = cursor.getLong(sizeCol),
                        modified = cursor.getLong(modCol)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    @Suppress("DEPRECATION")
    val dir = File(
        Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS
        ),
        folderName
    )
    val file = File(dir, safe)
    return if (file.exists() && file.isFile) {
        ReceivedCandidate(null, file, safe, file.length(), file.lastModified())
    } else {
        null
    }
}


private fun MainActivity.findCandidateInTree(
    treeUri: Uri,
    safe: String
): ReceivedCandidate? {
    try {
        val childrenUri =
            DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri)
            )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        contentResolver.query(
            childrenUri, projection, null, null, null
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID
            )
            val nameCol = cursor.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            val sizeCol = cursor.getColumnIndex(
                DocumentsContract.Document.COLUMN_SIZE
            )
            val modCol = cursor.getColumnIndex(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            while (cursor.moveToNext()) {
                if (cursor.getString(nameCol) != safe) continue
                val uri = DocumentsContract
                    .buildDocumentUriUsingTree(
                        treeUri,
                        cursor.getString(idCol)
                    )
                return ReceivedCandidate(
                    uri = uri,
                    file = null,
                    name = safe,
                    size = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                        cursor.getLong(sizeCol)
                    } else {
                        -1L
                    },
                    modified = if (modCol >= 0 && !cursor.isNull(modCol)) {
                        cursor.getLong(modCol)
                    } else {
                        0L
                    }
                )
            }
        }
    } catch (_: Exception) {
    }
    return null
}

internal fun MainActivity.candidateHash(
    candidate: ReceivedCandidate
): ByteArray? {
    HashCache.get(this, candidate.cacheKey())?.let { return it }
    val hash = try {
        val stream = when {
            candidate.uri != null -> contentResolver.openInputStream(candidate.uri)
            candidate.file != null -> candidate.file.inputStream()
            else -> null
        } ?: return null
        stream.use { HashCache.hashStream(it) }
    } catch (_: Exception) {
        return null
    }
    HashCache.put(this, candidate.cacheKey(), hash)
    return hash
}

internal fun MainActivity.openCandidate(
    candidate: ReceivedCandidate
): InputStream? = try {
    when {
        candidate.uri != null -> contentResolver.openInputStream(candidate.uri)
        candidate.file != null -> candidate.file.inputStream()
        else -> null
    }
} catch (_: Exception) {
    null
}
