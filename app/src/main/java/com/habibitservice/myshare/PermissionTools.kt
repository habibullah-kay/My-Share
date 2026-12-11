
package com.habibitservice.myshare

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

internal fun MainActivity.permissions(): Array<String> {
    val list = mutableListOf(
        ACCESS_FINE_LOCATION,
        ACCESS_COARSE_LOCATION
    )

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

internal fun MainActivity.withPermissions(action: () -> Unit) {
    val granted = permissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    if (granted) {
        action()
    } else {
        pending = action
        requestPermissions(permissions(), 1)
    }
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

internal fun MainActivity.locationReady(): Boolean {
    if (Build.VERSION.SDK_INT > 32) return true

    val manager = getSystemService(
        Context.LOCATION_SERVICE
    ) as? LocationManager ?: return true

    val enabled = if (Build.VERSION.SDK_INT >= 28) {
        manager.isLocationEnabled
    } else {
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    if (!enabled) {
        show("Location (GPS) চালু করুন, তারপর আবার চেষ্টা করুন")
    }

    return enabled
}

@SuppressLint("InlinedApi")
internal fun MainActivity.openAllFilesSettings() {
    try {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
        )
    } catch (e: Exception) {
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            )
        } catch (x: Exception) {
            show("ফোনের সেটিংসে গিয়ে MyShare-কে 'সব ফাইলের অনুমতি' দিন")
        }
    }
}
