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

// ---------- Home-screen music widget v2: dark glow ----------
//
// User HTML v2 in app coral: dark card with coral glow,
// cover + title/artist + heart, waveform progress, times,
// shuffle / prev / big white play / next / repeat.
// Separate provider from the white-card widget (v1) so both
// can be placed. RemoteViews-safe views + PNG backgrounds.

class MusicWidgetGlowProvider : AppWidgetProvider() {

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
            ACTION_SHUFFLE -> {
                AudioEngine.shuffle = !AudioEngine.shuffle
                notifyAudioChange()
            }
            ACTION_REPEAT -> {
                AudioEngine.repeatMode =
                    (AudioEngine.repeatMode + 1) % 3
                notifyAudioChange()
            }
            ACTION_LIKE -> toggleLike(context)
            else -> return
        }
        updateAll(context)
    }

    companion object {
        private const val ACTION_TOGGLE =
            "com.habibitservice.myshare.WIDGET_GLOW_TOGGLE"
        private const val ACTION_NEXT =
            "com.habibitservice.myshare.WIDGET_GLOW_NEXT"
        private const val ACTION_PREV =
            "com.habibitservice.myshare.WIDGET_GLOW_PREV"
        private const val ACTION_SHUFFLE =
            "com.habibitservice.myshare.WIDGET_GLOW_SHUFFLE"
        private const val ACTION_REPEAT =
            "com.habibitservice.myshare.WIDGET_GLOW_REPEAT"
        private const val ACTION_LIKE =
            "com.habibitservice.myshare.WIDGET_GLOW_LIKE"

        fun updateAll(context: Context?) {
            val ctx = context ?: return
            try {
                val manager = AppWidgetManager.getInstance(ctx)
                val ids = manager.getAppWidgetIds(
                    ComponentName(
                        ctx, MusicWidgetGlowProvider::class.java
                    )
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
                try {
                    val fallback = RemoteViews(
                        context.packageName,
                        R.layout.widget_music_glow
                    )
                    fallback.setTextViewText(
                        R.id.widget_glow_title, "My Share Music"
                    )
                    fallback.setTextViewText(
                        R.id.widget_glow_artist, "No song playing"
                    )
                    manager.updateAppWidget(id, fallback)
                } catch (_: Exception) {
                }
            }
        }

        private fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(
                context.packageName, R.layout.widget_music_glow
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
                R.id.widget_glow_title,
                track?.title ?: "My Share Music"
            )
            views.setTextViewText(
                R.id.widget_glow_artist,
                track?.artist ?: "No song playing"
            )
            views.setTextViewText(
                R.id.widget_glow_pos, fmtTime(pos)
            )
            views.setTextViewText(
                R.id.widget_glow_dur, fmtTime(dur)
            )
            views.setProgressBar(
                R.id.widget_glow_progress, 1000,
                if (dur > 0) {
                    (pos * 1000 / dur).toInt().coerceIn(0, 1000)
                } else {
                    0
                },
                false
            )
            views.setImageViewResource(
                R.id.widget_glow_play,
                if (playing) {
                    R.drawable.ic_widget_pause_coral_png
                } else {
                    R.drawable.ic_widget_play_coral_png
                }
            )
            views.setImageViewResource(
                R.id.widget_glow_shuffle,
                if (AudioEngine.shuffle) {
                    R.drawable.ic_widget_shuffle_coral_png
                } else {
                    R.drawable.ic_widget_shuffle_dim_png
                }
            )
            views.setImageViewResource(
                R.id.widget_glow_repeat,
                if (AudioEngine.repeatMode > 0) {
                    R.drawable.ic_widget_repeat_coral_png
                } else {
                    R.drawable.ic_widget_repeat_dim_png
                }
            )
            views.setImageViewResource(
                R.id.widget_glow_like,
                if (isLiked(context, track)) {
                    R.drawable.ic_widget_heart_coral_png
                } else {
                    R.drawable.ic_widget_heart_white_png
                }
            )
            val art = loadArt(context, track)
            if (art != null) {
                views.setImageViewBitmap(
                    R.id.widget_glow_art, roundCorners(art)
                )
            } else {
                views.setImageViewResource(
                    R.id.widget_glow_art,
                    R.drawable.widget_cover_default
                )
            }
            views.setOnClickPendingIntent(
                R.id.widget_glow_play,
                actionIntent(context, ACTION_TOGGLE, 31)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_next,
                actionIntent(context, ACTION_NEXT, 32)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_prev,
                actionIntent(context, ACTION_PREV, 33)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_shuffle,
                actionIntent(context, ACTION_SHUFFLE, 34)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_repeat,
                actionIntent(context, ACTION_REPEAT, 35)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_like,
                actionIntent(context, ACTION_LIKE, 36)
            )
            views.setOnClickPendingIntent(
                R.id.widget_glow_root, openPlayerIntent(context)
            )
            return views
        }

        // Heart: liked track ids kept in preferences.
        private fun likedIds(context: Context): MutableSet<String> =
            context.getSharedPreferences("widget_likes", 0)
                .getStringSet("ids", emptySet())
                ?.toMutableSet() ?: mutableSetOf()

        private fun isLiked(
            context: Context,
            track: Track?
        ): Boolean =
            track != null &&
                likedIds(context).contains(track.item.uri.toString())

        private fun toggleLike(context: Context) {
            val track = AudioEngine.current ?: return
            val key = track.item.uri.toString()
            val ids = likedIds(context)
            if (!ids.remove(key)) ids.add(key)
            context.getSharedPreferences("widget_likes", 0)
                .edit().putStringSet("ids", ids).apply()
        }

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
                val radius = src.width * 20f / 62f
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
            Intent(context, MusicWidgetGlowProvider::class.java)
                .setAction(action),
            flags()
        )

        private fun openPlayerIntent(
            context: Context
        ): PendingIntent = PendingIntent.getActivity(
            context,
            37,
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
                Bitmap.createScaledBitmap(loaded, 216, 216, true)
            } catch (_: Exception) {
                loaded
            }
        }
    }
}
