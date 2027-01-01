package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

internal fun MainActivity.filesPathLabel(): String {
    val dir = FilesState.dir ?: return "Internal storage"
    val root = filesRoot().absolutePath
    val rel = dir.absolutePath.removePrefix(root).trim('/')
    return if (rel.isEmpty()) "Internal storage" else rel
}

internal fun MainActivity.mediaCount(collection: Uri): Int =
    try {
        contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            null, null, null
        )?.use { it.count } ?: 0
    } catch (_: Exception) {
        0
    }

internal fun MainActivity.listFolderRows(dir: File): List<FRow> {
    val children = dir.listFiles()?.toList() ?: return emptyList()
    val showHidden = showHiddenFiles()
    val visible = children.filter {
        showHidden || !it.name.startsWith(".")
    }
    val sorted = visible.sortedWith(
        compareByDescending<File> { it.isDirectory }
            .thenBy { it.name.lowercase() }
    )
    return sorted.take(400).map { f ->
        if (f.isDirectory) {
            val count = try {
                f.listFiles()?.count {
                    showHidden || !it.name.startsWith(".")
                } ?: 0
            } catch (_: Exception) {
                0
            }
            FRow(
                f.name, "$count items", AppIcon.FOLDER, true,
                file = f, modified = f.lastModified()
            )
        } else {
            FRow(
                f.name,
                "${sizeText(f.length())} • ${kindLabel(f.name)}",
                fileIcon(f.name), false,
                file = f, size = f.length(),
                modified = f.lastModified()
            )
        }
    }
}

internal fun kindLabel(name: String): String = when {
    isAudioName(name) -> "Audio"
    isVideoName(name) -> "Video"
    name.substringAfterLast('.', "").lowercase() in
        setOf("jpg", "jpeg", "png", "gif", "webp", "heic") -> "Photo"
    else -> "File"
}


// Audio (left) / Video (right) icon-only row at the very top.
// Selection state (user decision 2026-12-16): shown by CORAL
// COLOUR only — selected icon tinted dark coral #C85035, no
// underline, no dimming; unselected icon dark brown #351A12
// at full opacity. On Files neither is selected.
internal fun MainActivity.mediaTopIcons(selected: String?): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(20), dp(20), dp(20), dp(2))
    }
    fun cell(iconRes: Int, label: String, key: String, action: () -> Unit): View {
        val on = selected == key
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = label
            setPadding(dp(10), dp(8), dp(10), dp(6))
            setOnClickListener { action() }
        }
        cell.addView(ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(
                Color.parseColor(if (on) "#C85035" else "#351A12")
            )
        }, LinearLayout.LayoutParams(dp(52), dp(52)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        return cell
    }
    row.addView(
        cell(R.drawable.ic_audio_note, "Audio", "audio") { showAudioList() },
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            rightMargin = dp(7)
        }
    )
    row.addView(
        cell(R.drawable.ic_video_clapper, "Video", "video") { showVideoList() },
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = dp(7)
        }
    )
    return row
}

// MediaStore-visible recent files (fallback without access).
internal fun MainActivity.listFallbackRows(): List<FRow> {
    val out = mutableListOf<FRow>()
    for (kind in listOf(2, 1, 0)) {
        try {
            for (e in loadCategory(kind).take(60)) {
                out += FRow(
                    e.item.name,
                    "${sizeText(e.item.size)} • ${kindLabel(e.item.name)}",
                    fileIcon(e.item.name), false,
                    uri = e.item.uri, size = e.item.size,
                    modified = e.item.modified
                )
            }
        } catch (_: Exception) {
        }
    }
    return out.sortedByDescending { it.modified }.take(150)
}

