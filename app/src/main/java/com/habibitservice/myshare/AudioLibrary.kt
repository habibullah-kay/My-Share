package com.habibitservice.myshare

import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

// ---------- Complete audio library (preview7) ----------
// The old list queried only
// Audio.Media.EXTERNAL_CONTENT_URI, which is the primary
// volume only, and only files MediaStore had indexed as
// audio. Songs on an SD card, in .nomedia folders, in
// WhatsApp/Telegram voice folders (.opus), or with formats
// MediaStore files under another type never appeared.
// Now three sources are merged and de-duplicated:
//  1. Audio collection of EVERY external volume.
//  2. Files table rows with an audio extension (catches
//     formats MediaStore did not classify as audio).
//  3. Direct folder scan of internal storage + SD roots,
//     when all-files access is granted (catches anything
//     MediaStore has not scanned at all).
// Sorted A-Z by title so the list is predictable.

internal val audioExts = setOf(
    "mp3", "wav", "m4a", "m4b", "aac", "ogg", "oga", "flac",
    "opus", "amr", "awb", "wma", "aif", "aiff", "caf", "mid",
    "midi", "mka", "3ga", "aa", "ra", "voc", "vox", "dvf",
    "msv", "ape", "alac", "dsf", "dff", "wv", "tta", "spx"
)

// Fast pass (preview9): audio collections only. This is
// what paints first; the Files-table query and the storage
// folder walk are the deep pass in loadAllAudio below.
internal fun MainActivity.loadAudioFast(): List<Entry> =
    loadAudioMerged(deep = false)

internal fun MainActivity.loadAllAudio(): List<Entry> =
    loadAudioMerged(deep = true)

private fun MainActivity.loadAudioMerged(deep: Boolean): List<Entry> {
    val byKey = LinkedHashMap<String, Entry>()

    fun add(e: Entry) {
        val key = e.item.name.lowercase() + "|" + e.item.size
        val uriKey = e.item.uri.toString()
        if (!byKey.containsKey(key) && !byKey.containsKey(uriKey)) {
            byKey[key] = e
            byKey[uriKey] = e
        }
    }

    // 1. Audio collection, every volume (SD card included).
    val collections = ArrayList<Uri>()
    if (Build.VERSION.SDK_INT >= 29) {
        try {
            for (volume in MediaStore.getExternalVolumeNames(this)) {
                collections += MediaStore.Audio.Media
                    .getContentUri(volume)
            }
        } catch (_: Exception) {
        }
    }
    if (collections.isEmpty()) {
        collections += MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }
    for (collection in collections) {
        try {
            queryMedia(collection, 2).forEach { add(it) }
        } catch (_: Exception) {
        }
    }

    // 2. Files table: audio extensions MediaStore may have
    // classified as generic files (opus voice notes etc.).
    // Deep pass only: the 31-extension LIKE query is slow.
    if (deep) {
        try {
            queryAudioFilesTable().forEach { add(it) }
        } catch (_: Exception) {
        }
    }

    // 3. Folder scan fallback (all-files access only):
    // finds audio MediaStore never indexed. Deep pass only,
    // throttled by MediaCache — walking the whole storage
    // tree on every open was the main loading delay.
    if (deep && hasAllFilesAccess()) {
        try {
            scanAudioFolders().forEach { add(it) }
        } catch (_: Exception) {
        }
    }

    val all = byKey.values.distinct()
    val visible = if (musicFilterOn()) {
        all.filter { it.item.size >= 500_000 }
    } else {
        all
    }
    return visible.sortedWith(
        compareBy(
            { it.title.ifEmpty { it.item.name }.lowercase() },
            { it.item.name.lowercase() }
        )
    )
}

