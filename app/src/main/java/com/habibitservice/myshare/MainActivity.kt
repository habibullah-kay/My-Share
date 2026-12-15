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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Button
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
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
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

    // Automatic transport: Wi-Fi Direct is tried first (fast
    // path); if it cannot start or finds nobody, the same flow
    // falls back to Nearby Connections on its own. There is no
    // user-facing mode choice.
    internal var useDirect = true
    internal var autoFallbackUsed = false
    internal var autoAttempt = 0

    internal lateinit var host: FrameLayout
    internal lateinit var overlay: FrameLayout

    internal var screen = ""

    // History can be opened from home or settings; back returns
    // to wherever it was opened from.
    internal var historyFromHome = false

    // 0 = idle, 1 = sending, 2 = receiving, 3 = connected only
    internal var role = 0

    @Volatile
    internal var lastMessage = ""

    // Thumbnail cache capped by bytes (24 MB), not entry count,
    // so grid-sized bitmaps cannot grow it without bound.
    internal val thumbs = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.byteCount / 1024
    }
    internal val pool = Executors.newFixedThreadPool(4)

    // Screen references
    internal var homeTitle: TextView? = null
    internal var homeSub: TextView? = null
    internal var radarSub: TextView? = null
    internal var qrImage: ImageView? = null

    // Radar search visual (receive + send device search) and
    // the phones found on it, by display name.
    internal var radarView: RadarView? = null
    internal val foundPeerNames = mutableListOf<String>()

    internal var tTitle: TextView? = null
    internal var tStatus: TextView? = null
    internal var tCurrentPercent: TextView? = null
    internal var tOverallPercent: TextView? = null
    internal var tGaugeCurrent: HalfCircleGauge? = null
    internal var tGaugeOverall: HalfCircleGauge? = null
    internal var tCurrentSpeed: TextView? = null
    internal var tCurrentEta: TextView? = null
    internal var tCurrentSize: TextView? = null
    internal var tOverallSpeed: TextView? = null
    internal var tOverallEta: TextView? = null
    internal var tOverallSize: TextView? = null
    internal var tQueueList: LinearLayout? = null
    internal var renderedQueueVersion: Int = -1
    internal val queueRowViews = mutableMapOf<Int, View>()
    internal var tNote: TextView? = null
    internal var tPause: Button? = null

    internal var selectReload: (() -> Unit)? = null
    internal var selectRefresh: (() -> Unit)? = null

    // Returns true when the select screen handled Back itself
    // (closing an open folder instead of leaving the screen).
    internal var selectBack: (() -> Boolean)? = null

    // Wi-Fi Direct device list (for the Devices screen)
    internal var deviceItems: List<WifiP2pDevice> = emptyList()
    internal var deviceRefresh: (() -> Unit)? = null

    internal var pending: (() -> Unit)? = null

    // Direct system panel/dialog: the flow to continue after
    // the user fixes the switch/permission, what was opened,
    // and a guard against opening it twice or looping it.
    internal var pendingNeedAction: (() -> Unit)? = null
    internal var pendingNeedKind: NeedKind? = null
    internal var needAwaitingReturn = false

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
    internal var nearbyQueueIndices = mutableListOf<Int>()
    internal var nearbyRemovingCurrentIndex: Int = -1
    internal var nearbyManifestSent: Boolean = false
    internal val nearbyIncomingIndices = mutableMapOf<Long, Int>()
    internal var nearbyTotal = 0
    internal var nearbyDone = 0
    internal var nearbyTotalBytes = 0L
    internal var nearbyDoneBytes = 0L
    internal var nearbyLastSpeed = 0.0

    internal var nearbyReceiveTotalFiles = 0
    internal var nearbyReceiveTotalBytes = 0L
    internal var nearbyReceiveCompletedFiles = 0
    internal var nearbyReceiveCompletedBytes = 0L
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
    internal var ackCode = 0

    @Volatile
    internal var offsetValue = 0L

    internal val sendLock = Any()

    // Parallel Direct data channels (extra sockets beside the control
    // socket) and peer protocol version from the hello handshake.
    @Volatile
    internal var dataChannels: List<SocketChannel> = emptyList()

    internal val dataChannelMap = ConcurrentHashMap<Int, SocketChannel>()

    @Volatile
    internal var serverChannel: ServerSocketChannel? = null

    @Volatile
    internal var peerVersion = 1

    @Volatile
    internal var helloLatch: CountDownLatch? = null

    @Volatile
    internal var rangesLatch: CountDownLatch? = null

    @Volatile
    internal var rangesValue: LongArray = LongArray(0)

    @Volatile
    internal var deltaBlockSize = 0

    @Volatile
    internal var deltaBlockHashes: List<ByteArray> = emptyList()

    // Pause / cancel / reconnect bookkeeping
    @Volatile
    internal var intentionalStop = false

    @Volatile
    internal var nearbyPaused = false

    internal var batteryWarningShown = false
    internal var notifAsked = false
    internal var lastDirectDevice: WifiP2pDevice? = null
    internal var directRetryQueue: List<Item> = emptyList()
    internal var directRetryAttempts = 0
    internal var directQueueTotalFiles = 0
    internal var directQueueTotalBytes = 0L
    internal var directQueueCompletedFiles = 0
    internal var directQueueCompletedBytes = 0L
    internal var directQueueIndices: List<Int> = emptyList()
    internal var directRetryIndices: List<Int> = emptyList()
    @Volatile internal var directCurrentQueueIndex: Int = -1
    @Volatile internal var directCancelCurrentIndex: Int = -1
    internal var directActiveList: List<Item> = emptyList()
    internal var directActiveIndices: List<Int> = emptyList()
    internal var nearbyRetryAttempts = 0
    internal var lastNearbyName = ""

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
                        maybeShowWifiPanel()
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

        // Transport is automatic now; drop the old stored mode
        // choice so existing installs migrate cleanly.
        prefs.edit().remove("direct").apply()
        useDirect = hasDirect

        Thread {
            File(cacheDir, "outbox").deleteRecursively()
            cleanOldPartials()
        }.start()

        setContentView(R.layout.activity_main)

        host = findViewById(R.id.mainHost)
        overlay = findViewById(R.id.mainOverlay)

        // Predictive back (Android 13+): route to the same logic
        // as the legacy onBackPressed override.
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) { handleBack() }
        }

        showHome()
        registerTransferControls()

        // Quiet update check, at most once a day; silent when
        // offline or no release exists yet.
        host.postDelayed({
            if (screen == "home" && !TransferSession.active) {
                checkForUpdates(manual = false)
            }
        }, 1500)

        // If a transfer is still running (activity was destroyed and
        // recreated, or reopened from the notification), rebind the UI
        // to the live session instead of starting from home.
        if (TransferSession.active) {
            if (role == 0) role = if (TransferSession.sending) 1 else 2
            beginTransfer(TransferSession.sending)
            refreshTransferUi(TransferSession.sending, force = true)
            if (TransferSession.message.isNotEmpty()) {
                show(TransferSession.message)
            }
        }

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
        onNeedReturn()
        selectReload?.invoke()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {

        when (screen) {

            "home" -> finish()

            "radar", "devices" -> cancelAll()

            "about" -> showSettings()

            "history" ->
                if (historyFromHome) showHome() else showSettings()

            "select" -> {
                if (selectBack?.invoke() != true) showHome()
            }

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

        if (requestCode == 4) {
            // Notification permission: denied only hides the progress
            // notification; the transfer and service still run.
            return
        }

        if (requestCode == 3) {

            if (grantResults.any {
                    it == PackageManager.PERMISSION_GRANTED
                }
            ) {
                buildSelect()
            } else {
                Toast.makeText(
                    this,
                    "Please allow file access permission",
                    Toast.LENGTH_LONG
                ).show()
            }

            return
        }

        if (needAwaitingReturn) {
            // Continue the started flow if allowed now; a plain
            // message once if still denied (no looping).
            onNeedReturn()
        } else if (
            grantResults.isNotEmpty() &&
            grantResults.all {
                it == PackageManager.PERMISSION_GRANTED
            }
        ) {
            pending?.invoke()
        } else {
            Toast.makeText(
                this,
                "Permission is still off. Allow it, then try again.",
                Toast.LENGTH_LONG
            ).show()
        }

        pending = null
    }

    internal fun isReady(): Boolean =
        if (useDirect) dataOut != null else endpoint != null

    // Reset and start

    internal fun fullReset() {

        autoAttempt++
        intentionalStop = true
        directRetryQueue = emptyList()
        directRetryAttempts = 0
        nearbyRetryAttempts = 0
        nearbyPaused = false
        if (TransferSession.active) {
            TransferSession.finish(false)
            TransferService.stop(this)
        }
        TransferSession.reset()

        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()

        endpoint = null
        sendingId = null
        nearbyQueue.clear()
        nearbyQueueIndices.clear()
        nearbyRemovingCurrentIndex = -1
        nearbyManifestSent = false
        nearbyIncomingIndices.clear()
        nearbyDone = 0
        nearbyTotal = 0
        nearbyTotalBytes = 0L
        nearbyDoneBytes = 0L
        nearbyReceiveTotalFiles = 0
        nearbyReceiveTotalBytes = 0L
        nearbyReceiveCompletedFiles = 0
        nearbyReceiveCompletedBytes = 0L
        directQueueTotalFiles = 0
        directQueueTotalBytes = 0L
        directQueueCompletedFiles = 0
        directQueueCompletedBytes = 0L
        directQueueIndices = emptyList()
        directRetryIndices = emptyList()
        directCurrentQueueIndex = -1
        directCancelCurrentIndex = -1
        directActiveList = emptyList()
        directActiveIndices = emptyList()
        searching = false
        foundPeerNames.clear()
        refreshRadarPeers()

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

        if (!locationReady()) {
            openNeedSystemUi(NeedKind.LOCATION_SERVICES) { receive() }
            return
        }

        role = 2
        fullReset()
        intentionalStop = false
        lastMessage = ""

        qrId = randomText(6)
        qrSecret = randomText(16)
        expectedProof = ""
        awaitingProof = false

        showRadar()

        if (useDirect) {
            readOwnDevice()
            show("Preparing...")
            val attempt = autoAttempt
            host.postDelayed({
                if (role == 2 && attempt == autoAttempt) directWait()
            }, 800)
            scheduleAutoFallback(receiving = true)
        } else {
            nearbyReceive()
        }
    }

    /**
     * Automatic transport fallback: Wi-Fi Direct gets a head
     * start; if nobody connects/found in time, switch this same
     * flow to Nearby Connections without asking the user. The
     * other phone runs the same logic, so both sides converge
     * on Nearby even if they started at different moments.
     */
    internal fun scheduleAutoFallback(receiving: Boolean) {
        if (autoFallbackUsed || !hasDirect) return
        val attempt = autoAttempt
        val delay = if (receiving) 15000L else 12000L
        host.postDelayed({
            if (attempt != autoAttempt || autoFallbackUsed) return@postDelayed
            if (intentionalStop || isReady()) return@postDelayed
            if (receiving) {
                if (role != 2 || screen != "radar") return@postDelayed
            } else {
                if ((role != 1 && role != 3) || !searching) {
                    return@postDelayed
                }
                // Peers already listed: let the user choose.
                if (deviceItems.isNotEmpty() || pairConnecting) {
                    return@postDelayed
                }
            }
            switchToNearby(receiving)
        }, delay)
    }

    internal fun switchToNearby(receiving: Boolean) {
        if (autoFallbackUsed) return
        autoFallbackUsed = true
        useDirect = false
        searching = !receiving

        val manager = p2p
        val currentChannel = channel
        if (manager != null && currentChannel != null) {
            try {
                manager.stopPeerDiscovery(currentChannel, null)
            } catch (_: Exception) {
            }
        }

        updateRadarModeChip()
        show(
            if (receiving) {
                "Still waiting… trying another way to connect."
            } else {
                "Still searching… trying another way to connect."
            }
        )

        // Bluetooth is only needed now that Nearby is being
        // tried, so its panel opens at this point, not before.
        if (!bluetoothOn()) {
            openNeedSystemUi(NeedKind.BLUETOOTH) {
                if (receiving) {
                    if (role == 2) nearbyReceive()
                } else {
                    nearbyDiscover()
                }
            }
        } else if (receiving) {
            nearbyReceive()
        } else {
            nearbyDiscover()
        }
    }

    internal fun updateRadarModeChip() {
        if (screen != "radar") return
        host.findViewById<android.widget.TextView>(R.id.radarMode)
            ?.text = if (useDirect) "Wi-Fi Direct" else "Nearby"
    }

    /** Fresh user action: restart automatic transport choice. */
    internal fun beginAutoTransport() {
        autoFallbackUsed = false
        useDirect = hasDirect
    }

    internal fun discover() {

        if (!locationReady()) {
            openNeedSystemUi(NeedKind.LOCATION_SERVICES) { discover() }
            return
        }

        fullReset()
        intentionalStop = false
        searching = true
        deviceRefresh?.invoke()

        if (useDirect) {
            show("Preparing...")
            val attempt = autoAttempt
            host.postDelayed({
                if ((role == 1 || role == 3) &&
                    attempt == autoAttempt
                ) {
                    directSearch()
                }
            }, 800)
            scheduleAutoFallback(receiving = false)
        } else {
            nearbyDiscover()
        }
    }

    internal fun startSending() {

        if (picked.isEmpty()) {
            Toast.makeText(
                this,
                "Select something first",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        items = picked.values.toList()
        role = 1
        intentionalStop = false
        directRetryAttempts = 0
        nearbyRetryAttempts = 0
        if (!isReady()) beginAutoTransport()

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

        autoAttempt++
        searching = false
        clearPairing()
        deviceItems = emptyList()
        deviceRefresh?.invoke()

        when {

            role == 1 && directRetryQueue.isNotEmpty() -> {
                val queue = directRetryQueue
                directRetryQueue = emptyList()
                show("Reconnected. Continuing where it stopped…")
                sendDirect(queue, continuing = true)
            }

            role == 1 && items.isNotEmpty() -> {
                sendFile()
            }

            role == 2 -> {
                beginTransfer(false)
                show("Connected ✅ Waiting for the sender's files...")
            }

            else -> {
                lastMessage = ""
                showHome()
                show("Connected ✅ Now tap Send")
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

        if (requestCode == SAVE_LOCATION_REQUEST) {
            if (resultCode == RESULT_OK) onSaveLocationPicked(data)
            return
        }

        if (requestCode == NEED_SYSTEM_UI_REQUEST) {
            // Back from a Wi-Fi/Bluetooth/Location system panel
            // or Settings page: continue if it is fixed now.
            onNeedReturn()
            return
        }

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

        // A live transfer outlives the activity: the foreground service
        // keeps the process up and TransferSession keeps the state, so
        // do not tear down sockets/endpoints here. The UI rebinds on
        // recreate. Only a deliberate cancel/reset stops the engine.
        if (TransferSession.active) {
            super.onDestroy()
            return
        }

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
