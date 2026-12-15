package com.habibitservice.myshare

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView

// ---------- System file picker (no button on screen now) ----------

@Suppress("DEPRECATION")
internal fun MainActivity.pickFile() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

    startActivityForResult(intent, 2)
}

// ---------- In-app file selection ----------

internal fun MainActivity.openSelect() {
    val need = mediaPermissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

    if (need.isEmpty()) {
        buildSelect()
    } else {
        requestPermissions(need.toTypedArray(), 3)
    }
}

private fun View.setBackgroundKeepingPadding(res: Int) {
    val l = paddingLeft
    val t = paddingTop
    val r = paddingRight
    val b = paddingBottom

    setBackgroundResource(res)
    setPadding(l, t, r, b)
}

// Rounds a view's corners (thumbnail tiles) by clipping to a
// round-rect outline.
internal fun MainActivity.roundClip(view: View, radiusDp: Int) {
    val radius = dp(radiusDp).toFloat()

    view.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(v: View, outline: Outline) {
            outline.setRoundRect(0, 0, v.width, v.height, radius)
        }
    }
    view.clipToOutline = true
}

// Loads the real thumbnail for an entry into an ImageView:
// cache first, otherwise on the pool thread with a tag check
// so a recycled cell never shows another file's picture.
// The placeholder glyph stays visible until the bitmap lands
// (or forever, for videos, as the play mark).
internal fun MainActivity.bindThumb(
    img: ImageView,
    e: Entry,
    placeholder: TextView?,
    placeholderText: String,
    keepPlaceholder: Boolean = false
) {
    val key = e.item.uri.toString()

    img.tag = key
    img.animate().cancel()
    img.alpha = 1f

    val cached = thumbs.get(key)

    if (cached != null) {
        img.setImageBitmap(cached)
        placeholder?.visibility =
            if (keepPlaceholder) View.VISIBLE else View.GONE
        return
    }

    img.setImageDrawable(null)
    placeholder?.let {
        it.visibility = View.VISIBLE
        it.text = placeholderText
    }

    pool.execute {
        // Cell already recycled for another file: skip the work.
        if (img.tag != key) return@execute

        val bitmap = loadThumb(e) ?: return@execute

        runOnUiThread {
            if (img.tag == key) {
                img.alpha = 0f
                img.setImageBitmap(bitmap)
                img.animate().alpha(1f).setDuration(180).start()

                if (!keepPlaceholder) {
                    placeholder?.visibility = View.GONE
                }
            }
        }
    }
}

private fun bindCheck(check: TextView, selected: Boolean) {
    check.text = if (selected) "✓" else ""
    check.setBackgroundResource(
        if (selected) {
            R.drawable.bg_check_circle_on
        } else {
            R.drawable.bg_check_circle_off
        }
    )
}

