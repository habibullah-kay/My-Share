package com.habibitservice.myshare

import android.app.AlertDialog
import android.graphics.Color
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- সাধারণ সাহায্যকারী ----------

internal fun MainActivity.clearRefs() {
    homeTitle = null
    homeSub = null
    radarSub = null
    qrImage = null

    tTitle = null
    tStatus = null
    tPercent = null
    tProgress = null
    tFiles = null
    tSize = null
    tSpeed = null
    tName = null
    tNote = null

    selectReload = null
    selectRefresh = null
    deviceRefresh = null
}

internal fun MainActivity.inflateScreen(layout: Int): View =
    layoutInflater.inflate(layout, host, false)

internal fun MainActivity.setScreen(name: String, view: View) {
    screen = name

    overlay.removeAllViews()
    host.removeAllViews()
    host.addView(view, FrameLayout.LayoutParams(-1, -1))

    val root = host.parent as? View
    if (name == "radar") {
        root?.setBackgroundColor(Color.parseColor("#0B3D25"))
    } else {
        root?.setBackgroundColor(getColor(R.color.background))
    }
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

    if (lastMessage.isNotEmpty()) {
        tNote?.text = lastMessage
    }
}

internal fun MainActivity.refreshHome() {
    homeTitle?.text =
        if (isReady()) "সংযোগ আছে ✅" else "শেয়ার করার জন্য প্রস্তুত"

    homeSub?.text = if (lastMessage.isNotEmpty()) {
        lastMessage
    } else {
        modeLabel() + " • সেভ হবে: Download/$folderName"
    }
}

internal fun MainActivity.modeLabel(): String =
    if (useDirect) "Wi-Fi Direct (দ্রুত)" else "Nearby (সহজ)"

internal fun fileGlyph(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()

    return when (ext) {
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic" -> "🖼"
        "mp4", "mkv", "avi", "mov", "3gp", "webm" -> "🎬"
        "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus" -> "🎵"
        "apk" -> "🤖"
        "zip", "rar", "7z" -> "🗜"
        "xls", "xlsx", "csv" -> "📊"
        "ppt", "pptx" -> "📽"
        else -> "📄"
    }
}

// ---------- Home ----------

internal fun MainActivity.showHome() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_home)

    homeTitle = v.findViewById(R.id.txtConnectionTitle)
    homeSub = v.findViewById(R.id.txtConnectionSubtitle)

    v.findViewById<View>(R.id.btnSend).setOnClickListener {
        openSelect()
    }

    v.findViewById<View>(R.id.btnReceive).setOnClickListener {
        role = 2
        withPermissions { receive() }
    }

    v.findViewById<View>(R.id.btnScan).setOnClickListener {
        scanQr()
    }

    v.findViewById<View>(R.id.btnSettings).setOnClickListener {
        showSettings()
    }

    setScreen("home", v)
    applyStatus()
}

// ---------- Settings, History, About ----------

internal fun MainActivity.showSettings() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_settings)

    v.findViewById<TextView>(R.id.txtSaveLocation).text =
        "Download/$folderName"

    val modeText = v.findViewById<TextView>(R.id.txtModeValue)
    modeText.text = modeLabel()

    v.findViewById<View>(R.id.btnSettingsBack).setOnClickListener {
        showHome()
    }

    v.findViewById<View>(R.id.settingSaveFolder).setOnClickListener {
        Toast.makeText(
            this,
            "পাওয়া ফাইল সেভ হয়: Download/$folderName",
            Toast.LENGTH_LONG
        ).show()
    }

    v.findViewById<View>(R.id.settingMode).setOnClickListener {
        chooseMode { modeText.text = modeLabel() }
    }

    v.findViewById<View>(R.id.settingHistory).setOnClickListener {
        showHistory()
    }

    v.findViewById<View>(R.id.settingClearPartials).setOnClickListener {
        clearPartials()
        Toast.makeText(this, lastMessage, Toast.LENGTH_SHORT).show()
    }

    v.findViewById<View>(R.id.settingAbout).setOnClickListener {
        showAbout()
    }

    setScreen("settings", v)
}

