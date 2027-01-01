package com.habibitservice.myshare

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.wifi.WifiManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.sqrt

// ---------- Xender-style settings (preview8) ----------
// Everything from the reference Settings screen except
// Toolbar, wired to real behaviour and persisted in the
// existing "settings" preferences. Storage location is
// the existing save-folder row above these rows.

internal const val PREF_PHOTOS_FILTER = "photosFilter"
internal const val PREF_MUSIC_FILTER = "musicFilter"
internal const val PREF_SHOW_HIDDEN = "showHiddenFiles"
internal const val PREF_WIFI_DIRECT = "connectWifiDirect"
internal const val PREF_FEEDBACK_SOUND = "feedbackSound"
internal const val PREF_SHAKE_SEND = "shakeToSend"
internal const val PREF_SIMUL_PLAY = "simultaneousPlayback"

internal fun MainActivity.photosFilterOn(): Boolean =
    prefs.getBoolean(PREF_PHOTOS_FILTER, false)

internal fun MainActivity.musicFilterOn(): Boolean =
    prefs.getBoolean(PREF_MUSIC_FILTER, false)

internal fun MainActivity.showHiddenFiles(): Boolean =
    prefs.getBoolean(PREF_SHOW_HIDDEN, false)

internal fun MainActivity.wifiDirectOn(): Boolean =
    prefs.getBoolean(PREF_WIFI_DIRECT, true)

internal fun simultaneousPlaybackOn(context: Context?): Boolean =
    try {
        context?.getSharedPreferences("settings", Context.MODE_PRIVATE)
            ?.getBoolean(PREF_SIMUL_PLAY, false) ?: false
    } catch (_: Exception) {
        false
    }

/** Short beep on QR scan / sending, when enabled. */
internal fun MainActivity.feedbackSound() {
    if (!prefs.getBoolean(PREF_FEEDBACK_SOUND, true)) return
    try {
        val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 160)
        host.postDelayed({ try { tone.release() } catch (_: Exception) {} }, 400)
    } catch (_: Exception) {
    }
}

/** High-speed (5 GHz Wi-Fi Direct) support on this phone. */
internal fun MainActivity.highSpeedSupported(): Boolean {
    if (!hasDirect) return false
    return try {
        val wifi = applicationContext
            .getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifi.is5GHzBandSupported
    } catch (_: Exception) {
        false
    }
}

// ---------- Shake to send ----------

private var shakeListener: SensorEventListener? = null
private var lastShakeAt = 0L

internal fun MainActivity.shakeWatchStart() {
    if (shakeListener != null) return
    try {
        val sm = getSystemService(Context.SENSOR_SERVICE)
            as SensorManager
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) {
                if (!prefs.getBoolean(PREF_SHAKE_SEND, false)) return
                val x = e.values[0]; val y = e.values[1]
                val z = e.values[2]
                val force = sqrt(x * x + y * y + z * z)
                val now = System.currentTimeMillis()
                // ~3g spike, at most once every 2.5 seconds.
                if (force < 30f || now - lastShakeAt < 2500) return
                lastShakeAt = now
                runOnUiThread { shakeSend() }
            }
        }
        sm.registerListener(
            listener, accel, SensorManager.SENSOR_DELAY_UI
        )
        shakeListener = listener
    } catch (_: Exception) {
    }
}

internal fun MainActivity.shakeWatchStop() {
    try {
        val sm = getSystemService(Context.SENSOR_SERVICE)
            as SensorManager
        shakeListener?.let { sm.unregisterListener(it) }
    } catch (_: Exception) {
    }
    shakeListener = null
}

private fun MainActivity.shakeSend() {
    if (sendingNow) return
    when {
        screen == "files" && FilesState.selection.isNotEmpty() -> {
            Toast.makeText(
                this, "Shake: sending selected files",
                Toast.LENGTH_SHORT
            ).show()
            feedbackSound()
            sendFilesSelection()
        }
        picked.isNotEmpty() -> {
            Toast.makeText(
                this, "Shake: sending selected files",
                Toast.LENGTH_SHORT
            ).show()
            feedbackSound()
            startSending()
        }
    }
}

// ---------- Settings rows ----------

private fun MainActivity.settingCard(): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        elevation = dp(1).toFloat()
        setPadding(dp(18), dp(14), dp(18), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
    }

private fun MainActivity.settingTexts(
    title: String,
    subtitle: String?
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    layoutParams = LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
    ).apply { marginStart = dp(12) }
    addView(TextView(this@settingTexts).apply {
        text = title
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor("#2B211E"))
    })
    if (subtitle != null) {
        addView(TextView(this@settingTexts).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Color.parseColor("#8A7A72"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
    }
}

private fun MainActivity.sectionLabel(text: String): TextView =
    TextView(this).apply {
        this.text = text.uppercase()
        textSize = 13f
        letterSpacing = 0.08f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor(ICON_CORAL_DARK))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(24) }
    }

