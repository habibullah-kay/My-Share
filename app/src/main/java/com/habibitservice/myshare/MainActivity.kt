package com.habibitservice.myshare

import android.Manifest.permission.*
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.location.LocationManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.webkit.MimeTypeMap
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity() {

    internal val appTitle = "My Share"
    internal val client by lazy { Nearby.getConnectionsClient(this) }
    internal val serviceId = "com.habibitservice.myshare"
    internal val port = 8988
    internal val folderName = "My Share"
    internal val resumeHint = "আবার সংযোগ করে Send চাপলে যেখানে থেমেছিল সেখান থেকে চলবে"

    internal val prefs by lazy {
        getSharedPreferences("settings", MODE_PRIVATE)
    }

    internal val hasDirect by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }

    internal var useDirect = true

    internal lateinit var host: FrameLayout
    internal lateinit var overlay: FrameLayout

    internal var screen = ""
    internal var role = 0

    @Volatile
    internal var lastMessage = ""

    internal val thumbs = LruCache<String, Bitmap>(120)
    internal val pool = Executors.newFixedThreadPool(4)

    internal var homeTitle: TextView? = null
    internal var homeSub: TextView? = null
    internal var radarSub: TextView? = null
    internal var peersBox: LinearLayout? = null

    internal var tTitle: TextView? = null
    internal var tFiles: TextView? = null
    internal var tSize: TextView? = null
    internal var tSpeed: TextView? = null
    internal var tDone: TextView? = null
    internal var tLeft: TextView? = null
    internal var tName: TextView? = null
    internal var tNote: TextView? = null
    internal var tBar: Bar? = null

    internal var selectReload: (() -> Unit)? = null
    internal var selectRefresh: (() -> Unit)? = null

    internal var pending: (() -> Unit)? = null

    internal val picked = LinkedHashMap<String, Item>()

    @Volatile
    internal var items: List<Item> = emptyList()

    @Volatile
    internal var sendingNow = false

    @Volatile
    internal var receivingNow = false

    @Volatile
    internal var failNote = ""

    // Nearby
    internal var endpoint: String? = null
    internal var sendingId: Long? = null
    internal var nearbyQueue = mutableListOf<Item>()
    internal var nearbyTotal = 0
    internal var nearbyDone = 0
    internal var nearbyTotalBytes = 0L
    internal var nearbyDoneBytes = 0L
    internal var nearbyLastSpeed = 0.0

    internal val names = mutableMapOf<Long, String>()
    internal val incoming = mutableMapOf<Long, Payload>()
    internal val done = mutableSetOf<Long>()
    internal val startTimes = mutableMapOf<Long, Long>()

    // Wi-Fi Direct
    internal var p2p: WifiP2pManager? = null
    internal var channel: WifiP2pManager.Channel? = null
    internal var receiverRegistered = false
    internal var searching = false

    @Volatile
    internal var linking = false

    @Volatile
    internal var socket: Socket? = null

    @Volatile
    internal var serverSocket: ServerSocket? = null

    @Volatile
    internal var dataOut: DataOutputStream? = null

    @Volatile
    internal var ackLatch: CountDownLatch? = null

    @Volatile
    internal var offsetLatch: CountDownLatch? = null

    @Volatile
    internal var ackOk = false

    @Volatile
    internal var offsetValue = 0L

    internal val sendLock = Any()

    internal val p2pReceiver = object : BroadcastReceiver() {

        override fun onReceive(context: Context, intent: Intent) {

            if (!useDirect) return

            when (intent.action) {

                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {

                    val state = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        -1
                    )

                    if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        show("Wi-Fi চালু করুন")
                    }
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    loadPeers()
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    checkConnection()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#0A4B27")
        window.navigationBarColor = Color.parseColor("#0A4B27")

        useDirect = hasDirect && prefs.getBoolean("direct", true)

        Thread {
            File(cacheDir, "outbox").deleteRecursively()
            cleanOldPartials()
        }.start()

        setContentView(R.layout.activity_main)

        host = findViewById(R.id.mainHost)
        overlay = findViewById(R.id.mainOverlay)

        showHome()

        if (hasDirect) {

            p2p = getSystemService(
                Context.WIFI_P2P_SERVICE
            ) as? WifiP2pManager

            channel = p2p?.initialize(this, mainLooper, null)

            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }

            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(
                    p2pReceiver,
                    filter,
                    Context.RECEIVER_EXPORTED
                )
            } else {
                registerReceiver(p2pReceiver, filter)
            }

            receiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        selectReload?.invoke()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {

        when (screen) {

            "home" -> super.onBackPressed()

            "radar" -> cancelAll()

            "transfer" -> {
                if (sendingNow || receivingNow || sendingId != null) {
                    confirmCancel()
                } else {
                    showHome()
                }
            }

            else -> showHome()
        }
    }

    // Permissions

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {

        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == 3) {

            if (grantResults.any {
                    it == PackageManager.PERMISSION_GRANTED
                }
            ) {
                buildSelect()
            } else {
                Toast.makeText(
                    this,
                    "ফাইল দেখার অনুমতি Allow করুন",
                    Toast.LENGTH_LONG
                ).show()
            }

            return
        }

        if (
            grantResults.isNotEmpty() &&
            grantResults.all {
                it == PackageManager.PERMISSION_GRANTED
            }
        ) {
            pending?.invoke()
        } else {
            show("সব পারমিশন Allow করুন")
        }

        pending = null
    }

    // Reset and start

    @SuppressLint("MissingPermission")
    internal fun fullReset() {

        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()

        endpoint = null
        sendingId = null
        nearbyQueue.clear()
        nearbyDone = 0
        searching = false

        peersBox?.removeAllViews()

        val manager = p2p
        val currentChannel = channel

        if (manager != null && currentChannel != null) {

            try {
                manager.stopPeerDiscovery(currentChannel, null)
            } catch (_: Exception) {
            }

            try {
                manager.cancelConnect(currentChannel, null)
            } catch (_: Exception) {
            }
        }

        linkLost(false)
    }

    internal fun receive() {

        if (!locationReady()) return

        role = 2
        fullReset()
        lastMessage = ""

        showRadar()

        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            host.postDelayed({
                if (role == 2) directWait()
            }, 800)
        } else {
            nearbyReceive()
        }
    }

    internal fun discover() {

        if (!locationReady()) return

        fullReset()

        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            host.postDelayed({
                if (role == 1 || role == 3) directSearch()
            }, 800)
        } else {
            nearbyDiscover()
        }
    }

    internal fun scanDevices() {

        role = 3

        lastMessage = ""

        withPermissions {
            showRadar()
            discover()
        }
    }

    internal fun startSending() {

        if (picked.isEmpty()) {
            Toast.makeText(
                this,
                "আগে কিছু বাছাই করুন",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        items = picked.values.toList()
        role = 1

        if (isReady()) {
            sendFile()
        } else {
            withPermissions {
                lastMessage = ""
                showRadar()
                discover()
            }
        }
    }

    internal fun onConnected() {

        searching = false
        peersBox?.removeAllViews()

        when {

            role == 1 && items.isNotEmpty() -> {
                sendFile()
            }

            role == 2 -> {
                beginTransfer(false)
                show("সংযোগ হয়েছে ✅ প্রেরকের ফাইলের অপেক্ষা করছি...")
            }

            else -> {
                lastMessage = ""
                showHome()
                show("সংযোগ হয়েছে ✅ এবার Send চাপুন")
            }
        }
    }

    // File picker configuration

    internal val docExts = listOf(
        "pdf", "doc", "docx", "xls", "xlsx",
        "ppt", "pptx", "txt", "csv", "rtf",
        "odt", "ods", "odp", "epub", "zip",
        "rar", "7z"
    )

    // System file picker

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {

        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != 2 || resultCode != RESULT_OK) return

        val uris = mutableListOf<Uri>()
        val clip = data?.clipData

        if (clip != null) {

            for (i in 0 until clip.itemCount) {
                uris += clip.getItemAt(i).uri
            }

        } else {

            data?.data?.let {
                uris += it
            }
        }

        for (uri in uris) {
            picked[uri.toString()] = Item(
                uri,
                fileName(uri),
                fileSize(uri),
                fileModified(uri)
            )
        }

        selectRefresh?.invoke()
    }

    // Nearby payload callback

    internal val payloads = object : PayloadCallback() {

        override fun onPayloadReceived(
            id: String,
            payload: Payload
        ) {

            if (payload.type == Payload.Type.BYTES) {

                val parts = String(payload.asBytes()!!).split(
                    "|",
                    limit = 2
                )

                val fileId = parts[0].toLong()
                names[fileId] = parts[1]

                saveIfReady(fileId)

            } else if (payload.type == Payload.Type.FILE) {

                incoming[payload.id] = payload

                if (screen != "transfer") {
                    beginTransfer(false)
                }

                show("ফাইল আসছে...")
            }
        }

        override fun onPayloadTransferUpdate(
            id: String,
            update: PayloadTransferUpdate
        ) {

            val fileId = update.payloadId
            val sending = fileId == sendingId

            if (!sending && fileId !in incoming) return

            val now = SystemClock.elapsedRealtime()
            val start = startTimes.getOrPut(fileId) { now }
            val seconds = maxOf((now - start) / 1000.0, 0.5)

            val moved = update.bytesTransferred
            val speed = moved / 1048576.0 / seconds

            when (update.status) {

                PayloadTransferUpdate.Status.IN_PROGRESS -> {

                    if (sending) {

                        val current = nearbyQueue
                            .firstOrNull()
                            ?.name ?: ""

                        updateTransfer(
                            true,
                            fmtFiles(nearbyTotal),
                            nearbyTotalBytes,
                            nearbyDoneBytes + moved,
                            speed,
                            "(${nearbyDone + 1}/$nearbyTotal) $current"
                        )

                    } else {

                        updateTransfer(
                            false,
                            "1 ফাইল",
                            update.totalBytes,
                            moved,
                            speed,
                            names[fileId] ?: ""
                        )
                    }
                }

                PayloadTransferUpdate.Status.SUCCESS -> {

                    startTimes.remove(fileId)

                    if (sending) {

                        val finished = nearbyQueue.firstOrNull()

                        if (finished != null) {

                            nearbyQueue.removeAt(0)
                            items = items - finished

                            nearbyDoneBytes += maxOf(
                                finished.size,
                                0L
                            )

                            addHistory(
                                finished.name,
                                finished.size,
                                true
                            )
                        }

                        nearbyDone++
                        nearbyLastSpeed = speed
                        sendingId = null

                        sendNextNearby()

                    } else {

                        done += fileId
                        saveIfReady(fileId)
                    }
                }

                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {

                    startTimes.remove(fileId)

                    if (sending) {
                        sendFailed("পাঠানো ব্যর্থ")
                    } else {
                        show("গ্রহণ ব্যর্থ")
                    }
                }
            }
        }
    }

    // Nearby connection lifecycle

    internal val connection = object : ConnectionLifecycleCallback() {

        override fun onConnectionInitiated(
            id: String,
            info: ConnectionInfo
        ) {

            AlertDialog.Builder(this@MainActivity)
                .setTitle("${info.endpointName} এর সাথে যুক্ত হবেন?")
                .setMessage(
                    "দুই ফোনে কোড মিলিয়ে নিন: ${info.authenticationDigits}"
                )
                .setCancelable(false)
                .setPositiveButton("হ্যাঁ") { _, _ ->
                    client.acceptConnection(id, payloads)
                }
                .setNegativeButton("না") { _, _ ->
                    client.rejectConnection(id)
                }
                .show()
        }

        override fun onConnectionResult(
            id: String,
            result: ConnectionResolution
        ) {

            if (result.status.isSuccess) {

                client.stopAdvertising()
                client.stopDiscovery()

                endpoint = id
                onConnected()

            } else {
                show("সংযোগ হয়নি, আবার চেষ্টা করুন")
            }
        }

        override fun onDisconnected(id: String) {

            endpoint = null
            sendingId = null

            show("সংযোগ বিচ্ছিন্ন")
        }
    }

    // Nearby discovery callback

    internal val discovery = object : EndpointDiscoveryCallback() {

        override fun onEndpointFound(
            id: String,
            info: DiscoveredEndpointInfo
        ) {

            client.stopDiscovery()

            val options = ConnectionOptions.Builder()
                .setConnectionType(ConnectionType.DISRUPTIVE)
                .build()

            client.requestConnection(
                Build.MODEL,
                id,
                connection,
                options
            ).addOnFailureListener {
                show("সমস্যা: ${it.message}")
            }
        }

        override fun onEndpointLost(id: String) {
        }
    }

    override fun onDestroy() {

        try {
            client.stopAllEndpoints()
        } catch (_: Exception) {
        }

        client.stopAdvertising()
        client.stopDiscovery()

        try {
            socket?.close()
        } catch (_: Exception) {
        }

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }

        val manager = p2p
        val currentChannel = channel

        if (manager != null && currentChannel != null) {
            try {
                manager.removeGroup(currentChannel, null)
            } catch (_: Exception) {
            }
        }

        if (receiverRegistered) {
            try {
                unregisterReceiver(p2pReceiver)
            } catch (_: Exception) {
            }
        }

        pool.shutdownNow()

        super.onDestroy()
    }
}
