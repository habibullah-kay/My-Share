package com.habibitservice.myshare

import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size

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
            contentResolver.loadThumbnail(artUri, Size(192, 192), null)
        } else {
            decodeSampled(artUri, 192)
        }
    } catch (_: Exception) {
        try {
            decodeSampled(artUri, 192)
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
                    Size(192, 192),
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

internal fun iconFor(e: Entry): AppIcon = entryIcon(e.kind)
