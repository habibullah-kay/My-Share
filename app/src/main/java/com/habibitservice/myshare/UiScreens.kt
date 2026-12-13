package com.habibitservice.myshare

import android.animation.ObjectAnimator
import android.app.AlertDialog
import android.graphics.Color
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- সাধারণ সাহায্যকারী ----------

internal fun MainActivity.clearRefs() {
    homeTitle = null
    homeSub = null
    radarSub = null
    peersBox = null
    qrImage = null

    tTitle = null
    tFiles = null
    tSize = null
    tSpeed = null
    tDone = null
    tLeft = null
    tName = null
    tNote = null
    tBar = null

    selectReload = null
    selectRefresh = null
}

internal fun MainActivity.setScreen(name: String, view: View) {
    screen = name
    overlay.removeAllViews()
    host.removeAllViews()
    host.addView(view, FrameLayout.LayoutParams(-1, -1))
}

internal fun MainActivity.show(message: String) {
    lastMessage = message

    if (Looper.myLooper() == Looper.getMainLooper()) {
        applyStatus()
    } else {
        runOnUiThread { applyStatus() }
    }
}

internal fun MainActivity.applyStatus() {
    refreshHome()

    radarSub?.text = when {
        lastMessage.isNotEmpty() -> lastMessage
        role == 2 -> "অন্য ফোনে QR স্ক্যান করতে বা Send চাপতে বলুন"
        else -> "অন্য ফোনেও My Share খোলা আছে কিনা দেখুন"
    }

    tNote?.text = lastMessage
}

internal fun MainActivity.refreshHome() {
    homeTitle?.text =
        if (isReady()) "সংযোগ আছে ✅" else "শেয়ার করতে প্রস্তুত"

    homeSub?.text = if (lastMessage.isNotEmpty()) {
        lastMessage
    } else {
        (if (useDirect) "Wi-Fi Direct (দ্রুত)" else "Nearby") +
            " • সেভ হবে: Download/$folderName"
    }
}

// ---------- Home ----------

internal fun MainActivity.bigButton(
    glyph: String,
    label: String,
    light: Boolean,
    action: () -> Unit
): LinearLayout {
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.gravity = Gravity.CENTER
    box.background = if (light) {
        gradient("#8BE79A", "#1FA64F", 28)
    } else {
        solid("#0E5C30", 28, "#5FD08A", 2)
    }
    box.elevation = dp(6).toFloat()

    val icon = tv(glyph, 44f, "#FFFFFF", true)
    icon.gravity = Gravity.CENTER
    box.addView(icon)

    val text = tv(label, 24f, "#FFFFFF", true)
    text.gravity = Gravity.CENTER
    box.addView(text)

    box.setOnClickListener { action() }
    return box
}

internal fun MainActivity.navBar(active: Int): View {
    val row = LinearLayout(this)
    row.gravity = Gravity.CENTER

    val bg = solid("#EAF7EC", 26)
    val r = dp(26).toFloat()
    bg.setCornerRadii(floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f))
    row.background = bg
    row.setPadding(dp(8), dp(10), dp(8), dp(10))

    val glyphs = listOf("🏠", "🕘", "ℹ")
    val labels = listOf("Home", "History", "About")

    for (i in 0 until 3) {
        val on = i == active

        val item = LinearLayout(this)
        item.orientation = LinearLayout.VERTICAL
        item.gravity = Gravity.CENTER

        val g = tv(glyphs[i], 22f, "#14532D")
        g.gravity = Gravity.CENTER
        item.addView(g)

        val l = tv(labels[i], 13f, if (on) "#14532D" else "#6B8F77", on)
        l.gravity = Gravity.CENTER
        item.addView(l)

        item.setOnClickListener {
            when (i) {
                0 -> showHome()
                1 -> showHistory()
                else -> showAbout()
            }
        }

        row.addView(item, lp(0, -2, 1f))
    }

    return row
}

internal fun MainActivity.shell(active: Int, content: View): View {
    val column = LinearLayout(this)
    column.orientation = LinearLayout.VERTICAL

    val scroll = ScrollView(this)
    scroll.isFillViewport = true
    scroll.addView(content)

    column.addView(scroll, lp(-1, 0, 1f))
    column.addView(navBar(active), lp(-1, -2))
    return column
}

