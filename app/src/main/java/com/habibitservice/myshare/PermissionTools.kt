
package com.habibitservice.myshare

import android.Manifest.permission.*
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast

internal const val NEED_SYSTEM_UI_REQUEST = 41

internal fun MainActivity.permissions(): Array<String> {
    val list = mutableListOf<String>()

    // Location is only needed for Wi-Fi Direct / Nearby discovery
    // on Android 12 and below; newer versions use the nearby
    // devices permissions with neverForLocation.
    if (Build.VERSION.SDK_INT <= 32) {
        list += listOf(
            ACCESS_FINE_LOCATION,
            ACCESS_COARSE_LOCATION
        )
    }

    if (Build.VERSION.SDK_INT >= 31) {
        list += listOf(
            BLUETOOTH_SCAN,
            BLUETOOTH_ADVERTISE,
            BLUETOOTH_CONNECT
        )
    }

    if (Build.VERSION.SDK_INT >= 33) {
        list += NEARBY_WIFI_DEVICES
    }

    if (Build.VERSION.SDK_INT <= 28) {
        list += WRITE_EXTERNAL_STORAGE
    }

    return list.toTypedArray()
}

internal fun MainActivity.mediaPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            READ_MEDIA_IMAGES,
            READ_MEDIA_VIDEO,
            READ_MEDIA_AUDIO
        )
    } else {
        arrayOf(READ_EXTERNAL_STORAGE)
    }

// ---------- Direct system panel / dialog ----------
//
// Starting Send/Receive checks the real prerequisites first. When
// something is off or not allowed, the matching system panel or
// dialog opens directly — there is no in-app box in between and
// no error codes. After returning, the flow the user started
// continues if the problem is fixed; if the same thing is still
// missing, a plain message is shown once instead of looping.

internal enum class NeedKind {
    WIFI,
    BLUETOOTH,
    LOCATION_SERVICES,
    LOCATION_PERMISSION,
    BLUETOOTH_PERMISSION,
    WIFI_PERMISSION,
    STORAGE_PERMISSION
}

internal fun MainActivity.missingPermissions(): List<String> =
    permissions().filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

internal fun MainActivity.wifiOn(): Boolean = try {
    val manager = applicationContext.getSystemService(
        Context.WIFI_SERVICE
    ) as? WifiManager
    manager?.isWifiEnabled ?: true
} catch (_: Exception) {
    true
}

internal fun MainActivity.bluetoothOn(): Boolean = try {
    val manager = getSystemService(
        Context.BLUETOOTH_SERVICE
    ) as? BluetoothManager
    // No Bluetooth hardware: nothing to switch on here; the
    // transport itself will report a plain message if it fails.
    manager?.adapter?.isEnabled ?: true
} catch (_: Exception) {
    true
}