internal fun MainActivity.bindFileRow(row: View, e: Entry, selected: Boolean) {
    val ext = e.item.name.substringAfterLast('.', "").uppercase()

    val img = row.findViewById<ImageView>(R.id.imgFileThumbnail)
    val icon = row.findViewById<TextView>(R.id.txtFileIcon)
    val badge = row.findViewById<TextView>(R.id.txtFileBadge)
    val nameView = row.findViewById<TextView>(R.id.txtFileName)
    val detailView = row.findViewById<TextView>(R.id.txtFileDetails)
    val check = row.findViewById<TextView>(R.id.checkFileSelected)

    nameView.text = if (e.kind == 2 && e.title.isNotEmpty()) {
        e.title
    } else {
        e.item.name
    }

    detailView.text = if (e.kind == 4 || ext.isEmpty()) {
        e.subtitle
    } else {
        "$ext • ${e.subtitle}"
    }

    bindCheck(check, selected)

    // Reset every recycled property before binding this entry.
    img.setPadding(0, 0, 0, 0)
    img.scaleType = ImageView.ScaleType.CENTER_CROP
    img.setBackgroundResource(R.drawable.bg_icon_container)
    roundClip(img, 16)

    icon.background = null
    icon.setTextColor(Color.parseColor("#C85035"))
    icon.textSize = 24f
    icon.setTypeface(icon.typeface, Typeface.NORMAL)
    icon.visibility = View.GONE

    badge.visibility = View.GONE

    when (e.kind) {
        0 -> bindThumb(img, e, icon, "🖼")

        1 -> {
            icon.setBackgroundResource(R.drawable.bg_play_circle)
            icon.setTextColor(Color.WHITE)
            icon.textSize = 15f
            bindThumb(img, e, icon, "▶", keepPlaceholder = true)

            if (e.durationMs > 0) {
                badge.visibility = View.VISIBLE
                badge.text = durationText(e.durationMs)
            }
        }

        2 -> {
            icon.setTextColor(Color.parseColor("#7A625B"))
            icon.textSize = 26f
            bindThumb(img, e, icon, "♪")
        }

        4 -> {
            img.tag = e.item.uri.toString()
            img.setImageDrawable(null)
            img.scaleType = ImageView.ScaleType.FIT_CENTER
            img.setPadding(dp(7), dp(7), dp(7), dp(7))

            try {
                img.setImageDrawable(
                    packageManager.getApplicationIcon(e.pkg ?: "")
                )
            } catch (_: Exception) {
                icon.visibility = View.VISIBLE
                icon.text = "🤖"
            }
        }

        3 -> {
            img.tag = e.item.uri.toString()
            img.setImageDrawable(null)
            img.background = solid(docColor(ext), 16, "#FFD8CA", 1)

            icon.visibility = View.VISIBLE
            icon.text = if (ext.isEmpty()) "📄" else ext
            icon.textSize = if (ext.length <= 3) 14f else 11f
            icon.setTypeface(icon.typeface, Typeface.BOLD)
            icon.letterSpacing = 0.08f
        }

        else -> {
            img.tag = e.item.uri.toString()
            img.setImageDrawable(null)
            icon.visibility = View.VISIBLE
            icon.text = fileGlyph(e.item.name)
        }
    }

    if (e.kind != 3) {
        icon.letterSpacing = 0f
    }
}

internal fun MainActivity.bindGridCell(cell: View, e: Entry, selected: Boolean) {
    val tile = cell.findViewById<View>(R.id.tileGrid)
    val img = cell.findViewById<ImageView>(R.id.imgGridThumb)
    val glyph = cell.findViewById<TextView>(R.id.txtGridGlyph)
    val dim = cell.findViewById<View>(R.id.viewGridDim)
    val label = cell.findViewById<TextView>(R.id.txtGridLabel)
    val check = cell.findViewById<TextView>(R.id.txtGridCheck)

    tile.setBackgroundResource(
        if (selected) R.drawable.bg_tile_selected else R.drawable.bg_tile
    )

    roundClip(img, 14)

    bindThumb(
        img,
        e,
        glyph,
        if (e.kind == 1) "🎬" else "🖼"
    )

    dim.visibility = if (selected) View.VISIBLE else View.GONE
    check.visibility = if (selected) View.VISIBLE else View.GONE

    label.text = if (e.kind == 1 && e.durationMs > 0) {
        "▶ ${durationText(e.durationMs)} • ${sizeText(e.item.size)}"
    } else {
        sizeText(e.item.size)
    }
}

internal fun MainActivity.bindFolderRow(
    row: View,
    folder: FolderInfo,
    selectedCount: Int
) {
    val img = row.findViewById<ImageView>(R.id.imgFolderCover)
    val glyph = row.findViewById<TextView>(R.id.txtFolderGlyph)
    val nameView = row.findViewById<TextView>(R.id.txtFolderName)
    val detailView = row.findViewById<TextView>(R.id.txtFolderDetails)
    val badge = row.findViewById<TextView>(R.id.txtFolderSelected)

    nameView.text = folder.name

    val parts = mutableListOf<String>()

    if (folder.pathLabel.isNotEmpty()) parts += folder.pathLabel
    parts += "${folder.entries.size} items"
    parts += sizeText(folder.totalSize)
    detailView.text = parts.joinToString(" • ")

    if (selectedCount > 0) {
        badge.visibility = View.VISIBLE
        badge.text = "$selectedCount selected"
    } else {
        badge.visibility = View.GONE
    }

    row.setBackgroundKeepingPadding(
        if (selectedCount > 0) {
            R.drawable.bg_card_selected
        } else {
            R.drawable.bg_card
        }
    )

    img.setPadding(0, 0, 0, 0)
    img.scaleType = ImageView.ScaleType.CENTER_CROP
    img.setBackgroundResource(R.drawable.bg_icon_container)
    roundClip(img, 16)
    glyph.visibility = View.GONE

    val cover = folder.cover

    if (cover != null && cover.kind in 0..2) {
        bindThumb(img, cover, glyph, "📁")
    } else {
        // No media cover (documents only): clean folder mark.
        img.tag = "folder:${folder.key}"
        img.animate().cancel()
        img.alpha = 1f
        img.scaleType = ImageView.ScaleType.CENTER_INSIDE
        img.setPadding(dp(13), dp(13), dp(13), dp(13))
        img.setImageResource(R.drawable.ic_folder)
    }
}

