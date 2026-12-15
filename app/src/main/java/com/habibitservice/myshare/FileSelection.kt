package com.habibitservice.myshare

import android.content.Intent

import android.content.ContentUris
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

// "1:23" / "1:02:03" for video and audio durations.
internal fun durationText(ms: Long): String {
    if (ms <= 0) return ""

    val totalSec = ms / 1000
    val sec = totalSec % 60
    val min = (totalSec / 60) % 60
    val hour = totalSec / 3600

    return if (hour > 0) {
        "%d:%02d:%02d".format(hour, min, sec)
    } else {
        "%d:%02d".format(min, sec)
    }
}

// Works out which folder a MediaStore row belongs to.
// Android 10+: RELATIVE_PATH (e.g. "DCIM/Camera/").
// Older Android: the parent folder of the DATA path.
// Returns (grouping key, display name).
internal fun folderOf(
    relativePath: String?,
    bucketName: String?,
    dataPath: String?
): Pair<String, String> {
    val rel = relativePath?.trim('/')?.trim()

    if (!rel.isNullOrEmpty()) {
        return rel to rel.substringAfterLast('/')
    }

    if (Build.VERSION.SDK_INT < 29 && !dataPath.isNullOrEmpty()) {
        val parent = File(dataPath).parent

        if (!parent.isNullOrEmpty() && parent != "/") {
            return parent to File(parent).name.ifEmpty { parent }
        }
    }

    val bucket = bucketName?.trim()

    if (!bucket.isNullOrEmpty() && bucket != "0") {
        return "bucket:$bucket" to bucket
    }

    return "root" to "Internal storage"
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

    val columns = mutableListOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED
    )

    if (kind == 1 || kind == 2) {
        columns += MediaStore.MediaColumns.DURATION
    }

    if (kind == 2) {
        columns += MediaStore.Audio.Media.ALBUM_ID
        columns += MediaStore.Audio.Media.TITLE
        columns += MediaStore.Audio.Media.ARTIST
    }

    // Folder columns only exist on Android 10 and above;
    // older versions fall back to the DATA path.
    if (Build.VERSION.SDK_INT >= 29) {
        columns += MediaStore.MediaColumns.RELATIVE_PATH
        columns += MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
    } else {
        @Suppress("DEPRECATION")
        columns += MediaStore.MediaColumns.DATA
    }

    contentResolver.query(
        collection,
        columns.toTypedArray(),
        null,
        null,
        MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
    )?.use { c ->

        val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
        val durIdx = c.getColumnIndex(MediaStore.MediaColumns.DURATION)
        val albumIdx = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
        val titleIdx = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
        val artistIdx = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
        val relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
        val bucketIdx = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

        @Suppress("DEPRECATION")
        val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)

        while (c.moveToNext()) {
            val name = c.getString(nameIdx)
            val size = c.getLong(sizeIdx)
            val modified = c.getLong(dateIdx) * 1000

            if (name != null && size > 0) {
                val id = c.getLong(idIdx)
                val uri = ContentUris.withAppendedId(collection, id)
                val duration = if (durIdx >= 0) c.getLong(durIdx) else 0L

                val folder = folderOf(
                    if (relIdx >= 0) c.getString(relIdx) else null,
                    if (bucketIdx >= 0) c.getString(bucketIdx) else null,
                    if (dataIdx >= 0) c.getString(dataIdx) else null
                )

                val title = if (titleIdx >= 0) {
                    c.getString(titleIdx)?.trim() ?: ""
                } else {
                    ""
                }

                val artist = if (artistIdx >= 0) {
                    c.getString(artistIdx)?.trim() ?: ""
                } else {
                    ""
                }

                val subtitle = if (kind == 2) {
                    val parts = mutableListOf<String>()

                    if (artist.isNotEmpty() &&
                        !artist.equals("<unknown>", ignoreCase = true)
                    ) {
                        parts += artist
                    }

                    if (duration > 0) parts += durationText(duration)
                    parts += sizeText(size)
                    parts.joinToString(" • ")
                } else {
                    subtitleOf(size, modified)
                }

                out += Entry(
                    Item(uri, safeName(name), size, modified),
                    subtitle,
                    kind,
                    id,
                    null,
                    duration,
                    folder.first,
                    folder.second,
                    title,
                    if (albumIdx >= 0) c.getLong(albumIdx) else -1L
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

    val columns = mutableListOf(
        MediaStore.MediaColumns._ID,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.DATA
    )

    if (Build.VERSION.SDK_INT >= 29) {
        columns += MediaStore.MediaColumns.RELATIVE_PATH
    }

    val kind = if (docs) 3 else 5

    contentResolver.query(
        collection,
        columns.toTypedArray(),
        where,
        args,
        MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
    )?.use { c ->

        val idIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
        val dateIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
        val dataIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
        val relIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)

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
                }
                // Otherwise keep the MediaStore content URI:
                // no all-files access is requested (Play policy).
            }

            if (ok && name != null) {
                val folder = folderOf(
                    if (relIdx >= 0) c.getString(relIdx) else null,
                    null,
                    path
                )

                out += Entry(
                    Item(uri, safeName(name), size, modified),
                    subtitleOf(size, modified),
                    kind,
                    -1L,
                    null,
                    0L,
                    folder.first,
                    folder.second
                )
            }
        }
    }

    return out
}