private fun MainActivity.queryAudioFilesTable(): List<Entry> {
    val out = ArrayList<Entry>()
    val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
    val likes = audioExts.joinToString(" OR ") {
        "LOWER($nameColumn) LIKE ?"
    }
    val args = audioExts.map { "%.$it" }.toTypedArray()
    val where = "($likes) AND " +
        MediaStore.MediaColumns.SIZE + " > 0"
    val collection = MediaStore.Files.getContentUri("external")
    val columns = mutableListOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED
    )
    if (Build.VERSION.SDK_INT >= 29) {
        columns += MediaStore.MediaColumns.RELATIVE_PATH
        columns += MediaStore.MediaColumns.DURATION
    }
    contentResolver.query(
        collection, columns.toTypedArray(), where, args,
        MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
    )?.use { c ->
        val idIdx = c.getColumnIndexOrThrow(
            MediaStore.MediaColumns._ID
        )
        val nameIdx = c.getColumnIndexOrThrow(
            MediaStore.MediaColumns.DISPLAY_NAME
        )
        val sizeIdx = c.getColumnIndexOrThrow(
            MediaStore.MediaColumns.SIZE
        )
        val dateIdx = c.getColumnIndexOrThrow(
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val relIdx = c.getColumnIndex(
            MediaStore.MediaColumns.RELATIVE_PATH
        )
        val durIdx = c.getColumnIndex(
            MediaStore.MediaColumns.DURATION
        )
        while (c.moveToNext()) {
            val name = c.getString(nameIdx) ?: continue
            val size = c.getLong(sizeIdx)
            if (size <= 0) continue
            val modified = c.getLong(dateIdx) * 1000
            val duration =
                if (durIdx >= 0) c.getLong(durIdx) else 0L
            val folder = folderOf(
                if (relIdx >= 0) c.getString(relIdx) else null,
                null, null
            )
            val parts = mutableListOf<String>()
            if (duration > 0) parts += durationText(duration)
            parts += sizeText(size)
            out += Entry(
                Item(
                    ContentUris.withAppendedId(
                        collection, c.getLong(idIdx)
                    ),
                    safeName(name), size, modified
                ),
                parts.joinToString(" • "),
                2, -1L, null, duration,
                folder.first, folder.second,
                name.substringBeforeLast('.')
            )
        }
    }
    return out
}

private fun MainActivity.scanAudioFolders(): List<Entry> {
    val out = ArrayList<Entry>()
    val roots = LinkedHashSet<File>()
    roots += filesRoot()
    // SD cards and other volumes live under /storage.
    try {
        File("/storage").listFiles()?.forEach { f ->
            if (f.isDirectory && f.name != "emulated" &&
                f.name != "self"
            ) {
                roots += f
            }
        }
    } catch (_: Exception) {
    }
    var visited = 0
    val cap = 60000

    fun walk(dir: File, depth: Int) {
        if (depth > 12 || visited > cap) return
        val children = try {
            dir.listFiles() ?: return
        } catch (_: Exception) {
            return
        }
        for (f in children) {
            if (visited++ > cap) return
            if (f.isDirectory) {
                val path = f.absolutePath
                // App-private caches hold no user songs and
                // slow the scan down badly.
                if (path.contains("/Android/data") ||
                    path.contains("/Android/obb") ||
                    f.name == ".thumbnails" ||
                    f.name == "cache"
                ) {
                    continue
                }
                walk(f, depth + 1)
            } else if (f.name.substringAfterLast('.', "")
                    .lowercase() in audioExts && f.length() > 0
            ) {
                val parent = f.parentFile
                out += Entry(
                    Item(
                        Uri.fromFile(f), safeName(f.name),
                        f.length(), f.lastModified()
                    ),
                    sizeText(f.length()),
                    2, -1L, null, 0L,
                    parent?.absolutePath ?: "",
                    parent?.name ?: "",
                    f.name.substringBeforeLast('.')
                )
            }
        }
    }

    for (root in roots) {
        try {
            if (root.isDirectory && root.canRead()) walk(root, 0)
        } catch (_: Exception) {
        }
    }
    return out
}

// Keep the media scanner aware of the save folder so newly
// received songs also enter the MediaStore index.
internal fun MainActivity.refreshAudioIndex() {
    try {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            ), folderName
        )
        if (dir.isDirectory) {
            android.media.MediaScannerConnection.scanFile(
                this, arrayOf(dir.absolutePath), null, null
            )
        }
    } catch (_: Exception) {
    }
}
