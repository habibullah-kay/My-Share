package com.habibitservice.myshare

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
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

internal fun View.setBackgroundKeepingPadding(res: Int) {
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

// Same as bindThumb, with a drawn AppIcon placeholder.
// (bindThumb above stays for the player screens' TextView
// placeholders until they switch to AppIconView.)
internal fun MainActivity.bindThumbIcon(
    img: ImageView,
    e: Entry,
    placeholder: AppIconView?,
    icon: AppIcon,
    keepPlaceholder: Boolean = false,
    color: String = ICON_CORAL_DARK
) {
    val key = e.item.uri.toString()
    img.tag = key
    img.animate().cancel()
    img.alpha = 1f
    val cached = thumbs.get(key)
    if (cached != null) {
        img.setImageBitmap(cached)
        placeholder?.apply {
            setIcon(icon, color)
            visibility = if (keepPlaceholder) View.VISIBLE else View.GONE
        }
        return
    }
    img.setImageDrawable(null)
    placeholder?.apply {
        visibility = View.VISIBLE
        setIcon(icon, color)
    }
    pool.execute {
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

private fun bindCheck(check: AppIconView, selected: Boolean) {
    check.setIcon(
        AppIcon.CHECK, if (selected) "#FFFFFF" else "#00FFFFFF"
    )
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
    val glyph = row.findViewById<AppIconView>(R.id.iconFileGlyph)
    val badge = row.findViewById<TextView>(R.id.txtFileBadge)
    val nameView = row.findViewById<TextView>(R.id.txtFileName)
    val detailView = row.findViewById<TextView>(R.id.txtFileDetails)
    val check = row.findViewById<AppIconView>(R.id.checkFileSelected)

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
    icon.visibility = View.GONE
    glyph.background = null
    glyph.setPadding(dp(2), dp(2), dp(2), dp(2))
    glyph.visibility = View.GONE

    badge.visibility = View.GONE

    when (e.kind) {
        0 -> bindThumbIcon(img, e, glyph, AppIcon.IMAGE)

        1 -> {
            glyph.setBackgroundResource(R.drawable.bg_play_circle)
            glyph.setPadding(dp(10), dp(10), dp(10), dp(10))
            bindThumbIcon(
                img, e, glyph, AppIcon.PLAY,
                keepPlaceholder = true, color = "#FFFFFF"
            )

            if (e.durationMs > 0) {
                badge.visibility = View.VISIBLE
                badge.text = durationText(e.durationMs)
            }
        }

        2 -> bindThumbIcon(img, e, glyph, AppIcon.MUSIC)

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
                glyph.visibility = View.VISIBLE
                glyph.setIcon(AppIcon.APP)
            }
        }

        3 -> {
            img.tag = e.item.uri.toString()
            img.setImageDrawable(null)
            img.background = solid(docColor(ext), 16, "#FFD8CA", 1)

            if (ext.isEmpty()) {
                glyph.visibility = View.VISIBLE
                glyph.setIcon(AppIcon.DOCUMENT)
            } else {
                // Extension label (PDF, DOCX...) is text, not
                // an icon, so it stays as text.
                icon.visibility = View.VISIBLE
                icon.text = ext
                icon.textSize = if (ext.length <= 3) 14f else 11f
                icon.setTypeface(icon.typeface, Typeface.BOLD)
                icon.letterSpacing = 0.08f
            }
        }

        else -> {
            img.tag = e.item.uri.toString()
            img.setImageDrawable(null)
            glyph.visibility = View.VISIBLE
            glyph.setIcon(fileIcon(e.item.name))
        }
    }

    if (e.kind != 3) {
        icon.letterSpacing = 0f
    }
}

internal fun MainActivity.bindGridCell(cell: View, e: Entry, selected: Boolean) {
    val tile = cell.findViewById<View>(R.id.tileGrid)
    val img = cell.findViewById<ImageView>(R.id.imgGridThumb)
    val glyph = cell.findViewById<AppIconView>(R.id.iconGridGlyph)
    val dim = cell.findViewById<View>(R.id.viewGridDim)
    val label = cell.findViewById<TextView>(R.id.txtGridLabel)
    val check = cell.findViewById<AppIconView>(R.id.iconGridCheck)

    tile.setBackgroundResource(
        if (selected) R.drawable.bg_tile_selected else R.drawable.bg_tile
    )

    roundClip(img, 14)

    bindThumbIcon(
        img, e, glyph,
        if (e.kind == 1) AppIcon.VIDEO else AppIcon.IMAGE
    )

    dim.visibility = if (selected) View.VISIBLE else View.GONE
    check.visibility = if (selected) View.VISIBLE else View.GONE

    if (e.kind == 1 && e.durationMs > 0) {
        label.text = "${durationText(e.durationMs)} • ${sizeText(e.item.size)}"
        label.setAppIconStart(AppIcon.PLAY, 11, "#FFFFFF")
    } else {
        label.text = sizeText(e.item.size)
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, null, null, null
        )
    }
}

internal fun MainActivity.bindFolderRow(
    row: View,
    folder: FolderInfo,
    selectedCount: Int
) {
    val img = row.findViewById<ImageView>(R.id.imgFolderCover)
    val glyph = row.findViewById<AppIconView>(R.id.iconFolderGlyph)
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
        bindThumbIcon(img, cover, glyph, AppIcon.FOLDER)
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
    icon: AppIcon,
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
        val view = appIconView(this, icon, 24, ICON_CORAL_DARK)
        view.setPadding(dp(14), dp(14), dp(14), dp(14))
        view.background = solid("#FFE7DE", 16)
        view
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
