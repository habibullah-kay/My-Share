package com.habibitservice.myshare

import android.app.AlertDialog
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// UI render throttle: progress callbacks may arrive far more often
// than the screen needs; rendering is capped so it never throttles
// the transfer itself.
internal var lastUiRenderMs = 0L

// ---------- General helpers ----------

internal fun MainActivity.clearRefs() {
    homeTitle = null
    homeSub = null
    radarSub = null
    qrImage = null
    radarView = null

    tTitle = null
    tStatus = null
    tCurrentPercent = null
    tOverallPercent = null
    tGaugeCurrent = null
    tGaugeOverall = null
    tCurrentSpeed = null
    tCurrentEta = null
    tCurrentSize = null
    tOverallSpeed = null
    tOverallEta = null
    tOverallSize = null
    tQueueList = null
    renderedQueueVersion = -1
    queueRowViews.clear()
    tNote = null
    tPause = null

    selectReload = null
    audioReload = null
    selectRefresh = null
    selectBack = null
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
        root?.setBackgroundResource(R.drawable.bg_radar_screen)
    } else {
        root?.setBackgroundColor(getColor(R.color.background))
    }
}

internal fun MainActivity.show(message: String) {
    lastMessage = message
    if (TransferSession.active) TransferSession.message = message

    if (Looper.myLooper() == Looper.getMainLooper()) {
        applyStatus()
    } else {
        runOnUiThread { applyStatus() }
    }
}

internal fun MainActivity.applyStatus() {
    refreshHome()

    // One status line only: on the radar screen the title is
    // the status ("Waiting for the sender…" appears once, with
    // no duplicated instruction line under it); status changes
    // such as phone found / connecting replace that same line.
    radarSub?.text = when {
        screen == "radar" && lastMessage.startsWith("Waiting for the sender") ->
            "Waiting for the sender…"
        screen == "radar" && lastMessage.isNotEmpty() ->
            lastMessage.substringBefore("\n")
        screen == "radar" -> "Waiting for the sender…"
        lastMessage.isNotEmpty() -> lastMessage
        role == 2 -> "Waiting for the sender…"
        else -> "Check My Share is open on the other phone too"
    }

    if (lastMessage.isNotEmpty()) {
        tNote?.text = lastMessage
    }
}

internal fun MainActivity.refreshHome() {
    // Home shows no connection/mode status text (removed at the
    // user's request); status lives on the radar/transfer screens.
}

// File-type icons live in AppIcons.kt: fileIcon(name).

// ---------- Home ----------

internal fun MainActivity.showHome() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_home)

    // Keep Send/Receive around the upper-middle on tall phones,
    // midway between the original and over-lowered positions.
    // Short screens get almost no extra space and simply scroll.
    val metrics = resources.displayMetrics
    val screenHeightDp = metrics.heightPixels / metrics.density
    // +53dp replaces the removed "Ready to share" text block so
    // Send/Receive keep their midway height.
    val spacerDp = ((screenHeightDp - 620f) * 0.07f)
        .coerceIn(2f, 26f) + 53f
    val spacer = v.findViewById<View>(R.id.homeHeroSpacer)
    val spacerParams = spacer.layoutParams
    spacerParams.height = dp(spacerDp.toInt())
    spacer.layoutParams = spacerParams

    v.findViewById<View>(R.id.btnSend).setOnClickListener {
        openSelect()
    }

    v.findViewById<View>(R.id.btnReceive).setOnClickListener {
        role = 2
        beginAutoTransport()
        withPermissions { receive() }
    }

    v.findViewById<View>(R.id.btnScan).setOnClickListener {
        scanQr()
    }

    v.findViewById<View>(R.id.btnSeeAllHistory).setOnClickListener {
        showHistory()
    }

    // Recent transfers under Send/Receive (newest first, capped);
    // tapping a row opens the full history screen.
    val historyList =
        v.findViewById<LinearLayout>(R.id.layoutHomeHistory)
    val historyEmpty =
        v.findViewById<View>(R.id.layoutHomeHistoryEmpty)
    val records = readHistory().take(20)

    historyList.removeAllViews()
    for (record in records) {
        val row = layoutInflater.inflate(
            R.layout.item_history, historyList, false
        )
        bindHistoryRow(row, record)
        row.setOnClickListener { openHistoryRecord(record) }
        historyList.addView(row)
    }

    historyList.visibility =
        if (records.isEmpty()) View.GONE else View.VISIBLE
    historyEmpty.visibility =
        if (records.isEmpty()) View.VISIBLE else View.GONE

    bindAdBanner(v)

    setScreen("home", withBottomBar(v, "home"))
    applyStatus()
}

