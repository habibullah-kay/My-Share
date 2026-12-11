
package com.habibitservice.myshare

import android.content.ContentUris
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val docExts = listOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv",
    "rtf", "odt", "ods", "odp", "epub", "zip", "rar", "7z"
)

internal fun MainActivity.dateText(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat(
        "dd/MM/yyyy",
        Locale.getDefault()
    ).format(Date(ms))

internal fun MainActivity.subtitleOf(
    size: Long,
    modified: Long
): String {
    val date = dateText(modified)
    return if (date.isEmpty()) {
        sizeText(size)
    } else {
        "${sizeText(size)} • $date"
    }
}

internal fun MainActivity.loadCategory(kind: Int): List<Entry> =
    when (kind) {
        0 -> queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 0)
        1 -> queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 1)
        2 -> queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 2)
        3 -> queryFiles(true)
        4 -> queryApps()
        else -> queryFiles(false)
    }

internal fun MainActivity.queryMedia(
    collection: Uri,
    kind: Int
): List<Entry> {
    val out = ArrayList<Entry>()

    val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED
    )

    contentResolver.query(
        collection,
        projection,
        null,
        null,
        MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
    )?.use { c ->

        val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)

        while (c.moveToNext()) {
            val name = c.getString(nameIdx)
            val size = c.getLong(sizeIdx)
            val modified = c.getLong(dateIdx) * 1000

            if (name != null && size > 0) {
                val id = c.getLong(idIdx)
                val uri = ContentUris.withAppendedId(collection, id)

                out += Entry(
                    Item(uri, safeName(name), size, modified),
                    subtitleOf(size, modified),
                    kind,
                    id
                )
            }
        }
    }

    return out
}

@Suppress("DEPRECATION")
internal fun MainActivity.queryFiles(docs: Boolean): List<Entry> {
    val out = ArrayList<Entry>()

    val nameColumn = MediaStore.MediaColumns.DISPLAY_NAME
    val likes = docExts.joinToString(" OR ") {
        "LOWER($nameColumn) LIKE ?"
    }
    val args = docExts.map { "%.$it" }.toTypedArray()

    val sizeOk = MediaStore.MediaColumns.SIZE + " > 0"

    val where = if (docs) {
        "($likes) AND $sizeOk"
    } else {
        MediaStore.Files.FileColumns.MEDIA_TYPE +
            " = 0 AND NOT ($likes) AND $sizeOk"
    }

    val collection = MediaStore.Files.getContentUri("external")

    val projection = arrayOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.DATA
    )

    val kind = if (docs) 3 else 5

    contentResolver.query(
        collection,
        projection,
        where,
        args,
        MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
    )?.use { c ->

        val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
        val dataIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)

        while (c.moveToNext()) {
            if (!docs && out.size >= 500) break

            val name = c.getString(nameIdx)
            val path = c.getString(dataIdx)
            var size = c.getLong(sizeIdx)
            var modified = c.getLong(dateIdx) * 1000

            var uri: Uri = ContentUris.withAppendedId(
                collection,
                c.getLong(idIdx)
            )

            var ok = name != null

            if (ok && Build.VERSION.SDK_INT >= 30) {
                val file = if (path != null) File(path) else null

                if (file != null && file.isFile && file.canRead()) {
                    uri = Uri.fromFile(file)
                    size = file.length()
                    modified = file.lastModified()
                } else {
                    ok = false
                }
            }

            if (ok && name != null) {
                out += Entry(
                    Item(uri, safeName(name), size, modified),
                    subtitleOf(size, modified),
                    kind
                )
            }
        }
    }

    return out
}

@Suppress("DEPRECATION")
internal fun MainActivity.queryApps(): List<Entry> {
    val pm = packageManager
    val out = ArrayList<Entry>()

    for (info in pm.getInstalledApplications(0)) {
        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val updated =
            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

        if (system && !updated) continue

        val file = File(info.sourceDir ?: "")
        if (!file.isFile || !file.canRead()) continue

        val appName = pm.getApplicationLabel(info).toString()
        val split = info.splitSourceDirs?.isNotEmpty() == true
        val size = file.length()
        val modified = file.lastModified()

        var subtitle = subtitleOf(size, modified)

        if (split) {
            subtitle += " • ⚠ স্প্লিট অ্যাপ"
        }

        out += Entry(
            Item(
                Uri.fromFile(file),
                safeName(appName) + ".apk",
                size,
                modified
            ),
            subtitle,
            4,
            -1L,
            info.packageName
        )
    }

    return out.sortedBy {
        it.item.name.lowercase()
    }
}

@Suppress("DEPRECATION")
internal fun MainActivity.loadThumb(e: Entry): Bitmap? {
    val key = e.item.uri.toString()

    thumbs.get(key)?.let {
        return it
    }

    var bmp: Bitmap? = null

    try {
        if (Build.VERSION.SDK_INT >= 29) {
            bmp = contentResolver.loadThumbnail(
                e.item.uri,
                Size(240, 240),
                null
            )
        } else if (e.kind == 0) {
            bmp = MediaStore.Images.Thumbnails.getThumbnail(
                contentResolver,
                e.mediaId,
                MediaStore.Images.Thumbnails.MINI_KIND,
                null
            )
        } else if (e.kind == 1) {
            bmp = MediaStore.Video.Thumbnails.getThumbnail(
                contentResolver,
                e.mediaId,
                MediaStore.Video.Thumbnails.MINI_KIND,
                null
            )
        }
    } catch (_: Exception) {
    }

    if (bmp != null) {
        thumbs.put(key, bmp)
    }

    return bmp
}

internal fun MainActivity.docColor(ext: String): String =
    when (ext) {
        "PDF" -> "#FFCDD2"
        "DOC", "DOCX", "TXT", "RTF", "ODT" -> "#BBDEFB"
        "XLS", "XLSX", "CSV", "ODS" -> "#C8E6C9"
        "PPT", "PPTX", "ODP" -> "#FFE0B2"
        "ZIP", "RAR", "7Z" -> "#FFF9C4"
        else -> "#E0E0E0"
    }

internal fun MainActivity.glyphFor(e: Entry): String =
    when (e.kind) {
        0 -> "🖼"
        1 -> "🎬"
        2 -> "🎵"
        3 -> "📄"
        4 -> "🤖"
        else -> "📁"
    }
