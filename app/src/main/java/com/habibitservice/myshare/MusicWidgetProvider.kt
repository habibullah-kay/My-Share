package com.habibitservice.myshare

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews

// ---------- Home-screen music widget: card + cover ----------
//
// White card (deep coral-brown at night), radius 28, left
// 96dp rounded cover with note/eq bars, title/artist,
// progress + times, prev / gradient play / next only.
// PNG backgrounds, RemoteViews-safe views only. Controls
// broadcast back to this provider and call
// the same transport functions as the notification. State is
// pushed from notifyAudioChange() on every track/play change;
// progress is refreshed at those moments (widgets cannot tick
// every second without a running service).

class MusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray
    ) {
        ids.forEach { updateOne(context, manager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        newOptions: android.os.Bundle
    ) {
        updateOne(context, manager, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE -> audioTogglePlay(context)
            ACTION_NEXT -> audioNextTrack(context)
            ACTION_PREV -> audioPrevTrack(context)
            else -> return
        }
        // Transport calls already notifyAudioChange() ->
        // updateAll(); call again to cover seek-to-0 prev.
        updateAll(context)
    }

    companion object {
        private const val ACTION_TOGGLE =
            "com.habibitservice.myshare.WIDGET_TOGGLE"
        private const val ACTION_NEXT =
            "com.habibitservice.myshare.WIDGET_NEXT"
        private const val ACTION_PREV =
            "com.habibitservice.myshare.WIDGET_PREV"

        fun updateAll(context: Context?) {
            val ctx = context ?: return
            try {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    ComponentName(ctx, MusicWidgetProvider::class.java)
                )
                ids.forEach { updateOne(ctx, manager, it) }
            } catch (_: Exception) {
            }
        }

        private fun updateOne(
            context: Context,
            manager: AppWidgetManager,
            id: Int
        ) {
            try {
                manager.updateAppWidget(id, buildViews(context))
            } catch (_: Exception) {
                // Never leave the launcher error placeholder:
                // fall back to the plain initial layout.
                try {
                    val fallback = RemoteViews(
                        context.packageName, R.layout.widget_music
                    )
                    fallback.setTextViewText(
                        R.id.widget_title, "My Share Music"
                    )
                    fallback.setTextViewText(
                        R.id.widget_artist, "No song playing"
                    )
                    manager.updateAppWidget(id, fallback)
                } catch (_: Exception) {
                }
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(
                context.packageName, R.layout.widget_music
            )
            val track = AudioEngine.current
            val playing = AudioEngine.displayPlaying
            val dur = try {
                AudioEngine.player?.duration?.toLong() ?: 0L
            } catch (_: Exception) {
                0L
            }.takeIf { it > 0 } ?: (track?.durationMs ?: 0L)
            val pos = try {
                AudioEngine.player?.currentPosition?.toLong() ?: 0L
            } catch (_: Exception) {
                0L
            }
            views.setTextViewText(
                R.id.widget_title, track?.title ?: "My Share Music"
            )
            views.setTextViewText(
                R.id.widget_artist,
                track?.artist ?: "No song playing"
            )
            views.setTextViewText(R.id.widget_pos, fmtTime(pos))
            views.setTextViewText(R.id.widget_dur, fmtTime(dur))
            views.setProgressBar(
                R.id.widget_progress, 1000,
                if (dur > 0) {
                    (pos * 1000 / dur).toInt().coerceIn(0, 1000)
                } else {
                    0
                },
                false
            )
            views.setImageViewResource(
                R.id.widget_play,
                if (playing) {
                    R.drawable.ic_widget_pause_white_png
                } else {
                    R.drawable.ic_widget_play_white_png
                }
            )
            views.setImageViewResource(
                R.id.widget_eq,
                if (playing) {
                    R.drawable.widget_eq_playing
                } else {
                    R.drawable.widget_eq_paused
                }
            )
            val art = loadArt(context, track)
            if (art != null) {
                views.setImageViewBitmap(
                    R.id.widget_art, roundCorners(art)
                )
            } else {
                views.setImageViewResource(
                    R.id.widget_art,
                    R.drawable.widget_cover_default
                )
            }
            views.setOnClickPendingIntent(
                R.id.widget_play,
                actionIntent(context, ACTION_TOGGLE, 21)
            )
            views.setOnClickPendingIntent(
                R.id.widget_next,
                actionIntent(context, ACTION_NEXT, 22)
            )
            views.setOnClickPendingIntent(
                R.id.widget_prev,
                actionIntent(context, ACTION_PREV, 23)
            )
            views.setOnClickPendingIntent(
                R.id.widget_root, openPlayerIntent(context)
            )
            return views
        }

        // Album art with 22dp-style rounded corners to match
        // the default gradient cover.
        private fun roundCorners(src: Bitmap): Bitmap {
            return try {
                val out = Bitmap.createBitmap(
                    src.width, src.height, Bitmap.Config.ARGB_8888
                )
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                val rect = RectF(
                    0f, 0f, src.width.toFloat(), src.height.toFloat()
                )
                val radius = src.width * 22f / 96f
                canvas.drawRoundRect(rect, radius, radius, paint)
                paint.xfermode = PorterDuffXfermode(
                    PorterDuff.Mode.SRC_IN
                )
                canvas.drawBitmap(src, 0f, 0f, paint)
                out
            } catch (_: Exception) {
                src
            }
        }

        private fun fmtTime(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return "%d:%02d".format(s / 60, s % 60)
        }

        private fun flags(): Int =
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 23) {
                    PendingIntent.FLAG_IMMUTABLE
                } else {
                    0
                }

        private fun actionIntent(
            context: Context,
            action: String,
            code: Int
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            code,
            Intent(context, MusicWidgetProvider::class.java)
                .setAction(action),
            flags()
        )

        private fun openPlayerIntent(
            context: Context
        ): PendingIntent = PendingIntent.getActivity(
            context,
            24,
            Intent(context, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                .putExtra(
                    MediaNotificationService.EXTRA_OPEN_PLAYER, true
                ),
            flags()
        )

        // Album art scaled down for RemoteViews; null -> the
        // bold coral fallback art shared with the notification.
        private fun loadArt(
            context: Context,
            track: Track?
        ): Bitmap? {
            if (track == null) return null
            var bmp: Bitmap? = null
            try {
                if (track.albumId > 0) {
                    val artUri = Uri.parse(
                        "content://media/external/audio/albumart/" +
                            track.albumId
                    )
                    context.contentResolver
                        .openInputStream(artUri)?.use {
                            bmp = BitmapFactory.decodeStream(it)
                        }
                }
            } catch (_: Exception) {
            }
            if (bmp == null) {
                try {
                    val mmr = MediaMetadataRetriever()
                    mmr.setDataSource(context, track.item.uri)
                    val bytes = mmr.embeddedPicture
                    if (bytes != null) {
                        bmp = BitmapFactory.decodeByteArray(
                            bytes, 0, bytes.size
                        )
                    }
                    mmr.release()
                } catch (_: Exception) {
                }
            }
            val loaded = bmp ?: return null
            return try {
                Bitmap.createScaledBitmap(loaded, 288, 288, true)
            } catch (_: Exception) {
                loaded
            }
        }
    }
}