// "Today, 9:05 AM" / "Yesterday, 6:20 PM" / "12/12/2026, 6:20 PM"
internal fun historyTimeText(time: Long): String {
    val dayMs = 24L * 60 * 60 * 1000
    val startOfToday = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val clock = SimpleDateFormat("h:mm a", Locale.getDefault())
        .format(Date(time))

    return when {
        time >= startOfToday -> "Today, $clock"
        time >= startOfToday - dayMs -> "Yesterday, $clock"
        else -> SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            .format(Date(time)) + ", " + clock
    }
}

// Shared history row binding for the home list and the full
// history screen, matching the confirmed mockup row.
internal fun MainActivity.bindHistoryRow(
    row: View,
    record: TransferRecord
) {
    row.findViewById<TextView>(R.id.txtHistoryIcon).text =
        queueTypeLabel(record.name)

    row.findViewById<TextView>(R.id.txtHistoryName).text = record.name

    row.findViewById<TextView>(R.id.txtHistoryDetails).text =
        sizeText(record.size) + " • " + historyTimeText(record.time)

    val direction =
        row.findViewById<TextView>(R.id.txtHistoryDirection)
    if (record.sent) {
        direction.text = "Sent"
        direction.setAppIconStart(AppIcon.ARROW_UP, 12, "#B23E24")
        direction.setBackgroundResource(R.drawable.bg_pill_sent)
        direction.setTextColor(
            android.graphics.Color.parseColor("#B23E24")
        )
    } else {
        direction.text = "Received"
        direction.setAppIconStart(AppIcon.ARROW_DOWN, 12, "#FFFFFF")
        direction.setBackgroundResource(R.drawable.bg_pill_received)
        direction.setTextColor(
            android.graphics.Color.WHITE
        )
    }
}

// ---------- Settings, History, About ----------

internal fun MainActivity.showSettings() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_settings)

    v.findViewById<TextView>(R.id.txtSaveLocation).text =
        saveLocationSubtitle()

    val saveFolderRow = v.findViewById<View>(R.id.settingSaveFolder)
    saveFolderRow.setOnClickListener {
        chooseSaveLocation()
    }
    saveFolderRow.setOnLongClickListener {
        resetSaveLocation()
    }

    val versionName = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }
    v.findViewById<TextView>(R.id.txtUpdateVersion).text =
        "Version $versionName"
    v.findViewById<View>(R.id.settingCheckUpdate).setOnClickListener {
        checkForUpdates(manual = true)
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

    v.findViewById<View>(R.id.settingCrashLog).setOnClickListener {
        showCrashLog()
    }

    bindExtraSettings(v)

    setScreen("settings", withBottomBar(v, "menu"))
}

internal fun MainActivity.showHistory() {
    historyFromHome = screen == "home"
    clearRefs()

    val v = inflateScreen(R.layout.activity_history)
    val list = v.findViewById<ListView>(R.id.listHistory)
    val empty = v.findViewById<View>(R.id.layoutHistoryEmpty)

    val activity = this
    var records = readHistory()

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

            activity.bindHistoryRow(row, records[position])

            return row
        }
    }

    list.adapter = adapter
    list.setOnItemClickListener { _, _, position, _ ->
        records.getOrNull(position)?.let { openHistoryRecord(it) }
    }

    fun refresh() {
        records = readHistory()
        adapter.notifyDataSetChanged()

        val has = records.isNotEmpty()
        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (has) View.GONE else View.VISIBLE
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


    setScreen("about", v)
}

// ---------- Receive (Radar and QR) ----------