internal fun MainActivity.locationServicesOn(): Boolean {
    if (Build.VERSION.SDK_INT > 32) return true

    val manager = getSystemService(
        Context.LOCATION_SERVICE
    ) as? LocationManager ?: return true

    return if (Build.VERSION.SDK_INT >= 28) {
        manager.isLocationEnabled
    } else {
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

internal fun MainActivity.locationReady(): Boolean =
    locationServicesOn()

/**
 * The first thing blocking Send/Receive right now, or null when
 * everything needed is on and allowed. Only what the chosen
 * transport needs on this Android version is checked: Wi-Fi for
 * both, Bluetooth for Nearby discovery, Location services only
 * on Android 12 and below.
 */
internal fun MainActivity.currentNeed(): NeedKind? {
    if (!wifiOn()) return NeedKind.WIFI

    if (!useDirect && !bluetoothOn()) return NeedKind.BLUETOOTH

    if (!locationServicesOn()) return NeedKind.LOCATION_SERVICES

    val missing = missingPermissions()
    if (missing.isEmpty()) return null

    return when {
        missing.any {
            it == ACCESS_FINE_LOCATION || it == ACCESS_COARSE_LOCATION
        } -> NeedKind.LOCATION_PERMISSION

        missing.any {
            it == BLUETOOTH_SCAN ||
                it == BLUETOOTH_ADVERTISE ||
                it == BLUETOOTH_CONNECT
        } -> NeedKind.BLUETOOTH_PERMISSION

        NEARBY_WIFI_DEVICES in missing -> NeedKind.WIFI_PERMISSION

        else -> NeedKind.STORAGE_PERMISSION
    }
}

/**
 * Run [action] when everything is ready, else open the system
 * panel/dialog for the thing that is missing.
 */
internal fun MainActivity.ensureReady(action: () -> Unit) {
    val need = currentNeed()
    if (need == null) {
        action()
    } else {
        openNeedSystemUi(need, action)
    }
}

internal fun MainActivity.withPermissions(action: () -> Unit) {
    ensureReady(action)
}

/**
 * A start/discovery/connection failure: if a toggle or permission
 * is the cause, open its system panel/dialog directly (retrying
 * [retry] after the fix); otherwise show a plain message. Never
 * shows codes.
 */
internal fun MainActivity.showStartProblem(
    retry: (() -> Unit)?,
    fallback: String
) {
    if (intentionalStop) return

    val need = currentNeed()
    if (need != null) {
        openNeedSystemUi(need, retry ?: {})
    } else {
        show(fallback)
    }
}

/** Wi-Fi was switched off while waiting/searching. */
internal fun MainActivity.maybeShowWifiPanel() {
    if (TransferSession.active) return
    if (screen != "radar" && screen != "devices") return
    if (wifiOn()) return

    openNeedSystemUi(NeedKind.WIFI) {
        if (role == 2) receive() else discover()
    }
}

private fun needStillOff(kind: NeedKind): String = when (kind) {
    NeedKind.WIFI ->
        "Wi-Fi is still off. Turn it on, then try again."

    NeedKind.BLUETOOTH ->
        "Bluetooth is still off. Turn it on, then try again."

    NeedKind.LOCATION_SERVICES ->
        "Location is still off. Turn it on, then try again."

    NeedKind.LOCATION_PERMISSION ->
        "Location permission is still off. Allow it, then try again."

    NeedKind.BLUETOOTH_PERMISSION ->
        "Bluetooth permission is still off. Allow it, then try again."

    NeedKind.WIFI_PERMISSION ->
        "Nearby Wi-Fi permission is still off. Allow it, then try again."

    NeedKind.STORAGE_PERMISSION ->
        "Storage permission is still off. Allow it, then try again."
}

private fun NeedKind.isPermission(): Boolean = when (this) {
    NeedKind.LOCATION_PERMISSION,
    NeedKind.BLUETOOTH_PERMISSION,
    NeedKind.WIFI_PERMISSION,
    NeedKind.STORAGE_PERMISSION -> true

    NeedKind.WIFI,
    NeedKind.BLUETOOTH,
    NeedKind.LOCATION_SERVICES -> false
}

/**
 * Open the system panel/dialog for [kind] directly, remembering
 * [action] so the started flow can continue after the fix.
 */
internal fun MainActivity.openNeedSystemUi(
    kind: NeedKind,
    action: () -> Unit
) {
    if (needAwaitingReturn || isFinishing) return

    pendingNeedAction = action
    pendingNeedKind = kind
    needAwaitingReturn = true
    fixNeed(kind)
}

/** Open the exact system switch / permission dialog needed. */
private fun MainActivity.fixNeed(kind: NeedKind) {
    try {
        when (kind) {
            NeedKind.WIFI -> {
                if (Build.VERSION.SDK_INT >= 29) {
                    startActivityForResult(
                        Intent(Settings.Panel.ACTION_WIFI),
                        NEED_SYSTEM_UI_REQUEST
                    )
                } else {
                    startActivityForResult(
                        Intent(Settings.ACTION_WIFI_SETTINGS),
                        NEED_SYSTEM_UI_REQUEST
                    )
                }
            }

            NeedKind.BLUETOOTH -> {
                val canRequest = Build.VERSION.SDK_INT < 31 ||
                    checkSelfPermission(BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED

                if (canRequest) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE),
                        NEED_SYSTEM_UI_REQUEST
                    )
                } else {
                    startActivityForResult(
                        Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                        NEED_SYSTEM_UI_REQUEST
                    )
                }
            }

            NeedKind.LOCATION_SERVICES -> startActivityForResult(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
                NEED_SYSTEM_UI_REQUEST
            )

            NeedKind.LOCATION_PERMISSION,
            NeedKind.BLUETOOTH_PERMISSION,
            NeedKind.WIFI_PERMISSION,
            NeedKind.STORAGE_PERMISSION -> {
                val missing = missingPermissions()
                val askedBefore =
                    prefs.getBoolean("perm_asked", false)
                val permanentlyDenied = askedBefore &&
                    missing.isNotEmpty() &&
                    missing.none {
                        shouldShowRequestPermissionRationale(it)
                    }

                if (permanentlyDenied) {
                    // The system dialog would no longer appear;
                    // send the user straight to the app's
                    // permission switches instead.
                    startActivityForResult(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        ),
                        NEED_SYSTEM_UI_REQUEST
                    )
                } else {
                    prefs.edit()
                        .putBoolean("perm_asked", true)
                        .apply()
                    requestPermissions(permissions(), 1)
                }
            }
        }
        // Some phones show the Wi-Fi panel without pausing this
        // activity; re-check shortly so a fixed switch continues
        // the flow even then. The activity result / onResume
        // covers the normal return. The last check also releases
        // the wait if an overlay panel was dismissed without a
        // result, so a later tap can try again.
        for (delay in longArrayOf(2000, 5000, 10000, 20000, 30000)) {
            host.postDelayed({
                if (!needAwaitingReturn) return@postDelayed

                if (currentNeed() == null) {
                    onNeedReturn()
                } else if (delay == 30000L && host.hasWindowFocus()) {
                    onNeedReturn()
                }
            }, delay)
        }
    } catch (_: Exception) {
        // Settings screen unavailable on this phone: fall back to
        // the general Settings app rather than failing silently.
        try {
            startActivityForResult(
                Intent(Settings.ACTION_SETTINGS),
                NEED_SYSTEM_UI_REQUEST
            )
        } catch (_: Exception) {
            needAwaitingReturn = false
            pendingNeedAction = null
            pendingNeedKind = null
            Toast.makeText(
                this,
                "Please turn it on from Settings, then try again.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

/**
 * Back from the system panel / permission dialog: continue the
 * flow the user started when the problem is fixed. If fixing it
 * revealed a different missing switch, open that system panel
 * directly too. If the same thing is still missing, say so
 * plainly once — nothing loops.
 */
internal fun MainActivity.onNeedReturn() {
    if (!needAwaitingReturn) return
    needAwaitingReturn = false

    val action = pendingNeedAction
    val attempted = pendingNeedKind
    pendingNeedAction = null
    pendingNeedKind = null
    if (action == null || isFinishing) return

    val need = currentNeed()
    when {
        need == null -> action()

        need != attempted &&
            !(attempted?.isPermission() == true &&
                need.isPermission()) ->
            openNeedSystemUi(need, action)

        else -> Toast.makeText(
            this,
            needStillOff(need),
            Toast.LENGTH_LONG
        ).show()
    }
}