internal fun MainActivity.showHome() {
    clearRefs()

    val content = LinearLayout(this)
    content.orientation = LinearLayout.VERTICAL
    content.setPadding(dp(20), dp(14), dp(20), dp(12))

    // উপরের সারি
    val head = LinearLayout(this)
    head.gravity = Gravity.CENTER_VERTICAL

    val logo = tv("📲", 26f, "#FFFFFF")
    logo.gravity = Gravity.CENTER
    logo.background = solid("#33FFFFFF", 16)
    logo.layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
    head.addView(logo)

    val titleView = tv(appTitle, 28f, "#FFFFFF", true)
    titleView.setPadding(dp(12), 0, 0, 0)
    head.addView(titleView, lp(0, -2, 1f))

    head.addView(iconButton("📷") { scanQr() })
    head.addView(iconButton("⚙") { openSettings() })
    content.addView(head)

    val tagline = tv("──  মুহূর্তে ফাইল শেয়ার  ──", 16f, "#D9F7E0")
    tagline.gravity = Gravity.CENTER
    tagline.setPadding(0, dp(12), 0, dp(14))
    content.addView(tagline)

    // Send / Receive
    val row = LinearLayout(this)

    val sendBox = bigButton("➤", "Send", true) { openSelect() }
    val sendParams = lp(0, dp(150), 1f)
    sendParams.rightMargin = dp(8)
    row.addView(sendBox, sendParams)

    val receiveBox = bigButton("⬇", "Receive", false) {
        role = 2
        withPermissions { receive() }
    }
    val receiveParams = lp(0, dp(150), 1f)
    receiveParams.leftMargin = dp(8)
    row.addView(receiveBox, receiveParams)

    content.addView(row)

    // অবস্থার কার্ড
    val statusTitle = tv("", 18f, "#14532D", true)
    val statusSub = tv("", 14f, "#37674A")
    homeTitle = statusTitle
    homeSub = statusSub

    val tick = tv("✔", 18f, "#FFFFFF", true)
    tick.gravity = Gravity.CENTER
    tick.background = solid("#22C55E", 20)
    tick.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))

    val textColumn = LinearLayout(this)
    textColumn.orientation = LinearLayout.VERTICAL
    textColumn.setPadding(dp(14), 0, 0, 0)
    textColumn.addView(statusTitle)
    textColumn.addView(statusSub)

    val card = LinearLayout(this)
    card.gravity = Gravity.CENTER_VERTICAL
    card.background = solid("#EAF7EC", 24)
    card.setPadding(dp(16), dp(14), dp(16), dp(14))
    card.addView(tick)
    card.addView(textColumn, lp(0, -2, 1f))
    card.addView(tv("📶", 24f, "#14532D"))

    val cardParams = lp(-1, -2)
    cardParams.topMargin = dp(16)
    content.addView(card, cardParams)

    // নিচের অ্যানিমেশন
    val art = FrameLayout(this)

    val leftPhone = FrameLayout.LayoutParams(
        -2, -2, Gravity.CENTER_VERTICAL or Gravity.START
    )
    leftPhone.leftMargin = dp(36)
    art.addView(tv("📱", 80f, "#FFFFFF"), leftPhone)

    val rightPhone = FrameLayout.LayoutParams(
        -2, -2, Gravity.CENTER_VERTICAL or Gravity.END
    )
    rightPhone.rightMargin = dp(36)
    art.addView(tv("📱", 80f, "#FFFFFF"), rightPhone)

    val swap = tv("⇄", 44f, "#FFFFFF", true)
    art.addView(swap, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    pulse(swap)

    val floatGlyphs = listOf("🖼", "▶️", "📄", "🎵")
    val floatGravity = listOf(
        Gravity.TOP or Gravity.START,
        Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        Gravity.TOP or Gravity.END,
        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
    )

    for (i in floatGlyphs.indices) {
        val v = tv(floatGlyphs[i], 26f, "#FFFFFF")
        val params = FrameLayout.LayoutParams(-2, -2, floatGravity[i])
        params.setMargins(dp(60), dp(4), dp(60), dp(4))
        art.addView(v, params)
        bob(v, i * 300L)
    }

    val artParams = lp(-1, dp(170))
    artParams.topMargin = dp(10)
    content.addView(art, artParams)

    val footer = tv("⚡  দ্রুত  •  সহজ  •  ইন্টারনেট ছাড়া", 15f, "#FFFFFF", true)
    footer.gravity = Gravity.CENTER
    footer.background = solid("#0E5C30", 26, "#5FD08A", 1)
    footer.setPadding(dp(16), dp(12), dp(16), dp(12))

    val footerParams = lp(-1, -2)
    footerParams.topMargin = dp(10)
    footerParams.bottomMargin = dp(14)
    content.addView(footer, footerParams)

    setScreen("home", shell(0, content))
    applyStatus()
}