internal fun MainActivity.flyToSend(
    from: View,
    bmp: Bitmap?,
    glyph: String,
    target: View
) {
    val a = IntArray(2)
    val o = IntArray(2)
    val t = IntArray(2)

    from.getLocationInWindow(a)
    overlay.getLocationInWindow(o)
    target.getLocationInWindow(t)

    // Cap the flying chip: grid cells are much wider than rows.
    val size = minOf(from.width, dp(76))
    if (size <= 0) return

    val chip: View = if (bmp != null) {
        val image = ImageView(this)
        image.setImageBitmap(bmp)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.background = solid("#FFE7DE", 16)
        image.clipToOutline = true
        image.outlineProvider = ViewOutlineProvider.BACKGROUND
        image
    } else {
        val text = tv(glyph, 26f, "#C85035")
        text.gravity = Gravity.CENTER
        text.background = solid("#FFE7DE", 16)
        text
    }

    val params = FrameLayout.LayoutParams(size, size)
    params.leftMargin = a[0] - o[0] + (from.width - size) / 2
    params.topMargin = a[1] - o[1] + (from.height - size) / 2
    overlay.addView(chip, params)

    val dx = (t[0] + target.width / 2f) - (a[0] + from.width / 2f)
    val dy = (t[1] + target.height / 2f) - (a[1] + from.height / 2f)

    chip.animate()
        .translationX(dx)
        .translationY(dy)
        .scaleX(0.18f)
        .scaleY(0.18f)
        .alpha(0.7f)
        .setDuration(450)
        .setInterpolator(AccelerateDecelerateInterpolator())
        .withEndAction {
            overlay.removeView(chip)

            target.animate()
                .scaleX(1.07f)
                .scaleY(1.07f)
                .setDuration(100)
                .withEndAction {
                    target.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(100)
                        .start()
                }
                .start()
        }
        .start()
}