private fun MainActivity.switchRow(
    container: LinearLayout,
    icon: AppIcon,
    title: String,
    subtitle: String?,
    prefKey: String,
    default: Boolean,
    onChange: (Boolean) -> Unit = {}
) {
    val card = settingCard()
    card.addView(appIconView(this, icon, 44, ICON_CORAL_DARK, insetDp = 3))
    card.addView(settingTexts(title, subtitle))
    val sw = Switch(this).apply {
        isChecked = prefs.getBoolean(prefKey, default)
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        thumbTintList = ColorStateList(
            states,
            intArrayOf(Color.WHITE, Color.WHITE)
        )
        trackTintList = ColorStateList(
            states,
            intArrayOf(
                Color.parseColor(ICON_CORAL_DARK),
                Color.parseColor("#D8CFC9")
            )
        )
        setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(prefKey, checked).apply()
            onChange(checked)
        }
    }
    card.addView(sw)
    card.setOnClickListener { sw.isChecked = !sw.isChecked }
    container.addView(card)
}

/** Adds the Xender-style rows into the settings screen. */
internal fun MainActivity.bindExtraSettings(root: View) {
    val container = root.findViewById<LinearLayout>(
        R.id.settingExtraContainer
    ) ?: return
    container.removeAllViews()

    container.addView(sectionLabel("Files"))
    switchRow(
        container, AppIcon.IMAGE, "Photos filter",
        "Hide images smaller than 50 KB",
        PREF_PHOTOS_FILTER, false
    )
    switchRow(
        container, AppIcon.MUSIC, "Music filter",
        "Hide audio smaller than 500 KB",
        PREF_MUSIC_FILTER, false
    )
    switchRow(
        container, AppIcon.FOLDER, "Show hidden files",
        "Files and folders starting with a dot",
        PREF_SHOW_HIDDEN, false
    )

    container.addView(sectionLabel("Transfer"))
    switchRow(
        container, AppIcon.SEND, "Connect using Wi-Fi Direct",
        "Off: connect with Nearby instead",
        PREF_WIFI_DIRECT, true
    ) { on ->
        // Takes effect on the next connection attempt.
        if (!isReady()) useDirect = hasDirect && on
    }

    // High-speed mode: read-only capability indicator.
    val hsCard = settingCard()
    hsCard.addView(
        appIconView(this, AppIcon.CHART, 44, ICON_CORAL_DARK, insetDp = 3)
    )
    val supported = highSpeedSupported()
    hsCard.addView(
        settingTexts(
            "High-speed mode",
            if (supported) "Supported on this phone"
            else "Not supported on this phone"
        )
    )
    hsCard.addView(
        appIconView(
            this,
            if (supported) AppIcon.CHECK else AppIcon.CLOSE,
            30,
            if (supported) ICON_CORAL_DARK else "#B9A79E",
            insetDp = 2
        )
    )
    container.addView(hsCard)

    switchRow(
        container, AppIcon.VOLUME, "Feedback sound",
        "Play a sound when scanning a QR code or sending files",
        PREF_FEEDBACK_SOUND, true
    )
    switchRow(
        container, AppIcon.PHONE, "Shake to send",
        "Shake the phone to send selected files",
        PREF_SHAKE_SEND, false
    )

    // Clear transfer history (with confirmation).
    val clearCard = settingCard()
    clearCard.isClickable = true
    clearCard.isFocusable = true
    clearCard.addView(
        appIconView(this, AppIcon.HISTORY, 44, ICON_CORAL_DARK, insetDp = 3)
    )
    clearCard.addView(settingTexts("Clear transfer history", null))
    clearCard.addView(
        appIconView(this, AppIcon.CHEVRON_RIGHT, 22, "#B9A79E", insetDp = 3)
    )
    clearCard.setOnClickListener {
        AlertDialog.Builder(this)
            .setTitle("Clear transfer history?")
            .setMessage("The list of sent and received files will be removed.")
            .setPositiveButton("Clear") { _, _ ->
                clearHistory()
                Toast.makeText(
                    this, "Transfer history cleared",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
    container.addView(clearCard)

    container.addView(sectionLabel("Music player"))
    switchRow(
        container, AppIcon.PLAY, "Simultaneous playback",
        "Play together with other apps instead of pausing them",
        PREF_SIMUL_PLAY, false
    )

    // Add the home-screen music widget without hunting in
    // the launcher picker (preview9): Android 8+ can ask the
    // launcher to pin it directly.
    val widgetCard = settingCard()
    widgetCard.isClickable = true
    widgetCard.isFocusable = true
    widgetCard.addView(
        appIconView(this, AppIcon.MUSIC, 44, ICON_CORAL_DARK, insetDp = 3)
    )
    widgetCard.addView(
        settingTexts(
            "Add music widget",
            "Deep Coral Glass player on the home screen"
        )
    )
    widgetCard.addView(
        appIconView(
            this, AppIcon.CHEVRON_RIGHT, 22, "#B9A79E", insetDp = 3
        )
    )
    widgetCard.setOnClickListener { requestPinMusicWidget() }
    container.addView(widgetCard)
}

internal fun MainActivity.requestPinMusicWidget() {
    try {
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val manager = android.appwidget.AppWidgetManager
                .getInstance(this)
            val provider = android.content.ComponentName(
                this, MusicWidgetProvider::class.java
            )
            if (manager.isRequestPinAppWidgetSupported) {
                val ok = manager.requestPinAppWidget(
                    provider, null, null
                )
                if (ok) return
            }
        }
    } catch (_: Exception) {
    }
    Toast.makeText(
        this,
        "Long-press the home screen, tap Widgets, " +
            "then choose My Share Music",
        Toast.LENGTH_LONG
    ).show()
}