// ---------- History ও About ----------

internal fun MainActivity.showHistory() {
    clearRefs()

    val content = LinearLayout(this)
    content.orientation = LinearLayout.VERTICAL
    content.setPadding(dp(20), dp(14), dp(20), dp(12))

    val head = LinearLayout(this)
    head.gravity = Gravity.CENTER_VERTICAL
    head.addView(tv("History", 26f, "#FFFFFF", true), lp(0, -2, 1f))
    head.addView(iconButton("🗑") {
        clearHistory()
        showHistory()
    })
    content.addView(head)

    val records = readHistory()

    if (records.isEmpty()) {
        val empty = tv("এখনো কিছু পাঠানো বা নেওয়া হয়নি", 16f, "#D9F7E0")
        empty.gravity = Gravity.CENTER
        empty.setPadding(0, dp(60), 0, 0)
        content.addView(empty, lp(-1, -2))
    }

    val format = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

    for (record in records) {
        val sent = record.sent

        val icon = tv(if (sent) "⬆" else "⬇", 18f, "#FFFFFF", true)
        icon.gravity = Gravity.CENTER
        icon.background = solid(if (sent) "#1B8F4C" else "#2E7D9B", 20)
        icon.layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))

        val nameView = tv(record.name, 15f, "#14532D", true)
        nameView.maxLines = 1
        nameView.ellipsize = TextUtils.TruncateAt.END

        val detail = tv(
            sizeText(record.size) + " • " +
                format.format(Date(record.time)) +
                (if (sent) " • পাঠানো" else " • পাওয়া"),
            12f,
            "#37674A"
        )

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(12), 0, 0, 0)
        column.addView(nameView)
        column.addView(detail)

        val item = LinearLayout(this)
        item.gravity = Gravity.CENTER_VERTICAL
        item.background = solid("#EAF7EC", 18)
        item.setPadding(dp(14), dp(12), dp(14), dp(12))
        item.addView(icon)
        item.addView(column, lp(0, -2, 1f))

        val params = lp(-1, -2)
        params.topMargin = dp(10)
        content.addView(item, params)
    }

    setScreen("history", shell(1, content))
}

internal fun MainActivity.showAbout() {
    clearRefs()

    val version = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    val content = LinearLayout(this)
    content.orientation = LinearLayout.VERTICAL
    content.setPadding(dp(20), dp(14), dp(20), dp(12))
    content.addView(tv("About", 26f, "#FFFFFF", true))

    val lines = listOf(
        "ইন্টারনেট বা রাউটার ছাড়াই এক ফোন থেকে আরেক ফোনে ফাইল পাঠান।",
        "• Wi-Fi Direct মোড: দ্রুত। মাঝপথে থামলে বাকি অংশ থেকে চালু হয়।",
        "• Nearby মোড: সহজ, তবে Google Play Services লাগে।",
        "• QR: প্রাপক Receive চেপে QR দেখান, প্রেরক 📷 চেপে স্ক্যান করুন।",
        "• পাওয়া সব ফাইল সেভ হয়: Download/$folderName",
        "• দুই ফোনেই একই ভার্সন রাখুন।"
    )

    val card = LinearLayout(this)
    card.orientation = LinearLayout.VERTICAL
    card.background = solid("#EAF7EC", 24)
    card.setPadding(dp(18), dp(18), dp(18), dp(18))
    card.addView(tv(appTitle, 22f, "#14532D", true))

    val versionView = tv("সংস্করণ $version", 14f, "#37674A")
    versionView.setPadding(0, 0, 0, dp(8))
    card.addView(versionView)

    for (line in lines) {
        val view = tv(line, 15f, "#1B4332")
        view.setPadding(0, dp(6), 0, 0)
        card.addView(view)
    }

    val params = lp(-1, -2)
    params.topMargin = dp(14)
    content.addView(card, params)

    setScreen("about", shell(2, content))
}