internal fun MainActivity.buildSelect() {
    clearRefs()

    val activity = this
    val v = inflateScreen(R.layout.activity_file_select)

    picked.clear()
    for (x in items) {
        picked[x.uri.toString()] = x
    }

    // Tabs: 0 Photos, 1 Videos, 2 Audio, 3 Documents, 4 Apps,
    // 5 Folders. Selection (picked) is one shared set across
    // every tab and every open folder.
    var tab = 0
    var generation = 0
    var loading = true
    var query = ""
    var all: List<Entry> = emptyList()
    var shown: List<Entry> = emptyList()
    var folders: List<FolderInfo> = emptyList()
    var foldersCache: List<FolderInfo>? = null
    var openFolder: FolderInfo? = null

    val catNames = arrayOf("Photos", "Videos", "Audio", "Documents", "Apps")

    // Chip order on screen: Folders first so it is never hidden
    // off the edge, then the categories.
    val chips = listOf(
        5 to v.findViewById<TextView>(R.id.catFolders),
        0 to v.findViewById<TextView>(R.id.catImages),
        1 to v.findViewById<TextView>(R.id.catVideos),
        2 to v.findViewById<TextView>(R.id.catAudio),
        3 to v.findViewById<TextView>(R.id.catDocuments),
        4 to v.findViewById<TextView>(R.id.catApps)
    )

    val list = v.findViewById<ListView>(R.id.listFiles)
    val grid = v.findViewById<GridView>(R.id.gridFiles)
    val empty = v.findViewById<View>(R.id.layoutFilesEmpty)
    val categoryTitle = v.findViewById<TextView>(R.id.txtFileCategoryTitle)
    val selectAll = v.findViewById<TextView>(R.id.btnSelectAll)
    val countText = v.findViewById<TextView>(R.id.txtSelectedCount)
    val sizeTextView = v.findViewById<TextView>(R.id.txtSelectedSize)
    val sendButton = v.findViewById<Button>(R.id.btnSendSelected)
    val search = v.findViewById<EditText>(R.id.inputFileSearch)

    fun folderListMode(): Boolean = tab == 5 && openFolder == null

    fun gridMode(): Boolean =
        !folderListMode() && all.isNotEmpty() &&
            all.all { it.kind == 0 || it.kind == 1 }

    fun selectedIn(folder: FolderInfo): Int =
        folder.entries.count { picked.containsKey(it.item.uri.toString()) }

    // List shows either folder rows or file rows; two view types
    // keep the recycling pools separate.
    val listAdapter = object : BaseAdapter() {

        override fun getCount(): Int =
            if (folderListMode()) folders.size else shown.size

        override fun getItem(position: Int): Any =
            if (folderListMode()) folders[position] else shown[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getViewTypeCount(): Int = 2

        override fun getItemViewType(position: Int): Int =
            if (folderListMode()) 1 else 0

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            if (folderListMode()) {
                val row = convertView
                    ?: activity.layoutInflater.inflate(
                        R.layout.item_folder, parent, false
                    )

                val folder = folders[position]
                activity.bindFolderRow(row, folder, selectedIn(folder))
                return row
            }

            val row = convertView
                ?: activity.layoutInflater.inflate(
                    R.layout.item_file, parent, false
                )

            val e = shown[position]
            val selected = picked.containsKey(e.item.uri.toString())
            activity.bindFileRow(row, e, selected)
            row.setBackgroundKeepingPadding(
                if (selected) R.drawable.bg_card_selected else R.drawable.bg_card
            )
            return row
        }
    }

    val gridAdapter = object : BaseAdapter() {

        override fun getCount(): Int = shown.size

        override fun getItem(position: Int): Any = shown[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val cell = convertView
                ?: activity.layoutInflater.inflate(
                    R.layout.item_file_grid, parent, false
                )

            val e = shown[position]
            val selected = picked.containsKey(e.item.uri.toString())
            activity.bindGridCell(cell, e, selected)
            return cell
        }
    }

    list.adapter = listAdapter
    grid.adapter = gridAdapter

    fun updateCount() {
        val total = picked.values.sumOf { maxOf(it.size, 0L) }

        countText.text = "${picked.size} Selected"
        sizeTextView.text = "Total: ${sizeText(total)}"

        sendButton.text =
            if (picked.isEmpty()) "Send  ➜" else "Send (${picked.size})  ➜"
        sendButton.alpha = if (picked.isEmpty()) 0.55f else 1f
    }

    fun styleChips() {
        for ((id, chip) in chips) {
            if (id == tab) {
                chip.setBackgroundKeepingPadding(R.drawable.bg_chip_selected)
                chip.setTextColor(getColor(R.color.primary_deep))
                chip.setTypeface(chip.typeface, Typeface.BOLD)
            } else {
                chip.setBackgroundKeepingPadding(R.drawable.bg_secondary_button)
                chip.setTextColor(getColor(R.color.text_primary))
                chip.setTypeface(chip.typeface, Typeface.NORMAL)
            }
        }
    }

    fun refreshSelectAll() {
        val inFolder = openFolder != null
        selectAll.visibility = if (inFolder) View.VISIBLE else View.GONE

        if (inFolder) {
            val allPicked = shown.isNotEmpty() && shown.all {
                picked.containsKey(it.item.uri.toString())
            }
            selectAll.text = if (allPicked) "Clear" else "Select all"
        }
    }

    fun applyFilter() {
        // Search applies to file views; the folder list hides it
        // instead of leaving a dead search box.
        search.visibility =
            if (folderListMode()) View.GONE else View.VISIBLE

        if (folderListMode()) {
            shown = emptyList()
            categoryTitle.text = "Folders (${folders.size})"

            val has = folders.isNotEmpty()
            list.visibility = if (has) View.VISIBLE else View.GONE
            grid.visibility = View.GONE
            empty.visibility =
                if (!has && !loading) View.VISIBLE else View.GONE
        } else {
            val q = query.trim().lowercase()

            shown = if (q.isEmpty()) {
                all
            } else {
                all.filter {
                    it.item.name.lowercase().contains(q) ||
                        it.title.lowercase().contains(q)
                }
            }

            val useGrid = gridMode()
            val has = shown.isNotEmpty()

            grid.visibility =
                if (has && useGrid) View.VISIBLE else View.GONE
            list.visibility =
                if (has && !useGrid) View.VISIBLE else View.GONE
            empty.visibility =
                if (!has && !loading) View.VISIBLE else View.GONE

            categoryTitle.text = if (openFolder != null) {
                "${openFolder!!.name} (${shown.size})"
            } else {
                "${catNames[tab]} (${shown.size})"
            }
        }

        listAdapter.notifyDataSetChanged()
        gridAdapter.notifyDataSetChanged()
        refreshSelectAll()
    }

    fun clearQuery() {
        query = ""
        if (search.text.isNotEmpty()) {
            // The watcher re-runs applyFilter with the new state.
            search.setText("")
        }
    }

    fun load() {
        generation++
        val mine = generation
        val which = tab

        if (which == 5 && openFolder != null) {
            // Already inside a folder: keep its contents.
            loading = false
            applyFilter()
            return
        }

        if (which == 5 && foldersCache != null) {
            folders = foldersCache!!
            loading = false
            applyFilter()
            return
        }

        loading = true

        if (which == 5) {
            folders = emptyList()
        } else {
            all = emptyList()
        }

        applyFilter()

        pool.execute {
            var result: List<Entry> = emptyList()
            var folderResult: List<FolderInfo> = emptyList()

            try {
                if (which == 5) {
                    folderResult = loadFolders()
                } else {
                    result = loadCategory(which)
                }
            } catch (_: Exception) {
            }

            runOnUiThread {
                if (mine == generation && screen == "select") {
                    if (which == 5) {
                        folders = folderResult
                        foldersCache = folderResult
                    } else {
                        all = result
                    }

                    loading = false
                    applyFilter()
                }
            }
        }
    }

    fun openFolderView(folder: FolderInfo) {
        openFolder = folder
        all = folder.entries
        loading = false
        clearQuery()
        applyFilter()
        list.setSelection(0)
        grid.setSelection(0)
    }

    fun closeFolderView() {
        openFolder = null
        all = emptyList()
        clearQuery()
        applyFilter()
        list.setSelection(0)
    }

    fun toggle(e: Entry, from: View, thumbId: Int) {
        val key = e.item.uri.toString()

        if (picked.containsKey(key)) {
            picked.remove(key)
        } else {
            picked[key] = e.item

            val thumb = from.findViewById<View>(thumbId)
            if (thumb != null) {
                flyToSend(thumb, thumbs.get(key), glyphFor(e), sendButton)
            }
        }

        listAdapter.notifyDataSetChanged()
        gridAdapter.notifyDataSetChanged()
        refreshSelectAll()
        updateCount()
    }

    for ((id, chip) in chips) {
        chip.setOnClickListener {
            tab = id
            openFolder = null
            styleChips()
            load()
        }
    }

    search.addTextChangedListener(object : TextWatcher {

        override fun beforeTextChanged(
            s: CharSequence?,
            start: Int,
            count: Int,
            after: Int
        ) {
        }

        override fun onTextChanged(
            s: CharSequence?,
            start: Int,
            before: Int,
            count: Int
        ) {
        }

        override fun afterTextChanged(s: Editable?) {
            query = s?.toString() ?: ""
            applyFilter()
        }
    })

    list.setOnItemClickListener { _, row, position, _ ->
        if (folderListMode()) {
            if (position < folders.size) {
                openFolderView(folders[position])
            }
        } else if (position < shown.size) {
            toggle(shown[position], row, R.id.imgFileThumbnail)
        }
    }

    grid.setOnItemClickListener { _, cell, position, _ ->
        if (position < shown.size) {
            toggle(shown[position], cell, R.id.imgGridThumb)
        }
    }


    selectAll.setOnClickListener {
        if (shown.isEmpty()) return@setOnClickListener

        val allPicked = shown.all {
            picked.containsKey(it.item.uri.toString())
        }

        if (allPicked) {
            for (e in shown) {
                picked.remove(e.item.uri.toString())
            }
        } else {
            for (e in shown) {
                picked[e.item.uri.toString()] = e.item
            }
        }

        listAdapter.notifyDataSetChanged()
        gridAdapter.notifyDataSetChanged()
        refreshSelectAll()
        updateCount()
    }

    sendButton.setOnClickListener {
        startSending()
    }

    selectRefresh = {
        listAdapter.notifyDataSetChanged()
        gridAdapter.notifyDataSetChanged()
        refreshSelectAll()
        updateCount()
    }

    selectReload = {
        if (tab == 5 && openFolder == null) {
            foldersCache = null
        }
        load()
    }

    selectBack = {
        if (openFolder != null) {
            closeFolderView()
            true
        } else {
            false
        }
    }

    setScreen("select", v)
    styleChips()
    updateCount()
    load()
}