internal fun MainActivity.showRadar() {
    clearRefs()

    val v = inflateScreen(R.layout.activity_radar)

    // Radar from the confirmed mockup, slightly smaller than
    // before and capped by both screen dimensions so the
    // bigger QR card remains reachable by scrolling.
    val container = v.findViewById<FrameLayout>(R.id.radarContainer)
    val metrics = resources.displayMetrics
    val size = minOf(
        dp(208),
        (metrics.widthPixels * 0.60f).toInt(),
        (metrics.heightPixels * 0.27f).toInt()
    ).coerceAtLeast(dp(168))
    val params = container.layoutParams
    params.width = size
    params.height = size
    container.layoutParams = params

    v.findViewById<TextView>(R.id.radarMode).text =
        if (useDirect) "Wi-Fi Direct" else "Nearby"

    val radar = v.findViewById<RadarView>(R.id.radarAnimation)
    radar.darkTheme = true
    radar.sweeping = true
    radarView = radar

    // Single status line: the title carries the status.
    radarSub = v.findViewById(R.id.radarTitle)

    val nameLine = v.findViewById<TextView>(R.id.radarDeviceName)
    nameLine.text = "Your phone name: ${deviceName()}"
    nameLine.visibility = View.VISIBLE

    v.findViewById<View>(R.id.qrCard).visibility = View.VISIBLE
    qrImage = v.findViewById(R.id.imgQr)

    // Height-aware fit (preview31): fixed parts (header,
    // title, name pill, card padding/label, margins,
    // Cancel) take about 410dp; radar 200 + QR 232 = 432.
    // Shrink both together, keeping ratio, so the whole
    // receive page fits one screen with no scrolling on
    // short phones too. Width caps the QR card as well.
    val heightDp = resources.displayMetrics.heightPixels /
        resources.displayMetrics.density
    val widthDp = resources.displayMetrics.widthPixels /
        resources.displayMetrics.density
    val fitScale = minOf(
        ((heightDp - 410f) / 432f),
        (widthDp - 76f) / 232f
    ).coerceIn(0.45f, 1f)
    v.findViewById<View>(R.id.radarContainer)?.layoutParams =
        LinearLayout.LayoutParams(
            dp((200f * fitScale).toInt()),
            dp((200f * fitScale).toInt())
        ).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = dp(14)
        }
    qrImage?.layoutParams = LinearLayout.LayoutParams(
        dp((232f * fitScale).toInt()),
        dp((232f * fitScale).toInt())
    )
    if (fitScale < 0.85f) {
        (radarSub as? TextView)?.textSize = 22f
    }


    // Receive Cancel is text only (no cross icon, user's call).
    v.findViewById<View>(R.id.btnRadarCancel).setOnClickListener {
        cancelAll()
    }

    setScreen("radar", v)
    refreshRadarPeers()
    applyStatus()
    refreshQr()
}

/**
 * Pushes the currently found phones onto the radar as blips:
 * the Wi-Fi Direct device list on the send search screen,
 * otherwise the names reported by discovery/connection events
 * (Nearby endpoint, or Direct peers seen while receiving).
 */
internal fun MainActivity.refreshRadarPeers() {
    val radar = radarView ?: return
    radar.peers = when {
        screen == "devices" && deviceItems.isNotEmpty() ->
            deviceItems.map {
                RadarPeer(
                    (it.deviceName ?: "").ifBlank { it.deviceAddress ?: "" }
                )
            }
        else -> foundPeerNames.map { RadarPeer(it) }
    }
}

// ---------- Send (nearby device list) ----------

internal fun MainActivity.showDevices() {
    clearRefs()

    deviceItems = emptyList()

    val v = inflateScreen(R.layout.activity_devices)
    val list = v.findViewById<ListView>(R.id.listDevices)
    val empty = v.findViewById<View>(R.id.layoutNoDevices)
    val radar = v.findViewById<RadarView>(R.id.deviceRadar)
    radar.darkTheme = false
    radarView = radar
    // Tapping a blip does exactly what tapping the device in
    // the list does.
    radar.onPeerTap = { index ->
        deviceItems.getOrNull(index)?.let { connectTo(it) }
    }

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
                "Found nearby"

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
        radar.sweeping = searching
        refreshRadarPeers()
    }


    v.findViewById<View>(R.id.btnStopDeviceSearch).setOnClickListener {
        cancelAll()
    }

    v.findViewById<View>(R.id.btnRefreshDevices).setOnClickListener {
        pairConnecting = false
        withPermissions { discover() }
    }

    v.findViewById<TextView>(R.id.btnDevicesScanQr).apply {
        setAppIconStart(AppIcon.CAMERA, 19, "#FFFFFF")
    }
    v.findViewById<View>(R.id.btnDevicesScanQr).setOnClickListener {
        scanQr()
    }

    setScreen("devices", v)
    applyStatus()
    deviceRefresh?.invoke()
}

internal fun MainActivity.cancelAll() {
    role = 0
    fullReset()
    clearPairing()
    lastMessage = ""
    showHome()
}

internal fun MainActivity.confirmCancel() {
    AlertDialog.Builder(this)
        .setTitle("Disconnect?")
        .setMessage(
            "The current transfer will stop. You can also minimise the app instead: the transfer keeps running in the background. In Wi-Fi Direct mode, sending again will continue from where it stopped."
        )
        .setPositiveButton("Close") { _, _ ->
            cancelAll()
            show("Disconnected")
        }
        .setNegativeButton("No", null)
        .show()
}