internal fun MainActivity.chooseMode(onChanged: () -> Unit) {
    val options = arrayOf(
        "Nearby — সহজ ও স্থিতিশীল",
        "Wi-Fi Direct — সর্বোচ্চ গতি"
    )

    AlertDialog.Builder(this)
        .setTitle("ট্রান্সফার মোড (দুই ফোনেই একই মোড দিন)")
        .setSingleChoiceItems(options, if (useDirect) 1 else 0) { dialog, which ->
            val direct = which == 1

            if (direct && !hasDirect) {
                Toast.makeText(
                    this,
                    "এই ফোনে Wi-Fi Direct নেই",
                    Toast.LENGTH_LONG
                ).show()
            } else if (direct != useDirect) {
                useDirect = direct
                prefs.edit().putBoolean("direct", direct).apply()
                fullReset()
                clearPairing()
                role = 0
                lastMessage = ""
                onChanged()
            }

            dialog.dismiss()
        }
        .setNegativeButton("বন্ধ করুন", null)
        .show()
}

internal fun MainActivity.showHistory() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_history)
    val list = v.findViewById<ListView>(R.id.listHistory)
    val empty = v.findViewById<View>(R.id.layoutHistoryEmpty)

    val activity = this
    var records = readHistory()
    val format = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

    val adapter = object : BaseAdapter() {

        override fun getCount(): Int = records.size

        override fun getItem(position: Int): Any = records[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val row = convertView
                ?: activity.layoutInflater.inflate(R.layout.item_history, parent, false)

            val record = records[position]

            row.findViewById<TextView>(R.id.txtHistoryIcon).text =
                fileGlyph(record.name)

            row.findViewById<TextView>(R.id.txtHistoryName).text = record.name

            row.findViewById<TextView>(R.id.txtHistoryDetails).text =
                activity.sizeText(record.size) + " • " +
                    format.format(Date(record.time))

            row.findViewById<TextView>(R.id.txtHistoryDirection).text =
                if (record.sent) "↑ Sent" else "↓ Received"

            return row
        }
    }

    list.adapter = adapter

    fun refresh() {
        records = readHistory()
        adapter.notifyDataSetChanged()

        val has = records.isNotEmpty()
        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (has) View.GONE else View.VISIBLE
    }

    v.findViewById<View>(R.id.btnHistoryBack).setOnClickListener {
        showSettings()
    }

    v.findViewById<View>(R.id.btnClearHistory).setOnClickListener {
        clearHistory()
        refresh()
    }

    setScreen("history", v)
    refresh()
}

internal fun MainActivity.showAbout() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_about)

    val version = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    v.findViewById<TextView>(R.id.txtAppVersion).text = version

    v.findViewById<View>(R.id.btnAboutBack).setOnClickListener {
        showSettings()
    }

    setScreen("about", v)
}

// ---------- Receive (Radar ও QR) ----------

internal fun MainActivity.showRadar() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_radar)

    // ছোট রাডার, যাতে QR-এর জায়গা হয়
    val container = v.findViewById<FrameLayout>(R.id.radarContainer)
    val size = dp(150)
    val params = container.layoutParams
    params.width = size
    params.height = size
    container.layoutParams = params

    v.findViewById<View>(R.id.radarAnimation)
        .setBackgroundResource(R.drawable.bg_radar_circle)

    val pulse = View(this)
    pulse.setBackgroundResource(R.drawable.bg_radar_pulse)
    container.addView(
        pulse,
        1,
        FrameLayout.LayoutParams(size, size, Gravity.CENTER)
    )
    pulse.startAnimation(AnimationUtils.loadAnimation(this, R.anim.radar_pulse))

    v.findViewById<TextView>(R.id.radarTitle).text =
        "প্রেরকের জন্য অপেক্ষা করছি…"

    radarSub = v.findViewById(R.id.radarSubtitle)

    val nameLine = v.findViewById<TextView>(R.id.radarDeviceName)
    nameLine.text = "আপনার ফোনের নাম: ${deviceName()}"
    nameLine.visibility = View.VISIBLE

    v.findViewById<View>(R.id.qrCard).visibility = View.VISIBLE
    qrImage = v.findViewById(R.id.imgQr)

    v.findViewById<View>(R.id.btnRadarBack).setOnClickListener {
        cancelAll()
    }

    v.findViewById<View>(R.id.btnRadarCancel).setOnClickListener {
        cancelAll()
    }

    setScreen("radar", v)
    applyStatus()
    refreshQr()
}

// ---------- Send (কাছাকাছি ডিভাইসের তালিকা) ----------