// SAF chosen-folder listing (fallback).
internal fun MainActivity.listSafRows(): List<FRow> {
    val (docUri, _) = FilesState.safStack.lastOrNull()
        ?: return emptyList()
    val treeUri = prefs.getString("filesTree", null)
        ?.let { Uri.parse(it) } ?: return emptyList()
    val childrenUri = DocumentsContract
        .buildChildDocumentsUriUsingTree(
            treeUri, DocumentsContract.getDocumentId(docUri)
        )
    val out = mutableListOf<FRow>()
    contentResolver.query(
        childrenUri,
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        ),
        null, null, null
    )?.use { c ->
        while (c.moveToNext()) {
            val id = c.getString(0) ?: continue
            val name = c.getString(1) ?: continue
            val mime = c.getString(2) ?: ""
            val size = if (c.isNull(3)) 0L else c.getLong(3)
            val modified = if (c.isNull(4)) 0L else c.getLong(4)
            val childUri = DocumentsContract
                .buildDocumentUriUsingTree(treeUri, id)
            val isDir = mime ==
                DocumentsContract.Document.MIME_TYPE_DIR
            out += FRow(
                name,
                if (isDir) "Folder"
                else "${sizeText(size)} • ${kindLabel(name)}",
                if (isDir) AppIcon.FOLDER else fileIcon(name),
                isDir, uri = childUri, size = size,
                modified = modified
            )
        }
    }
    return out.sortedWith(
        compareByDescending<FRow> { it.isDir }
            .thenBy { it.name.lowercase() }
    ).take(400)
}

internal fun MainActivity.openFilesRow(row: FRow, refresh: () -> Unit) {
    when {
        row.isDir && row.file != null -> {
            FilesState.dir = row.file
            showFiles()
        }
        row.isDir && row.uri != null -> {
            FilesState.safStack.add(row.uri to row.name)
            showFiles()
        }
        isAudioName(row.name) -> playAudioItem(row.toItem())
        isVideoName(row.name) -> playVideoItem(row.toItem())
        else -> toggleFilesRow(row, refresh)
    }
}

internal fun MainActivity.toggleFilesRow(
    row: FRow,
    refresh: () -> Unit
) {
    if (row.isDir) {
        val dir = row.file
        if (dir == null) {
            Toast.makeText(
                this,
                "Open the folder and choose files inside",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val prefix = dir.absolutePath + "/"
        val already = FilesState.selection.keys
            .any { it.startsWith(prefix) }
        if (already) {
            FilesState.selection.keys
                .filter { it.startsWith(prefix) }
                .forEach { FilesState.selection.remove(it) }
            refresh()
        } else {
            pool.execute {
                val found = mutableListOf<Item>()
                collectFiles(dir, found, 1000, showHiddenFiles())
                runOnUiThread {
                    for (item in found) {
                        FilesState.selection[
                            item.uri.path ?: item.name
                        ] = item
                    }
                    refresh()
                }
            }
        }
        return
    }
    if (FilesState.selection.containsKey(row.key)) {
        FilesState.selection.remove(row.key)
    } else {
        FilesState.selection[row.key] = row.toItem()
    }
    refresh()
}

internal fun collectFiles(
    dir: File, out: MutableList<Item>, cap: Int,
    showHidden: Boolean = false
) {
    if (out.size >= cap) return
    val children = try {
        dir.listFiles() ?: return
    } catch (_: Exception) {
        return
    }
    for (f in children) {
        if (out.size >= cap) return
        if (!showHidden && f.name.startsWith(".")) continue
        if (f.isDirectory) {
            collectFiles(f, out, cap, showHidden)
        } else if (f.length() > 0) {
            out += Item(
                Uri.fromFile(f), f.name, f.length(), f.lastModified()
            )
        }
    }
}

internal fun MainActivity.sendFilesSelection() {
    if (FilesState.selection.isEmpty()) return
    picked.clear()
    for ((key, item) in FilesState.selection) {
        picked[item.uri.toString()] = item
    }
    startSending()
}

// Back inside Files: up one folder, or out to Home.
internal fun MainActivity.filesBack(): Boolean {
    if (FilesState.safMode && FilesState.safStack.size > 1) {
        FilesState.safStack.removeAt(FilesState.safStack.lastIndex)
        showFiles()
        return true
    }
    val dir = FilesState.dir
    val root = filesRoot()
    if (hasAllFilesAccess() && dir != null &&
        dir.absolutePath != root.absolutePath
    ) {
        val parent = dir.parentFile
        if (parent != null &&
            parent.absolutePath.startsWith(root.absolutePath)
        ) {
            FilesState.dir = parent
            showFiles()
            return true
        }
    }
    return false
}

internal fun MainActivity.explainAllFilesAccess() {
    if (hasAllFilesAccess()) return
    AlertDialog.Builder(this)
        .setTitle("Allow file access")
        .setMessage(
            "To browse every folder like a file manager, " +
                "My Share needs permission to see all files " +
                "on this phone.\n\n" +
                "On the next screen, turn on " +
                "\"Allow access to manage all files\" " +
                "for My Share, then come back.\n\n" +
                "If you skip this, Files will still show " +
                "your photos, videos and audio."
        )
        .setPositiveButton("Allow") { _, _ ->
            openAllFilesSettings()
        }
        .setNegativeButton("Not now", null)
        .show()
}

internal fun MainActivity.openAllFilesSettings() {
    FilesState.awaitingAccess = true
    if (Build.VERSION.SDK_INT >= 30) {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        } catch (_: Exception) {
        }
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            )
            return
        } catch (_: Exception) {
        }
    }
    // Android 10 and below: normal storage permission.
    requestPermissions(
        arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),
        MEDIA_LIST_REQUEST
    )
}

