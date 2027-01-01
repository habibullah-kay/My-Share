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
    sendButton.setAppIconStart(AppIcon.SEND, 17, "#351A12")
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
            if (picked.isEmpty()) "Send" else "Send (${picked.size})"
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

        // Cached first (preview9): show the cache instantly,
        // refresh stages replace it quietly in the background.
        val cached = if (which == 5) {
            val parts = listOf(0, 1, 2, 3).mapNotNull {
                peekCategory(it)
            }
            if (parts.isEmpty()) null
            else groupFolders(parts.flatten())
        } else {
            null
        }
        val cachedEntries = if (which != 5) {
            peekCategory(which)
        } else {
            null
        }
        loading = cached == null && cachedEntries == null
        if (which == 5) {
            folders = cached ?: emptyList()
        } else {
            all = cachedEntries ?: emptyList()
        }
        applyFilter()

        if (which == 5) {
            var pending = 4
            for (kind in listOf(0, 1, 2, 3)) {
                refreshCategory(kind) { _, isFinal ->
                    if (!isFinal) return@refreshCategory
                    runOnUiThread {
                        if (mine != generation ||
                            screen != "select" || tab != 5 ||
                            openFolder != null
                        ) {
                            return@runOnUiThread
                        }
                        val parts = listOf(0, 1, 2, 3)
                            .mapNotNull { peekCategory(it) }
                        folders = groupFolders(parts.flatten())
                        foldersCache = folders
                        if (--pending <= 0) loading = false
                        applyFilter()
                    }
                }
            }
        } else {
            refreshCategory(which) { result, isFinal ->
                runOnUiThread {
                    if (mine != generation || screen != "select") {
                        return@runOnUiThread
                    }
                    if (result.isNotEmpty() || isFinal) {
                        all = result
                    }
                    if (isFinal) loading = false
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
                flyToSend(thumb, thumbs.get(key), iconFor(e), sendButton)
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
