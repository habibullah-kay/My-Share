package com.habibitservice.myshare

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast

// Uri list of files shared from other apps (Gallery, file managers, etc.)
@Suppress("DEPRECATION")
internal fun sharedUris(shared: Intent): List<Uri> {
    val list = ArrayList<Uri>()

    when (shared.action) {

        Intent.ACTION_SEND -> {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                shared.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                shared.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            }

            if (uri != null) list.add(uri)
        }

        Intent.ACTION_SEND_MULTIPLE -> {
            val many: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= 33) {
                shared.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                shared.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            }

            if (many != null) list.addAll(many)
        }
    }

    // Some apps only provide ClipData
    if (list.isEmpty()) {
        val clip = shared.clipData

        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                val uri = clip.getItemAt(i).uri
                if (uri != null) list.add(uri)
            }
        }
    }

    return list
}

internal fun MainActivity.handleShareIntent(shared: Intent?) {
    if (shared == null) return

    val action = shared.action

    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
        return
    }

    val uris = sharedUris(shared)

    // Avoid processing the same intent twice
    intent = Intent(Intent.ACTION_MAIN)

    if (uris.isEmpty()) {
        Toast.makeText(
            this,
            "Only files can be shared, not text",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    if (sendingNow || receivingNow || sendingId != null) {
        Toast.makeText(
            this,
            "Share again after the current transfer finishes",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    picked.clear()

    for (uri in uris) {
        picked[uri.toString()] = Item(
            uri,
            fileName(uri),
            fileSize(uri),
            fileModified(uri)
        )
    }

    Toast.makeText(
        this,
        "${picked.size} files selected for sending",
        Toast.LENGTH_SHORT
    ).show()

    startSending()
}
