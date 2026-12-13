package com.habibitservice.myshare

import android.content.Intent
import android.content.pm.PackageManager
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView

// ---------- সিস্টেম ফাইল-পিকার (এখন স্ক্রিনে বাটন নেই) ----------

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

private fun View.setBackgroundKeepingPadding(res: Int) {
    val l = paddingLeft
    val t = paddingTop
    val r = paddingRight
    val b = paddingBottom

    setBackgroundResource(res)
    setPadding(l, t, r, b)
}

internal fun MainActivity.bindFileRow(row: View, e: Entry, selected: Boolean) {
    val key = e.item.uri.toString()
    val ext = e.item.name.substringAfterLast('.', "").uppercase()

    val img = row.findViewById<ImageView>(R.id.imgFileThumbnail)
    val icon = row.findViewById<TextView>(R.id.txtFileIcon)
    val nameView = row.findViewById<TextView>(R.id.txtFileName)
    val detailView = row.findViewById<TextView>(R.id.txtFileDetails)
    val check = row.findViewById<CheckBox>(R.id.checkFileSelected)

    nameView.text = e.item.name

    detailView.text = if (e.kind == 4 || ext.isEmpty()) {
        e.subtitle
    } else {
        "$ext • ${e.subtitle}"
    }

    check.isChecked = selected

    img.tag = key
    img.setImageDrawable(null)
    img.setPadding(0, 0, 0, 0)
    img.scaleType = ImageView.ScaleType.CENTER_CROP

    icon.visibility = View.GONE
    icon.setTextColor(Color.parseColor("#17231B"))

    when (e.kind) {
        0, 1 -> {
            if (e.kind == 1) {
                icon.visibility = View.VISIBLE
                icon.text = "▶"
                icon.setTextColor(Color.WHITE)
            }

            val cached = thumbs.get(key)

            if (cached != null) {
                img.setImageBitmap(cached)
            } else {
                if (e.kind == 0) {
                    icon.visibility = View.VISIBLE
                    icon.text = "🖼"
                }

                pool.execute {
                    val bitmap = loadThumb(e)

                    if (bitmap != null) {
                        runOnUiThread {
                            if (img.tag == key) {
                                img.setImageBitmap(bitmap)

                                if (e.kind == 0) {
                                    icon.visibility = View.GONE
                                }
                            }
                        }
                    }
                }
            }
        }

        4 -> {
            img.scaleType = ImageView.ScaleType.FIT_CENTER
            img.setPadding(dp(8), dp(8), dp(8), dp(8))

            try {
                img.setImageDrawable(
                    packageManager.getApplicationIcon(e.pkg ?: "")
                )
            } catch (_: Exception) {
                icon.visibility = View.VISIBLE
                icon.text = "🤖"
            }
        }

        else -> {
            icon.visibility = View.VISIBLE
            icon.text = fileGlyph(e.item.name)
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
    val v = inflateScreen(R.layout.activity_file_select)

    picked.clear()
    for (x in items) {
        picked[x.uri.toString()] = x
    }

    var tab = 0
    var generation = 0
    var loading = true
    var query = ""
    var all: List<Entry> = emptyList()
    var shown: List<Entry> = emptyList()

    val catNames = arrayOf("ছবি", "ভিডিও", "অডিও", "ডকুমেন্ট", "অ্যাপ")

    val chips = listOf(
        v.findViewById<TextView>(R.id.catImages),
        v.findViewById<TextView>(R.id.catVideos),
        v.findViewById<TextView>(R.id.catAudio),
        v.findViewById<TextView>(R.id.catDocuments),
        v.findViewById<TextView>(R.id.catApps)
    )

    val list = v.findViewById<ListView>(R.id.listFiles)
    val empty = v.findViewById<View>(R.id.layoutFilesEmpty)
    val categoryTitle = v.findViewById<TextView>(R.id.txtFileCategoryTitle)
    val countText = v.findViewById<TextView>(R.id.txtSelectedCount)
    val sizeTextView = v.findViewById<TextView>(R.id.txtSelectedSize)
    val sendButton = v.findViewById<Button>(R.id.btnSendSelected)
    val search = v.findViewById<EditText>(R.id.inputFileSearch)

    val adapter = object : BaseAdapter() {

        override fun getCount(): Int = shown.size

        override fun getItem(position: Int): Any = shown[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val row = convertView
                ?: activity.layoutInflater.inflate(R.layout.item_file, parent, false)

            val e = shown[position]
            activity.bindFileRow(row, e, picked.containsKey(e.item.uri.toString()))
            return row
        }
    }

    list.adapter = adapter

    fun updateCount() {
        val total = picked.values.sumOf { maxOf(it.size, 0L) }

        countText.text = "${picked.size} Selected"
        sizeTextView.text = "মোট: ${sizeText(total)}"

        sendButton.text =
            if (picked.isEmpty()) "Send  ➜" else "Send (${picked.size})  ➜"
        sendButton.alpha = if (picked.isEmpty()) 0.55f else 1f
    }

    fun styleChips() {
        for (i in chips.indices) {
            val chip = chips[i]

            if (i == tab) {
                chip.setBackgroundKeepingPadding(R.drawable.bg_primary_button)
                chip.setTextColor(getColor(R.color.white))
            } else {
                chip.setBackgroundKeepingPadding(R.drawable.bg_secondary_button)
                chip.setTextColor(getColor(R.color.primary_dark))
            }
        }
    }

    fun applyFilter() {
        val q = query.trim().lowercase()

        shown = if (q.isEmpty()) {
            all
        } else {
            all.filter { it.item.name.lowercase().contains(q) }
        }

        adapter.notifyDataSetChanged()

        val has = shown.isNotEmpty()

        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (!has && !loading) View.VISIBLE else View.GONE

        categoryTitle.text = "${catNames[tab]} (${shown.size})"
    }

    fun load(askPermission: Boolean) {
        generation++
        val mine = generation
        val which = tab

        loading = true
        all = emptyList()
        applyFilter()

        val needAll = which == 3 &&
            Build.VERSION.SDK_INT >= 30 &&
            !Environment.isExternalStorageManager()

        if (needAll) {
            loading = false
            applyFilter()

            if (askPermission) {
                AlertDialog.Builder(activity)
                    .setTitle("অনুমতি দরকার")
                    .setMessage(
                        "ডকুমেন্ট ফাইল দেখতে 'সব ফাইলের অনুমতি' লাগবে। অনুমতি দিয়ে ফিরে আসুন।"
                    )
                    .setPositiveButton("অনুমতি দিন") { _, _ ->
                        activity.openAllFilesSettings()
                    }
                    .setNegativeButton("এখন না", null)
                    .show()
            }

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
                    all = result
                    loading = false
                    applyFilter()
                }
            }
        }
    }

    for (i in chips.indices) {
        chips[i].setOnClickListener {
            tab = i
            styleChips()
            load(true)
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
        if (position < shown.size) {
            val e = shown[position]
            val key = e.item.uri.toString()

            if (picked.containsKey(key)) {
                picked.remove(key)
            } else {
                picked[key] = e.item

                val thumb = row.findViewById<View>(R.id.imgFileThumbnail)
                flyToSend(thumb, thumbs.get(key), glyphFor(e), sendButton)
            }

            adapter.notifyDataSetChanged()
            updateCount()
        }
    }

    v.findViewById<View>(R.id.btnSelectBack).setOnClickListener {
        showHome()
    }

    sendButton.setOnClickListener {
        startSending()
    }

    selectRefresh = {
        adapter.notifyDataSetChanged()
        updateCount()
    }

    selectReload = { load(false) }

    setScreen("select", v)
    styleChips()
    updateCount()
    load(true)
}