internal fun MainActivity.queryApps(): List<Entry> {
    val pm = packageManager
    val out = ArrayList<Entry>()
    val seen = HashSet<String>()

    // Only launchable apps (declared in <queries>); this avoids
    // the Play-restricted QUERY_ALL_PACKAGES permission.
    val launcher = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)

    @Suppress("DEPRECATION")
    val resolved = pm.queryIntentActivities(launcher, 0)

    for (ri in resolved) {
        val info = ri.activityInfo.applicationInfo
        if (!seen.add(info.packageName)) continue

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
            subtitle += " • ⚠ Split app"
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

// All folders that hold photos, videos, audio or documents,
// grouped from the same MediaStore queries the categories use,
// so selection keys match across views. A source whose
// permission was denied is skipped instead of failing all.
internal fun MainActivity.loadFolders(): List<FolderInfo> {
    val all = ArrayList<Entry>()

    val sources: List<() -> List<Entry>> = listOf(
        { queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 0) },
        { queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 1) },
        { queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 2) },
        { queryFiles(true) }
    )

    for (source in sources) {
        try {
            all += source()
        } catch (_: Exception) {
        }
    }

    val grouped = LinkedHashMap<String, MutableList<Entry>>()

    for (e in all) {
        if (e.folderKey.isEmpty()) continue
        grouped.getOrPut(e.folderKey) { ArrayList() } += e
    }

    val folders = grouped.map { (key, entries) ->
        val sorted = entries.sortedByDescending { it.item.modified }
        val cover = sorted.firstOrNull { it.kind == 0 || it.kind == 1 }
            ?: sorted.firstOrNull { it.kind == 2 }
            ?: sorted.firstOrNull()

        // Show only the last two path segments ("DCIM/Camera"):
        // full paths like Android/media/com.whatsapp/... are noise.
        val segments = key.split('/').filter { it.isNotEmpty() }

        FolderInfo(
            key = key,
            name = sorted.first().folderName.ifEmpty { key },
            pathLabel = if (segments.size >= 2) {
                segments.takeLast(2).joinToString("/")
            } else {
                ""
            },
            entries = sorted,
            cover = cover,
            totalSize = sorted.sumOf { maxOf(it.item.size, 0L) }
        )
    }

    return folders.sortedBy { it.name.lowercase() }
}

// Decodes an image stream downsampled to about reqPx on the
// long side, so a huge album cover cannot exhaust memory.
internal fun MainActivity.decodeSampled(uri: Uri, reqPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }

    contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    } ?: return null

    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1

    while (bounds.outWidth / (sample * 2) >= reqPx &&
        bounds.outHeight / (sample * 2) >= reqPx
    ) {
        sample *= 2
    }

    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
    }

    return contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, options)
    }
}

internal fun MainActivity.albumArt(e: Entry): Bitmap? {
    if (e.albumId <= 0) return null

    val artUri = ContentUris.withAppendedId(
        Uri.parse("content://media/external/audio/albumart"),
        e.albumId
    )

    return try {
        if (Build.VERSION.SDK_INT >= 29) {
            contentResolver.loadThumbnail(artUri, Size(384, 384), null)
        } else {
            decodeSampled(artUri, 384)
        }
    } catch (_: Exception) {
        try {
            decodeSampled(artUri, 384)
        } catch (_: Exception) {
            null
        }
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
            // Real thumbnail for photos/videos; album art for audio.
            bmp = try {
                contentResolver.loadThumbnail(
                    e.item.uri,
                    Size(384, 384),
                    null
                )
            } catch (_: Exception) {
                null
            }

            if (bmp == null && e.kind == 2) {
                bmp = albumArt(e)
            }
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
        } else if (e.kind == 2) {
            bmp = albumArt(e)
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
        "PDF" -> "#FFE0D6"
        "DOC", "DOCX", "TXT", "RTF", "ODT" -> "#FFF0EA"
        "XLS", "XLSX", "CSV", "ODS" -> "#FFE7DE"
        "PPT", "PPTX", "ODP" -> "#FFF0EA"
        "ZIP", "RAR", "7Z" -> "#FFE7DE"
        else -> "#FFE7DE"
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
