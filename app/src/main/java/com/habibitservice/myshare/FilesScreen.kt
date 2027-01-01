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

// ---------- File manager (v1.1.0, phone) ----------
//
// Confirmed mockup mockup-files-audio-video-top-v1.png: Audio
// tile top-left, Video tile top-right, storage bar, folder/file
// rows with checkbox select, "Send selected (N)" above the
// bottom bar. Full browsing needs All-files access; without it
// the screen still works with MediaStore-visible files and a
// folder the user picks (SAF), with a plain note. No error
// codes anywhere.

internal const val FILES_TREE_REQUEST = 43
internal const val MEDIA_LIST_REQUEST = 44

internal object FilesState {
    var dir: File? = null
    val selection = LinkedHashMap<String, Item>()
    var awaitingAccess = false
    // SAF fallback navigation: (document uri, display name)
    val safStack = mutableListOf<Pair<Uri, String>>()
    var safMode = false
}

internal class FRow(
    val name: String,
    val sub: String,
    val icon: AppIcon,
    val isDir: Boolean,
    val file: File? = null,
    val uri: Uri? = null,
    val size: Long = 0L,
    val modified: Long = 0L
) {
    val key: String get() = file?.absolutePath ?: uri.toString()
    fun toItem(): Item =
        Item(uri ?: Uri.fromFile(file), name, size, modified)
}

