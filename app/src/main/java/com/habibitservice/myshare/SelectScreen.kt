package com.habibitservice.myshare

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout

// ---------- সিস্টেম ফাইল-পিকার (অন্য জায়গার ফাইলের জন্য) ----------

@Suppress("DEPRECATION")
internal fun MainActivity.pickFile() {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType("*/*")
        .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)

    startActivityForResult(intent, 2)
}

// ---------- অ্যাপের ভেতরের ফাইল বাছাই ----------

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

internal fun MainActivity.makeCell(): Cell {
    val root = Square(this)

    val tile = FrameLayout(this)
    tile.clipToOutline = true
    tile.outlineProvider = ViewOutlineProvider.BACKGROUND

    val img = ImageView(this)

    val glyph = tv("", 30f, "#263238", true)
    glyph.gravity = Gravity.CENTER

    val label = tv("", 10f, "#FFFFFF")
    label.maxLines = 2
    label.ellipsize = TextUtils.TruncateAt.END
    label.gravity = Gravity.CENTER
    label.setPadding(dp(4), dp(2), dp(4), dp(2))
    label.background = ColorDrawable(Color.parseColor("#99000000"))

    val badge = tv("✓", 13f, "#FFFFFF", true)
    badge.gravity = Gravity.CENTER
    badge.background = solid("#22C55E", 11)

    tile.addView(img, FrameLayout.LayoutParams(-1, -1))
    tile.addView(glyph, FrameLayout.LayoutParams(-1, -1))
    tile.addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

    val badgeParams = FrameLayout.LayoutParams(
        dp(22), dp(22), Gravity.TOP or Gravity.END
    )
    badgeParams.topMargin = dp(5)
    badgeParams.rightMargin = dp(5)
    tile.addView(badge, badgeParams)

    root.addView(tile, FrameLayout.LayoutParams(-1, -1))

    val cell = Cell(root, tile, img, glyph, label, badge)
    root.tag = cell
    return cell
}

