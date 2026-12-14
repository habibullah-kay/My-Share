package com.habibitservice.myshare

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class MainActivity : Activity() {

    internal val appTitle = TransferConfig.APP_NAME
    internal val client by lazy { Nearby.getConnectionsClient(this) }
    internal val serviceId = TransferConfig.SERVICE_ID
    internal val port = TransferConfig.DIRECT_PORT
    internal val folderName = TransferConfig.SAVE_FOLDER
    internal val resumeHint = TransferConfig.RESUME_MESSAGE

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

    // 0 = কিছু না, 1 = পাঠাচ্ছি, 2 = নিচ্ছি, 3 = শুধু সংযোগ
    internal var role = 0

    @Volatile
    internal var lastMessage = ""

    internal val thumbs = LruCache<String, Bitmap>(120)
    internal val pool = Executors.newFixedThreadPool(4)

    // Screen references
    internal var homeTitle: TextView? = null
    internal var homeSub: TextView? = null
    internal var radarSub: TextView? = null
    internal var qrImage: ImageView? = null

    internal var tTitle: TextView? = null
    internal var tStatus: TextView? = null
    internal var tPercent: TextView? = null
    internal var tProgress: ProgressBar? = null
    internal var tFiles: TextView? = null
    internal var tSize: TextView? = null
    internal var tSpeed: TextView? = null
    internal var tName: TextView? = null
    internal var tNote: TextView? = null

    internal var selectReload: (() -> Unit)? = null
    internal var selectRefresh: (() -> Unit)? = null

    // Wi-Fi Direct ডিভাইস তালিকা (Devices পর্দার জন্য)
    internal var deviceItems: List<WifiP2pDevice> = emptyList()
    internal var deviceRefresh: (() -> Unit)? = null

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

    // QR pairing (receiver side)
    internal var qrId = ""
    internal var qrSecret = ""
    internal var expectedProof = ""

    @Volatile
    internal var awaitingProof = false

    internal var ownP2pName = ""
    internal var ownP2pAddress = ""

    // QR pairing (sender side)
    internal var pairId = ""
    internal var pairSecret = ""
    internal var pairName = ""
    internal var pairAddr = ""
    internal var pairConnecting = false
    internal var proofToSend = ""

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

    internal val payloads: PayloadCallback by lazy { createPayloadCallback() }
    internal val connection: ConnectionLifecycleCallback by lazy { createConnectionCallback() }
    internal val discovery: EndpointDiscoveryCallback by lazy { createDiscoveryCallback() }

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

                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    rememberOwn(deviceFrom(intent))
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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

            val filter = IntentFilter()
            filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)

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

        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        selectReload?.invoke()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {

        when (screen) {

            "home" -> super.onBackPressed()

            "radar", "devices" -> cancelAll()

            "about", "history" -> showSettings()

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

    internal fun isReady(): Boolean =
        if (useDirect) dataOut != null else endpoint != null

    // Reset and start

    internal fun fullReset() {

        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()

        endpoint = null
        sendingId = null
        nearbyQueue.clear()
        nearbyDone = 0
        searching = false

        deviceItems = emptyList()
        deviceRefresh?.invoke()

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

        qrId = randomText(6)
        qrSecret = randomText(16)
        expectedProof = ""
        awaitingProof = false

        showRadar()

        if (useDirect) {
            readOwnDevice()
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
        searching = true
        deviceRefresh?.invoke()

        if (useDirect) {
            show("প্রস্তুত হচ্ছে...")
            host.postDelayed({
                if (role == 1 || role == 3) directSearch()
            }, 800)
        } else {
            nearbyDiscover()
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
                clearPairing()
                lastMessage = ""
                showDevices()
                discover()
            }
        }
    }

    internal fun onConnected() {

        searching = false
        clearPairing()
        deviceItems = emptyList()
        deviceRefresh?.invoke()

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

    // System file picker result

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