internal fun MainActivity.showDevices() {
    clearRefs()

    deviceItems = emptyList()

    val v = inflateScreen(R.layout.activity_devices)
    val list = v.findViewById<ListView>(R.id.listDevices)
    val empty = v.findViewById<View>(R.id.layoutNoDevices)
    val spinner = v.findViewById<View>(R.id.progressDeviceSearch)

    radarSub = v.findViewById(R.id.txtDeviceSearchStatus)

    val activity = this

    val adapter = object : BaseAdapter() {

        override fun getCount(): Int = activity.deviceItems.size

        override fun getItem(position: Int): Any = activity.deviceItems[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(
            position: Int,
            convertView: View?,
            parent: ViewGroup?
        ): View {
            val row = convertView
                ?: activity.layoutInflater.inflate(R.layout.item_device, parent, false)

            val device = activity.deviceItems[position]

            val name = (device.deviceName ?: "")
                .ifBlank { device.deviceAddress ?: "" }

            row.findViewById<TextView>(R.id.txtDeviceName).text = name
            row.findViewById<TextView>(R.id.txtDeviceStatus).text =
                "কাছাকাছি পাওয়া গেছে"

            row.findViewById<View>(R.id.btnConnectDevice).setOnClickListener {
                activity.connectTo(device)
            }

            return row
        }
    }

    list.adapter = adapter

    deviceRefresh = {
        adapter.notifyDataSetChanged()

        val has = deviceItems.isNotEmpty()

        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility =
            if (!has && !searching) View.VISIBLE else View.GONE
        spinner.visibility = if (searching) View.VISIBLE else View.GONE
    }

    v.findViewById<View>(R.id.btnDevicesBack).setOnClickListener {
        cancelAll()
    }

    v.findViewById<View>(R.id.btnStopDeviceSearch).setOnClickListener {
        cancelAll()
    }

    v.findViewById<View>(R.id.btnRefreshDevices).setOnClickListener {
        pairConnecting = false
        withPermissions { discover() }
    }

    v.findViewById<View>(R.id.btnDevicesScanQr).setOnClickListener {
        scanQr()
    }

    setScreen("devices", v)
    applyStatus()
    deviceRefresh?.invoke()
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

    val v = inflateScreen(R.layout.activity_transfer)

    tTitle = v.findViewById(R.id.txtTransferTitle)
    tNote = v.findViewById(R.id.txtTransferSubtitle)
    tStatus = v.findViewById(R.id.txtTransferStatus)
    tPercent = v.findViewById(R.id.txtTransferPercent)
    tProgress = v.findViewById(R.id.transferCircularProgress)
    tFiles = v.findViewById(R.id.txtTransferFileCount)
    tName = v.findViewById(R.id.txtTransferFileName)
    tSize = v.findViewById(R.id.txtTransferSize)
    tSpeed = v.findViewById(R.id.txtTransferSpeed)

    tTitle?.text = if (sending) "ফাইল পাঠানো হচ্ছে" else "ফাইলের অপেক্ষা করছি"
    tStatus?.text = if (sending) "Sending" else "Waiting"

    v.findViewById<View>(R.id.btnTransferBack).setOnClickListener {
        if (sendingNow || receivingNow || sendingId != null) {
            confirmCancel()
        } else {
            showHome()
        }
    }

    v.findViewById<View>(R.id.btnCancelTransfer).setOnClickListener {
        confirmCancel()
    }

    setScreen("transfer", v)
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
        val percent = if (total > 0) {
            (done * 100 / total).toInt().coerceIn(0, 100)
        } else {
            0
        }

        val finished = total > 0 && done >= total

        tProgress?.progress = percent
        tPercent?.text = "$percent%"
        tFiles?.text = files
        tSize?.text = "${sizeText(done)} / ${sizeText(total)}"
        tName?.text = name

        val left = if (speed > 0.05 && total > done) {
            ((total - done) / 1048576.0 / speed).toLong()
        } else {
            0L
        }

        tSpeed?.text = "গতি: " + "%.1f MB/s".format(speed) +
            (if (left > 0) " • বাকি ~" + secText(left) else "")

        tTitle?.text = when {
            finished -> "✅ সম্পন্ন"
            sending -> "ফাইল পাঠানো হচ্ছে"
            else -> "ফাইল গ্রহণ করা হচ্ছে"
        }

        tStatus?.text = when {
            finished -> "Done"
            sending -> "Sending"
            else -> "Receiving"
        }
    }
}