internal fun MainActivity.filesOnResume() {
    if (FilesState.awaitingAccess && hasAllFilesAccess()) {
        FilesState.awaitingAccess = false
        FilesState.safMode = false
        if (screen == "files") showFiles()
    }
}

internal fun MainActivity.pickFilesFolder() {
    try {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),
            FILES_TREE_REQUEST
        )
    } catch (_: Exception) {
        Toast.makeText(
            this, "Folder picker is not available",
            Toast.LENGTH_SHORT
        ).show()
    }
}

internal fun MainActivity.onFilesTreePicked(data: Intent?) {
    val uri = data?.data ?: return
    try {
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    } catch (_: Exception) {
    }
    prefs.edit().putString("filesTree", uri.toString()).apply()
    val docUri = DocumentsContract.buildDocumentUriUsingTree(
        uri, DocumentsContract.getTreeDocumentId(uri)
    )
    FilesState.safMode = true
    FilesState.safStack.clear()
    FilesState.safStack.add(docUri to "Chosen folder")
    if (screen == "files") showFiles()
}

// History row tap: audio/video opens its player when the file
// is still on the phone; anything else opens full history
// (from home) or says plainly that the file is gone.
internal fun MainActivity.openHistoryRecord(record: TransferRecord) {
    val audio = isAudioName(record.name)
    val video = isVideoName(record.name)
    if (!audio && !video) {
        if (screen == "home") showHistory()
        return
    }
    pool.execute {
        var found: Item? = null
        // Received files land in Download/My Share by default.
        try {
            val f = File(
                File(
                    Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS
                    ), folderName
                ), record.name
            )
            if (f.exists() && f.length() > 0) {
                found = Item(
                    Uri.fromFile(f), record.name,
                    f.length(), f.lastModified()
                )
            }
        } catch (_: Exception) {
        }
        if (found == null) {
            try {
                val kind = if (audio) 2 else 1
                found = loadCategory(kind)
                    .firstOrNull { it.item.name == record.name }
                    ?.item
            } catch (_: Exception) {
            }
        }
        val item = found
        runOnUiThread {
            if (item == null) {
                Toast.makeText(
                    this,
                    "This file is not on the phone anymore",
                    Toast.LENGTH_LONG
                ).show()
            } else if (audio) {
                playAudioItem(item)
            } else {
                VideoState.from = "history"
                showVideoPlayer(item)
            }
        }
    }
}
