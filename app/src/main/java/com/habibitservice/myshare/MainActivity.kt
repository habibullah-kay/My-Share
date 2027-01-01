package com.habibitservice.myshare

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.Button
import android.widget.TextView
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class MainActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        attachBaseContextBody(newBase) { super.attachBaseContext(it) }
    }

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
    internal var aboutFromMenu = false
    internal var mediaPending: (() -> Unit)? = null

    // 0 = idle, 1 = sending, 2 = receiving, 3 = connected only
    internal var role = 0
    @Volatile internal var lastMessage = ""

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
    // A transfer-done switch is already scheduled (preview29);
    // guards against stacking one per progress tick.
    @Volatile internal var transferDonePending = false
    internal var selectReload: (() -> Unit)? = null
    internal var audioReload: (() -> Unit)? = null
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
    @Volatile internal var items: List<Item> = emptyList()
    @Volatile internal var sendingNow = false
    @Volatile internal var receivingNow = false
    @Volatile internal var failNote = ""

    // QR pairing (receiver side)
    internal var qrId = ""
    internal var qrSecret = ""
    internal var expectedProof = ""
    @Volatile internal var awaitingProof = false
    internal var ownP2pName = ""
    internal var ownP2pAddress = ""
    internal var lastQrText = ""
    internal var lastQrImage: ImageView? = null
    // Wi-Fi Direct group created for the receive QR, so a
    // scanner can join it without a shared Wi-Fi network.
    @Volatile internal var qrGroupSsid = ""
    @Volatile internal var qrGroupPass = ""
    @Volatile internal var qrGroupHost = ""
    internal var qrGroupCreating = false
    internal var qrGroupCorrectiveTried = false

    // QR pairing (sender side)
    internal var pairId = ""
    internal var pairSecret = ""
    internal var pairName = ""
    internal var pairAddr = ""
    // Receiver address from the scanned QR (direct socket).
    internal var pairHost = ""
    internal var pairPort = 0
    internal var pairLanHost = ""
    internal var pairGroupSsid = ""
    internal var pairGroupPass = ""
    // Receiver fingerprint from the scanned QR (preview27),
    // matched against LAN multicast announces.
    internal var pairFingerprint = ""
    // Copy of the scanned QR pairing kept across onConnected
    // (which clears pair*): a native-start stall must be able
    // to rejoin the same QR group and resend without a rescan
    // (log 2026-12-26: start write stalled 12s, three times,
    // and no retry was possible once pairing was cleared).
    internal var retryPairSecret = ""
    internal var retryPairHost = ""
    internal var retryPairPort = 0
    internal var retryPairLanHost = ""
    internal var retryPairGroupSsid = ""
    internal var retryPairGroupPass = ""
    internal var retryPairFingerprint = ""
    @Volatile internal var lanFallbackTried = false
    @Volatile internal var lanAnnounceRunning = false
    // Protocol v7 device info from the connected peer.
    @Volatile internal var peerDeviceInfo = ""
    @Volatile internal var deviceInfoSent = false
    @Volatile internal var pairGroupJoining = false
    // True from QR scan until the QR socket connects (or the
    // discovery fallback starts). While set, peer discovery
    // must not auto-connect: that PBC request is what showed
    // the system accept prompt again after scanning.
    @Volatile internal var qrScanConnecting = false
    // Parallel QR race: LAN socket and Wi-Fi Direct group
    // join start together; fallback only when both failed.
    @Volatile internal var qrRaceLanFailed = false
    @Volatile internal var qrRaceGroupFailed = false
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
    @Volatile internal var linking = false
    @Volatile internal var socket: Socket? = null
    @Volatile internal var serverSocket: ServerSocket? = null
    @Volatile internal var dataOut: DataOutputStream? = null
    // Identity of the current control socket. Every setupControl
    // bumps this; a read loop that ends for an older generation
    // is stale and must not tear down the link that replaced it.
    @Volatile internal var controlGeneration = 0L
    // True only when the control link rides a Wi-Fi Direct group.
    // A QR/LAN link has no group, so a P2P connection broadcast
    // reporting "no group" must never kill it.
    @Volatile internal var controlViaP2pGroup = false
    @Volatile internal var ackLatch: CountDownLatch? = null
    @Volatile internal var offsetLatch: CountDownLatch? = null
    @Volatile internal var ackOk = false
    @Volatile internal var ackCode = 0
    @Volatile internal var offsetValue = 0L
    internal val sendLock = Any()

    // Parallel Direct data channels (extra sockets beside the control
    // socket) and peer protocol version from the hello handshake.
    @Volatile internal var dataChannels: List<SocketChannel> = emptyList()
    internal val dataChannelMap = ConcurrentHashMap<Int, SocketChannel>()
    @Volatile internal var serverChannel: ServerSocketChannel? = null
    @Volatile internal var peerVersion = 1
    // True while the C++ engine owns the control socket fd.
    @Volatile internal var nativeEngineActive = false
    @Volatile internal var nativeAckLatch: CountDownLatch? = null
    @Volatile internal var helloLatch: CountDownLatch? = null
    @Volatile internal var rangesLatch: CountDownLatch? = null
    @Volatile internal var rangesValue: LongArray = LongArray(0)
    @Volatile internal var deltaBlockSize = 0
    @Volatile internal var deltaBlockHashes: List<ByteArray> = emptyList()

    // Pause / cancel / reconnect bookkeeping
    @Volatile internal var intentionalStop = false
    @Volatile internal var nearbyPaused = false
    internal var batteryWarningShown = false
    // Battery dialog wanted during a transfer: shown only
    // after the transfer ends, never mid-transfer.
    internal var batteryWarningPending = false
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
        onCreateBody()
    }

    override fun onConfigurationChanged(
        newConfig: android.content.res.Configuration
    ) {
        super.onConfigurationChanged(newConfig)
        onConfigurationChangedBody(newConfig)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        onNewIntentBody(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // PiP when leaving while a video plays (not when
        // background audio play will take over instead).
        if (screen == "videoPlayer" &&
            !videoBackgroundPlayOn(this) &&
            VideoState.isPlayingNow?.invoke() == true
        ) {
            enterVideoPip()
        }
    }

    override fun onResume() {
        super.onResume()
        onResumeBody()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onPause() {
        onPauseBody()
        shakeWatchStop()
        super.onPause()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        handleBack()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode, permissions, grantResults
        )
        onRequestPermissionsResultBody(
            requestCode, permissions, grantResults
        )
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        onActivityResultBody(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        onDestroyBody { super.onDestroy() }
    }
}