// ---------- Radar ও QR ----------

internal fun MainActivity.showRadar() {
    clearRefs()

    val receiving = role == 2

    val content = LinearLayout(this)
    content.orientation = LinearLayout.VERTICAL
    content.gravity = Gravity.CENTER_HORIZONTAL
    content.setPadding(dp(20), dp(10), dp(20), dp(20))

    val top = LinearLayout(this)
    top.gravity = Gravity.CENTER_VERTICAL
    top.addView(iconButton("←") { cancelAll() })

    val titleView = tv(appTitle, 20f, "#FFFFFF", true)
    titleView.setPadding(dp(12), 0, 0, 0)
    top.addView(titleView, lp(0, -2, 1f))
    content.addView(top, lp(-1, -2))

    val radarSize = if (receiving) dp(140) else dp(280)
    val coreSize = if (receiving) dp(48) else dp(72)

    val radar = FrameLayout(this)
    radar.addView(RadarView(this), FrameLayout.LayoutParams(-1, -1))

    val core = tv("📱", if (receiving) 22f else 34f, "#FFFFFF")
    core.gravity = Gravity.CENTER
    core.background = solid("#0E5C30", 36, "#69F0AE", 2)
    radar.addView(
        core,
        FrameLayout.LayoutParams(coreSize, coreSize, Gravity.CENTER)
    )

    val radarParams = lp(radarSize, radarSize)
    radarParams.topMargin = dp(12)
    content.addView(radar, radarParams)

    val heading = tv(
        if (receiving) "প্রেরকের জন্য অপেক্ষা করছি…" else "আশেপাশের ফোন খোঁজা হচ্ছে…",
        22f,
        "#FFFFFF",
        true
    )
    heading.gravity = Gravity.CENTER
    heading.setPadding(0, dp(12), 0, dp(6))
    content.addView(heading, lp(-1, -2))

    val sub = tv("", 15f, "#D9F7E0")
    sub.gravity = Gravity.CENTER
    radarSub = sub
    content.addView(sub, lp(-1, -2))

    if (receiving) {
        val image = ImageView(this)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        qrImage = image

        val qrCard = FrameLayout(this)
        qrCard.background = solid("#FFFFFF", 20)
        qrCard.setPadding(dp(12), dp(12), dp(12), dp(12))
        qrCard.addView(image, FrameLayout.LayoutParams(-1, -1))

        val qrParams = lp(dp(240), dp(240))
        qrParams.topMargin = dp(14)
        content.addView(qrCard, qrParams)

        val hint = tv(
            "অন্য ফোনে My Share খুলে 📷 চেপে এই QR স্ক্যান করুন",
            14f,
            "#D9F7E0"
        )
        hint.gravity = Gravity.CENTER
        hint.setPadding(0, dp(10), 0, 0)
        content.addView(hint, lp(-1, -2))

        val nameLine = tv("আপনার ফোনের নাম: ${deviceName()}", 13f, "#B9F6CA")
        nameLine.gravity = Gravity.CENTER
        nameLine.setPadding(0, dp(4), 0, 0)
        content.addView(nameLine, lp(-1, -2))

    } else {
        val scanButton = pill("📷  Scan QR", "#2EAF5E", "#1B8F4C") { scanQr() }
        val scanParams = lp(-1, -2)
        scanParams.topMargin = dp(14)
        content.addView(scanButton, scanParams)
    }

    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    peersBox = box
    content.addView(box, lp(-1, -2))

    val cancelButton = pill("✖  Cancel", "#1B7A43", "#0E5C30") { cancelAll() }
    val cancelParams = lp(-1, -2)
    cancelParams.topMargin = dp(14)
    content.addView(cancelButton, cancelParams)

    val scroll = ScrollView(this)
    scroll.isFillViewport = true
    scroll.addView(content)

    setScreen("radar", scroll)
    applyStatus()

    if (receiving) refreshQr()
}