internal fun MainActivity.hasAllFilesAccess(): Boolean =
    if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        checkSelfPermission(
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

internal fun MainActivity.filesRoot(): File =
    Environment.getExternalStorageDirectory()
        ?: File("/storage/emulated/0")

internal fun isAudioName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in
        setOf("mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "amr")

internal fun isVideoName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in
        setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "m4v")

internal fun MainActivity.showFiles() {
    clearRefs()
    val full = hasAllFilesAccess()
    if (FilesState.dir == null) FilesState.dir = filesRoot()
    if (!full && !FilesState.safMode) {
        // Stay in fallback until access is granted or a folder
        // is picked; the note row explains both choices.
    }

    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = gradient("#FFC0AC", "#FFF3EE", 0)
    }

    val header = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(14), dp(20), dp(2))
    }
    header.addView(tv("Files", 28f, "#351A12", true))
    val pathLabel = tv(
        when {
            full -> filesPathLabel()
            FilesState.safMode ->
                FilesState.safStack.lastOrNull()?.second
                    ?: "Chosen folder"
            else -> "Internal storage"
        },
        13f, "#6B3A2C", true
    )
    header.addView(pathLabel)

    val tiles = mediaTopIcons(null)

    // Storage usage bar.
    val storageBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = solid("#FFFFFF", 16)
        setPadding(dp(15), dp(12), dp(15), dp(12))
    }
    val storageText = tv("Storage…", 14f, "#351A12", true)
    storageBox.addView(storageText)
    val barBg = LinearLayout(this).apply {
        background = solid("#FFE0D6", 99)
    }
    val barFill = View(this).apply {
        background = solid("#C85035", 99)
    }
    barBg.addView(barFill, LinearLayout.LayoutParams(0, dp(8), 0f))
    storageBox.addView(
        barBg,
        LinearLayout.LayoutParams(-1, dp(8)).apply {
            topMargin = dp(8)
        }
    )
    val storageWrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(12), dp(20), dp(4))
        addView(storageBox, LinearLayout.LayoutParams(-1, -2))
    }

    // Fallback note (no All-files access yet).
    val noteBox = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = solid("#FFF1E8", 16, "#FFD9CC", 1)
        setPadding(dp(15), dp(12), dp(15), dp(12))
        visibility = if (full) View.GONE else View.VISIBLE
    }
    noteBox.addView(
        tv(
            "Showing photos, videos and audio only. " +
                "Allow all-files access to browse every folder, " +
                "or choose a folder yourself.",
            13f, "#6B3A2C"
        )
    )
    val noteButtons = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(10), 0, 0)
    }
    noteButtons.addView(
        tv("Allow access", 14f, "#FFFFFF", true).apply {
            gravity = Gravity.CENTER
            background = solid("#C85035", 14)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            setOnClickListener { explainAllFilesAccess() }
        },
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            rightMargin = dp(6)
        }
    )
    noteButtons.addView(
        tv("Choose folder", 14f, "#C85035", true).apply {
            gravity = Gravity.CENTER
            background = solid("#FFFFFF", 14, "#FFD9CC", 1)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isClickable = true
            setOnClickListener { pickFilesFolder() }
        },
        LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = dp(6)
        }
    )
    noteBox.addView(noteButtons)
    val noteWrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(8), dp(20), dp(4))
        addView(noteBox, LinearLayout.LayoutParams(-1, -2))
    }

    val list = ListView(this).apply {
        divider = android.graphics.drawable.ColorDrawable(
            android.graphics.Color.TRANSPARENT
        )
        dividerHeight = dp(9)
        setPadding(dp(20), dp(8), dp(20), dp(12))
        clipToPadding = false
    }

    val sendBar = tv("", 17f, "#FFFFFF", true).apply {
        gravity = Gravity.CENTER
        background = solid("#C85035", 18)
        setPadding(dp(16), dp(15), dp(16), dp(15))
        elevation = dp(5).toFloat()
        isClickable = true
        visibility = View.GONE
        setOnClickListener { sendFilesSelection() }
    }
    val sendWrap = LinearLayout(this).apply {
        setPadding(dp(20), dp(6), dp(20), dp(10))
        addView(sendBar, LinearLayout.LayoutParams(-1, -2))
    }

    fun refreshSendBar() {
        val n = FilesState.selection.size
        sendBar.text = "Send selected ($n)"
        sendWrap.visibility = if (n > 0) View.VISIBLE else View.GONE
    }

    var rows: List<FRow> = emptyList()
    val activity = this
    val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long =
            position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup
        ): View {
            val row = rows[position]
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = solid("#FFFFFF", 16)
                elevation = dp(1).toFloat()
                setPadding(dp(13), dp(11), dp(13), dp(11))
                layoutParams = android.widget.AbsListView
                    .LayoutParams(-1, -2)
            }
            val icon = appIconView(
                activity, row.icon, 44, ICON_CORAL_DARK, insetDp = 3
            )
            card.addView(icon, LinearLayout.LayoutParams(dp(44), dp(44)))

            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(13), 0, dp(8), 0)
            }
            texts.addView(
                tv(row.name, 15f, "#351A12", true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils
                        .TruncateAt.MIDDLE
                }
            )
            texts.addView(tv(row.sub, 12f, "#7A625B", true))
            card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

            val selected = if (row.isDir) {
                row.file != null &&
                    FilesState.selection.keys.any {
                        it.startsWith(row.file.absolutePath + "/")
                    }
            } else {
                FilesState.selection.containsKey(row.key)
            }
            val check = appIconView(
                activity, AppIcon.CHECK, 26,
                if (selected) "#FFFFFF" else "#00FFFFFF", insetDp = 5
            ).apply {
                background = if (selected) solid("#C85035", 8)
                else solid("#FFFFFF", 8, "#FFB199", 2)
                isClickable = true
                setOnClickListener {
                    toggleFilesRow(row) {
                        notifyDataSetChanged()
                        refreshSendBar()
                    }
                }
            }
            // Bigger touch target around the small checkbox.
            val checkWrap = LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(dp(8), dp(8), dp(4), dp(8))
                setOnClickListener { check.performClick() }
                addView(check, LinearLayout.LayoutParams(dp(26), dp(26)))
            }
            card.addView(checkWrap)

            card.isClickable = true
            card.setOnClickListener {
                openFilesRow(row) {
                    notifyDataSetChanged()
                    refreshSendBar()
                }
            }
            card.setOnLongClickListener {
                toggleFilesRow(row) {
                    notifyDataSetChanged()
                    refreshSendBar()
                }
                true
            }
            return card
        }
    }
    list.adapter = adapter
    refreshSendBar()

    // Audio/Video tiles at the very top, above the heading
    // (user correction, mockup-files-audio-video-top-v2.png).
    root.addView(tiles)
    root.addView(header)
    root.addView(storageWrap)
    root.addView(noteWrap)
    root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    root.addView(sendWrap)
    root.addView(miniPlayerBar())

    setScreen("files", withBottomBar(root, "files"))
    applyStatus()

    // Load rows, counts and storage off the UI thread.
    pool.execute {
        val loaded = try {
            when {
                full -> listFolderRows(FilesState.dir ?: filesRoot())
                FilesState.safMode -> listSafRows()
                else -> listFallbackRows()
            }
        } catch (_: Exception) {
            emptyList()
        }
        var usedText = ""
        var usedFrac = 0f
        try {
            val stat = StatFs(filesRoot().absolutePath)
            val total = stat.totalBytes
            val free = stat.availableBytes
            val used = (total - free).coerceAtLeast(0)
            usedText = "${sizeText(used)} of ${sizeText(total)} used"
            usedFrac = if (total > 0) used.toFloat() / total else 0f
        } catch (_: Exception) {
        }
        runOnUiThread {
            if (screen != "files") return@runOnUiThread
            rows = loaded
            adapter.notifyDataSetChanged()
            if (usedText.isNotEmpty()) {
                storageText.text = usedText
                val p = barFill.layoutParams as LinearLayout.LayoutParams
                p.weight = usedFrac.coerceIn(0.02f, 1f)
                barFill.layoutParams = p
                val spacer = View(this)
                if (barBg.childCount == 1) {
                    barBg.addView(
                        spacer,
                        LinearLayout.LayoutParams(
                            0, dp(8), (1f - usedFrac).coerceAtLeast(0f)
                        )
                    )
                }
            }
            if (rows.isEmpty()) {
                Toast.makeText(
                    this, "Nothing here yet", Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // First visit without access: explain plainly, once.
    if (!full && !prefs.getBoolean("filesExplainShown", false)) {
        prefs.edit().putBoolean("filesExplainShown", true).apply()
        host.postDelayed({
            if (screen == "files") explainAllFilesAccess()
        }, 450)
    }
}
