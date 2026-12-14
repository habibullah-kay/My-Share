package com.habibitservice.myshare

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast

// অন্য অ্যাপ (Gallery, ফাইল ম্যানেজার ইত্যাদি) থেকে Share করা ফাইলের Uri তালিকা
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

    // কিছু অ্যাপ শুধু ClipData দেয়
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

    // একই ইনটেন্ট দ্বিতীয়বার প্রক্রিয়া না করার জন্য
    intent = Intent(Intent.ACTION_MAIN)

    if (uris.isEmpty()) {
        Toast.makeText(
            this,
            "শুধু ফাইল শেয়ার করা যায়, টেক্সট নয়",
            Toast.LENGTH_LONG
        ).show()
        return
    }

    if (sendingNow || receivingNow || sendingId != null) {
        Toast.makeText(
            this,
            "চলমান ট্রান্সফার শেষ হলে আবার শেয়ার করুন",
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
        "${picked.size} টি ফাইল পাঠানোর জন্য নেওয়া হয়েছে",
        Toast.LENGTH_SHORT
    ).show()

    startSending()
}