internal fun MainActivity.cancelAll() {
    fullReset()
    clearPairing()
    role = 0
    lastMessage = ""
    showHome()
}

internal fun MainActivity.confirmCancel() {
    AlertDialog.Builder(this)
        .setTitle("সংযোগ বন্ধ করবেন?")
        .setMessage(
            "চলমান ট্রান্সফার থেমে যাবে। Wi-Fi Direct মোডে আবার পাঠালে বাকি অংশ থেকে চলবে।"
        )
        .setPositiveButton("বন্ধ করুন") { _, _ ->
            cancelAll()
            show("সংযোগ বন্ধ করা হয়েছে")
        }
        .setNegativeButton("না", null)
        .show()
}

// ---------- ট্রান্সফার স্ক্রিন ----------

internal fun MainActivity.beginTransfer(sending: Boolean) {
    clearRefs()

    val column = LinearLayout(this)
    column.orientation = LinearLayout.VERTICAL
    column.setPadding(dp(18), dp(10), dp(18), dp(16))

    val titleView = tv(
        if (sending) "পাঠানো হচ্ছে…" else "অপেক্ষা করছি…",
        20f,
        "#FFFFFF",
        true
    )
    titleView.setPadding(dp(12), 0, 0, 0)
    tTitle = titleView

    val top = LinearLayout(this)
    top.gravity = Gravity.CENTER_VERTICAL
    top.addView(iconButton("←") { showHome() })
    top.addView(titleView, lp(0, -2, 1f))
    top.addView(iconButton("✖") { confirmCancel() })
    column.addView(top, lp(-1, -2))

    val files = tv("—", 22f, "#14532D", true)
    val size = tv("", 15f, "#37674A")
    val speed = tv("0.0 MB/s", 22f, "#14532D", true)
    val doneView = tv("", 14f, "#37674A")
    val leftView = tv("", 14f, "#37674A")

    val nameView = tv("", 13f, "#37674A")
    nameView.maxLines = 1
    nameView.ellipsize = TextUtils.TruncateAt.END
    nameView.setPadding(0, dp(8), 0, 0)

    val bar = Bar(this)

    tFiles = files
    tSize = size
    tSpeed = speed
    tDone = doneView
    tLeft = leftView
    tName = nameView
    tBar = bar

    val leftInfo = LinearLayout(this)
    leftInfo.orientation = LinearLayout.VERTICAL
    leftInfo.setPadding(dp(10), 0, 0, 0)
    leftInfo.addView(files)
    leftInfo.addView(size)

    val left = LinearLayout(this)
    left.gravity = Gravity.CENTER_VERTICAL
    left.addView(tv("📚", 38f, "#14532D"))
    left.addView(leftInfo)

    val rightInfo = LinearLayout(this)
    rightInfo.orientation = LinearLayout.VERTICAL
    rightInfo.setPadding(dp(10), 0, 0, 0)
    rightInfo.addView(speed)

    val right = LinearLayout(this)
    right.gravity = Gravity.CENTER
    right.addView(tv("⏱", 30f, "#14532D"))
    right.addView(rightInfo)

    val divider = View(this)
    divider.setBackgroundColor(Color.parseColor("#C8E6C9"))

    val stats = LinearLayout(this)
    stats.gravity = Gravity.CENTER_VERTICAL
    stats.addView(left, lp(0, -2, 1f))
    stats.addView(divider, lp(dp(1), dp(46)))
    stats.addView(right, lp(0, -2, 1f))

    val counts = LinearLayout(this)
    counts.setPadding(0, dp(8), 0, 0)
    counts.addView(doneView, lp(0, -2, 1f))
    counts.addView(leftView)

    val card = LinearLayout(this)
    card.orientation = LinearLayout.VERTICAL
    card.background = solid("#F1FAF2", 26)
    card.setPadding(dp(18), dp(18), dp(18), dp(16))
    card.addView(stats)

    val barParams = LinearLayout.LayoutParams(-1, dp(12))
    barParams.topMargin = dp(18)
    card.addView(bar, barParams)
    card.addView(counts)
    card.addView(nameView)

    val cardParams = lp(-1, -2)
    cardParams.topMargin = dp(14)
    column.addView(card, cardParams)

    val art = FrameLayout(this)

    val leftPhone = FrameLayout.LayoutParams(
        -2, -2, Gravity.CENTER_VERTICAL or Gravity.START
    )
    leftPhone.leftMargin = dp(30)
    art.addView(tv("📱", 56f, "#FFFFFF"), leftPhone)

    val rightPhone = FrameLayout.LayoutParams(
        -2, -2, Gravity.CENTER_VERTICAL or Gravity.END
    )
    rightPhone.rightMargin = dp(30)
    art.addView(tv("📱", 56f, "#FFFFFF"), rightPhone)

    val dots = tv("•  •  •   ⇄   •  •  •", 20f, "#B9F6CA", true)
    art.addView(dots, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    loop(
        dots,
        ObjectAnimator.ofFloat(dots, "alpha", 0.35f, 1f).setDuration(700)
    )

    val artParams = lp(-1, dp(100))
    artParams.topMargin = dp(12)
    column.addView(art, artParams)

    val note = tv("", 15f, "#D9F7E0")
    note.gravity = Gravity.CENTER
    tNote = note

    val noteParams = lp(-1, -2)
    noteParams.topMargin = dp(6)
    column.addView(note, noteParams)

    column.addView(View(this), lp(-1, 0, 1f))

    val buttons = LinearLayout(this)

    val homeButton = pill("🏠  Home", "#1B7A43", "#0E5C30") { showHome() }
    val homeParams = lp(0, -2, 1f)
    homeParams.rightMargin = dp(6)
    buttons.addView(homeButton, homeParams)

    val stopButton = pill("✖  বন্ধ করুন", "#2E7D5B", "#0E5C30") { confirmCancel() }
    val stopParams = lp(0, -2, 1f)
    stopParams.leftMargin = dp(6)
    buttons.addView(stopButton, stopParams)

    column.addView(buttons, lp(-1, -2))

    setScreen("transfer", column)
    applyStatus()
}

internal fun MainActivity.updateTransfer(
    sending: Boolean,
    files: String,
    total: Long,
    done: Long,
    speed: Double,
    name: String
) {
    runOnUiThread {
        tFiles?.text = files
        tSize?.text = sizeText(total)
        tSpeed?.text = "%.1f MB/s".format(speed)
        tBar?.value = if (total > 0) done.toFloat() / total else 0f
        tDone?.text = "${sizeText(done)} / ${sizeText(total)}"

        val left = if (speed > 0.05 && total > done) {
            ((total - done) / 1048576.0 / speed).toLong()
        } else {
            0L
        }

        tLeft?.text = if (left > 0) "~" + secText(left) else ""
        tName?.text = name

        tTitle?.text = if (total > 0 && done >= total) {
            "✅ সম্পন্ন"
        } else if (sending) {
            "পাঠানো হচ্ছে…"
        } else {
            "গ্রহণ করা হচ্ছে…"
        }
    }
}

// ---------- সেটিংস ----------

internal fun MainActivity.openSettings() {
    val list = arrayOf(
        "Nearby — সহজ ও স্থিতিশীল",
        "Wi-Fi Direct — সর্বোচ্চ গতি"
    )

    AlertDialog.Builder(this)
        .setTitle("ট্রান্সফার মোড (দুই ফোনেই একই মোড দিন)")
        .setSingleChoiceItems(list, if (useDirect) 1 else 0) { dialog, which ->
            val direct = which == 1

            if (direct && !hasDirect) {
                show("এই ফোনে Wi-Fi Direct নেই")
            } else if (direct != useDirect) {
                useDirect = direct
                prefs.edit().putBoolean("direct", direct).apply()
                fullReset()
                clearPairing()
                role = 0
                show("মোড বদলানো হয়েছে। এবার Send বা Receive চাপুন।")
            }

            dialog.dismiss()
        }
        .setNeutralButton("অসম্পূর্ণ ফাইল মুছুন") { _, _ -> clearPartials() }
        .setNegativeButton("বন্ধ করুন", null)
        .show()
}