internal fun MainActivity.bindCell(cell: Cell, e: Entry, selected: Boolean) {
    val key = e.item.uri.toString()
    val ext = e.item.name.substringAfterLast('.', "").uppercase()

    val base = when (e.kind) {
        0, 1 -> "#CFD8DC"
        2 -> "#F8BBD0"
        3 -> docColor(ext)
        4 -> "#E8F5E9"
        else -> "#ECEFF1"
    }

    cell.tile.background = solid(
        base,
        14,
        if (selected) "#22C55E" else null,
        if (selected) 3 else 0
    )

    cell.badge.visibility = if (selected) View.VISIBLE else View.GONE

    cell.img.tag = key
    cell.img.setImageDrawable(null)
    cell.img.setPadding(0, 0, 0, 0)
    cell.img.scaleType = ImageView.ScaleType.CENTER_CROP
    cell.img.visibility = View.GONE

    cell.glyph.visibility = View.GONE
    cell.glyph.setTextColor(Color.parseColor("#263238"))
    cell.glyph.textSize = 30f

    cell.label.visibility = View.VISIBLE
    cell.label.text = e.item.name

    when (e.kind) {
        0, 1 -> {
            cell.img.visibility = View.VISIBLE
            cell.label.visibility = View.GONE

            if (e.kind == 1) {
                cell.glyph.visibility = View.VISIBLE
                cell.glyph.text = "▶"
                cell.glyph.setTextColor(Color.WHITE)
            }

            val cached = thumbs.get(key)

            if (cached != null) {
                cell.img.setImageBitmap(cached)
            } else {
                pool.execute {
                    val bitmap = loadThumb(e)

                    if (bitmap != null) {
                        runOnUiThread {
                            if (cell.img.tag == key) {
                                cell.img.setImageBitmap(bitmap)
                            }
                        }
                    }
                }
            }
        }

        2 -> {
            cell.glyph.visibility = View.VISIBLE
            cell.glyph.text = "🎵"
        }

        3 -> {
            cell.glyph.visibility = View.VISIBLE
            cell.glyph.text = ext.take(4).ifEmpty { "FILE" }
            cell.glyph.textSize = 18f
        }

        4 -> {
            cell.img.visibility = View.VISIBLE
            cell.img.scaleType = ImageView.ScaleType.FIT_CENTER
            cell.img.setPadding(dp(18), dp(10), dp(18), dp(26))

            try {
                cell.img.setImageDrawable(
                    packageManager.getApplicationIcon(e.pkg ?: "")
                )
            } catch (_: Exception) {
            }
        }

        else -> {
            cell.glyph.visibility = View.VISIBLE
            cell.glyph.text = "📁"
        }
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

    val size = from.width
    if (size <= 0) return

    val chip: View = if (bmp != null) {
        val image = ImageView(this)
        image.setImageBitmap(bmp)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.background = solid("#C8E6C9", 14)
        image.clipToOutline = true
        image.outlineProvider = ViewOutlineProvider.BACKGROUND
        image
    } else {
        val text = tv(glyph, 26f, "#14532D")
        text.gravity = Gravity.CENTER
        text.background = solid("#C8E6C9", 14)
        text
    }

    val params = FrameLayout.LayoutParams(size, size)
    params.leftMargin = a[0] - o[0]
    params.topMargin = a[1] - o[1]
    overlay.addView(chip, params)

    val dx = (t[0] + target.width / 2f) - (a[0] + size / 2f)
    val dy = (t[1] + target.height / 2f) - (a[1] + size / 2f)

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

    picked.clear()
    for (x in items) {
        picked[x.uri.toString()] = x
    }

    var tab = 0
    var generation = 0
    var entries: List<Entry> = emptyList()

    val kinds = intArrayOf(0, 1, 3, 2, 4, 5)
    val catNames = arrayOf("ছবি", "ভিডিও", "অডিও", "ডকুমেন্ট", "অ্যাপ", "অন্যান্য")
    val catGlyphs = arrayOf("🖼", "▶", "🎵", "📄", "🤖", "•••")
    val catColors = arrayOf(
        "#2196F3", "#FF7043", "#EC407A", "#1E88E5", "#43A047", "#78909C"
    )

    val summary = tv("", 13f, "#D9F7E0")

    val countBadge = tv("0", 14f, "#14532D", true)
    countBadge.gravity = Gravity.CENTER
    countBadge.background = solid("#FFFFFF", 14)
    val badgeParams = LinearLayout.LayoutParams(dp(28), dp(28))
    badgeParams.leftMargin = dp(10)
    countBadge.layoutParams = badgeParams

    val sendBtn = LinearLayout(this)
    sendBtn.gravity = Gravity.CENTER
    sendBtn.background = gradient("#7BE08A", "#1FA64F", 30)
    sendBtn.setPadding(dp(20), dp(16), dp(20), dp(16))
    sendBtn.elevation = dp(6).toFloat()
    sendBtn.addView(tv("➤  Send", 20f, "#FFFFFF", true))
    sendBtn.addView(countBadge)
    sendBtn.setOnClickListener { startSending() }

    val grid = GridView(this)
    grid.numColumns = 3
    grid.horizontalSpacing = dp(6)
    grid.verticalSpacing = dp(6)
    grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
    grid.selector = ColorDrawable(Color.TRANSPARENT)
    grid.setPadding(dp(2), dp(2), dp(2), dp(2))
    grid.clipToPadding = false
    grid.isVerticalScrollBarEnabled = false

    val adapter = object : BaseAdapter() {
        override fun getCount(): Int = entries.size

        override fun getItem(position: Int): Any = entries[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val cell = (convertView?.tag as? Cell) ?: activity.makeCell()
            val e = entries[position]
            activity.bindCell(cell, e, picked.containsKey(e.item.uri.toString()))
            return cell.root
        }
    }
    grid.adapter = adapter

    val message = tv("", 16f, "#37674A")
    message.gravity = Gravity.CENTER
    message.setPadding(dp(24), dp(24), dp(24), dp(12))

    val permButton = pill("🔓  সব ফাইলের অনুমতি দিন", "#2EAF5E", "#1B8F4C") {
        openAllFilesSettings()
    }

    val emptyBox = LinearLayout(this)
    emptyBox.orientation = LinearLayout.VERTICAL
    emptyBox.gravity = Gravity.CENTER
    emptyBox.addView(message, LinearLayout.LayoutParams(-1, -2))

    val permParams = LinearLayout.LayoutParams(-1, -2)
    permParams.leftMargin = dp(24)
    permParams.rightMargin = dp(24)
    emptyBox.addView(permButton, permParams)

    val frame = FrameLayout(this)
    frame.addView(grid, FrameLayout.LayoutParams(-1, -1))
    frame.addView(emptyBox, FrameLayout.LayoutParams(-1, -1))

    fun updateCount() {
        countBadge.text = picked.size.toString()
        sendBtn.alpha = if (picked.isEmpty()) 0.55f else 1f

        val total = picked.values.sumOf { maxOf(it.size, 0L) }
        summary.text = "নির্বাচিত: ${picked.size} টি (${sizeText(total)})"
    }

    fun load() {
        generation++
        val mine = generation
        val which = tab

        entries = emptyList()
        adapter.notifyDataSetChanged()

        grid.visibility = View.GONE
        emptyBox.visibility = View.VISIBLE
        permButton.visibility = View.GONE
        message.text = "লোড হচ্ছে..."

        val needAll = (which == 3 || which == 5) &&
            Build.VERSION.SDK_INT >= 30 &&
            !Environment.isExternalStorageManager()

        if (needAll) {
            message.text =
                "এই ট্যাবের ফাইল দেখতে 'সব ফাইলের অনুমতি' লাগবে। নিচের বাটন চেপে অনুমতি দিয়ে ফিরে আসুন।"
            permButton.visibility = View.VISIBLE
            return
        }

        pool.execute {
            val result = try {
                loadCategory(which)
            } catch (_: Exception) {
                emptyList<Entry>()
            }

            runOnUiThread {
                if (mine == generation && screen == "select") {
                    entries = result
                    adapter.notifyDataSetChanged()

                    if (result.isEmpty()) {
                        message.text =
                            "কিছু পাওয়া যায়নি। না পেলে উপরের 🗂 বাটন ব্যবহার করুন।"
                    } else {
                        grid.visibility = View.VISIBLE
                        emptyBox.visibility = View.GONE
                    }
                }
            }
        }
    }

    fun toggleAll() {
        val keys = entries.map { it.item.uri.toString() }
        val allOn = keys.isNotEmpty() && keys.all { picked.containsKey(it) }

        if (allOn) {
            for (k in keys) {
                picked.remove(k)
            }
        } else {
            for (e in entries) {
                picked[e.item.uri.toString()] = e.item
            }
        }

        adapter.notifyDataSetChanged()
        updateCount()
    }

    val chipViews = ArrayList<LinearLayout>()

    val chipRow = LinearLayout(this)
    chipRow.setPadding(dp(2), dp(2), dp(2), dp(8))

    fun styleChips() {
        for (i in chipViews.indices) {
            chipViews[i].background =
                if (kinds[i] == tab) solid("#BFE8C7", 18) else null
        }
    }

    for (kind in kinds) {
        val circle = tv(catGlyphs[kind], 18f, "#FFFFFF", true)
        circle.gravity = Gravity.CENTER
        circle.background = solid(catColors[kind], 22)
        circle.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))

        val caption = tv(catNames[kind], 12f, "#14532D")
        caption.gravity = Gravity.CENTER
        caption.setPadding(0, dp(3), 0, 0)

        val chip = LinearLayout(this)
        chip.orientation = LinearLayout.VERTICAL
        chip.gravity = Gravity.CENTER_HORIZONTAL
        chip.setPadding(dp(8), dp(6), dp(8), dp(6))
        chip.addView(circle)
        chip.addView(caption)

        chip.setOnClickListener {
            tab = kind
            styleChips()
            load()
        }

        chipViews.add(chip)

        val chipParams = LinearLayout.LayoutParams(-2, -2)
        chipParams.rightMargin = dp(2)
        chipRow.addView(chip, chipParams)
    }

    grid.setOnItemClickListener { _, view, position, _ ->
        if (position < entries.size) {
            val e = entries[position]
            val key = e.item.uri.toString()

            if (picked.containsKey(key)) {
                picked.remove(key)
            } else {
                picked[key] = e.item
                flyToSend(view, thumbs.get(key), glyphFor(e), sendBtn)
            }

            adapter.notifyDataSetChanged()
            updateCount()
        }
    }

    val titleBox = LinearLayout(this)
    titleBox.orientation = LinearLayout.VERTICAL
    titleBox.setPadding(dp(12), 0, 0, 0)
    titleBox.addView(tv("ফাইল বাছাই করুন", 20f, "#FFFFFF", true))
    titleBox.addView(summary)

    val bar = LinearLayout(this)
    bar.gravity = Gravity.CENTER_VERTICAL
    bar.setPadding(dp(16), dp(10), dp(12), dp(10))
    bar.addView(iconButton("←") { showHome() })
    bar.addView(titleBox, lp(0, -2, 1f))
    bar.addView(iconButton("☑") { toggleAll() })
    bar.addView(iconButton("🗂") { pickFile() })

    val chipScroll = HorizontalScrollView(this)
    chipScroll.isHorizontalScrollBarEnabled = false
    chipScroll.addView(chipRow)

    val panel = LinearLayout(this)
    panel.orientation = LinearLayout.VERTICAL
    panel.background = solid("#EAF7EC", 26)
    panel.setPadding(dp(10), dp(8), dp(10), dp(8))
    panel.addView(chipScroll)
    panel.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

    val root = LinearLayout(this)
    root.orientation = LinearLayout.VERTICAL
    root.addView(bar)

    val panelParams = LinearLayout.LayoutParams(-1, 0, 1f)
    panelParams.leftMargin = dp(12)
    panelParams.rightMargin = dp(12)
    root.addView(panel, panelParams)

    val sendParams = LinearLayout.LayoutParams(-1, -2)
    sendParams.setMargins(dp(24), dp(12), dp(24), dp(16))
    root.addView(sendBtn, sendParams)

    selectRefresh = {
        adapter.notifyDataSetChanged()
        updateCount()
    }
    selectReload = { load() }

    setScreen("select", root)
    styleChips()
    updateCount()
    load()
}
