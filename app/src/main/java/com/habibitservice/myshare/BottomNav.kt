package com.habibitservice.myshare

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// ---------- Bottom menu bar (v1.1.0) ----------
//
// Home · Files · Menu (user correction 2026-12-16: Settings
// must NOT be in the bottom bar). No settings icon on the
// home top either; scan stays top-right. Menu opens a bottom
// sheet with Music, Videos, History, Settings and About.
// The bar sits under Home/Files/Settings
// (and the media lists); immersive flows (radar, transfer,
// QR scan, players) keep their full screen.

internal fun MainActivity.withBottomBar(
    content: View,
    selected: String
): View {
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(getColor(R.color.background))
    }
    root.addView(
        content,
        LinearLayout.LayoutParams(-1, 0, 1f)
    )
    root.addView(bottomBar(selected))
    return root
}

internal fun MainActivity.bottomBar(selected: String): View {
    val bar = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setBackgroundColor(Color.WHITE)
        elevation = dp(10).toFloat()
        setPadding(dp(10), dp(7), dp(10), dp(9))
    }

    fun tab(icon: AppIcon, label: String, key: String, action: () -> Unit) {
        val on = selected == key
        val color = if (on) "#C85035" else "#B98A7C"
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(4), dp(3), dp(4), dp(2))
            setOnClickListener { action() }
        }
        cell.addView(
            appIconView(this, icon, 25, color),
            LinearLayout.LayoutParams(dp(25), dp(25)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )
        cell.addView(tv(label, 12f, color, on).apply {
            gravity = Gravity.CENTER
        })
        bar.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
    }

    tab(AppIcon.HOME, "Home", "home") {
        if (screen != "home") showHome()
    }
    tab(AppIcon.FOLDER, "Files", "files") {
        if (screen != "files") showFiles()
    }
    tab(AppIcon.MENU, "Menu", "menu") {
        showMenuSheet()
    }
    return bar
}

// Menu bottom sheet over the current screen (overlay host).
internal fun MainActivity.showMenuSheet() {
    overlay.removeAllViews()

    val scrim = FrameLayout(this).apply {
        setBackgroundColor(Color.parseColor("#732B211E"))
        isClickable = true
        setOnClickListener { this@showMenuSheet.overlay.removeAllViews() }
    }

    val sheet = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = solid("#FFF8F5", 26)
        setPadding(dp(22), dp(14), dp(22), dp(22))
        isClickable = true
    }

    val grab = View(this).apply {
        background = solid("#FFD9CC", 99)
    }
    sheet.addView(
        grab,
        LinearLayout.LayoutParams(dp(52), dp(6)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        }
    )
    sheet.addView(tv("Menu", 20f, "#351A12", true).apply {
        setPadding(0, 0, 0, dp(8))
    })

    fun row(
        icon: AppIcon,
        title: String,
        sub: String,
        action: () -> Unit
    ) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(6), dp(11), dp(6), dp(11))
            setOnClickListener {
                this@showMenuSheet.overlay.removeAllViews()
                action()
            }
        }
        val iconView = appIconView(
            this, icon, 48, ICON_CORAL_DARK, insetDp = 3
        )
        r.addView(iconView, LinearLayout.LayoutParams(dp(48), dp(48)))

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        texts.addView(tv(title, 17f, "#351A12", true))
        texts.addView(tv(sub, 13f, "#7A625B"))
        r.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(appIconView(this, AppIcon.CHEVRON_RIGHT, 20, "#B98A7C"))
        sheet.addView(r)

        val divider = View(this).apply {
            setBackgroundColor(Color.parseColor("#FFE0D6"))
        }
        sheet.addView(divider, LinearLayout.LayoutParams(-1, dp(1)))
    }

    row(AppIcon.MUSIC, "Music", "Audio player") { showAudioList() }
    row(AppIcon.VIDEO, "Videos", "Video player") { showVideoList() }
    row(AppIcon.SETTINGS, "Settings", "Save location, updates") {
        showSettings()
    }
    row(AppIcon.HISTORY, "History", "All transfers") {
        historyFromHome = true
        showHistory()
    }
    row(AppIcon.INFO, "About", "My Share · Habib IT Service") {
        aboutFromMenu = true
        showAbout()
    }

    val scroll = ScrollView(this).apply {
        isFillViewport = false
        addView(sheet)
    }
    val params = FrameLayout.LayoutParams(-1, -2).apply {
        gravity = Gravity.BOTTOM
    }
    scrim.addView(scroll, params)
    overlay.addView(scrim, FrameLayout.LayoutParams(-1, -1))
}
