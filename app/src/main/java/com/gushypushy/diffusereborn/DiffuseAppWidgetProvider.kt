package com.gushypushy.diffusereborn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.widget.RemoteViews

/**
 * Matching Liquid Glass home-screen companion widget.
 *
 * Strictly event-driven (`updatePeriodMillis = 0`, zero periodic wakeups): updates only when the
 * widget is placed/resized, media metadata changes (and at least one widget exists), or the user
 * taps the widget's 1-tap style switcher or playback buttons.
 */
class DiffuseAppWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_WIDGET_PREV = "com.gushypushy.diffusereborn.WIDGET_PREV"
        const val ACTION_WIDGET_PLAY_PAUSE = "com.gushypushy.diffusereborn.WIDGET_PLAY_PAUSE"
        const val ACTION_WIDGET_NEXT = "com.gushypushy.diffusereborn.WIDGET_NEXT"
        const val ACTION_WIDGET_NEXT_STYLE = "com.gushypushy.diffusereborn.WIDGET_NEXT_STYLE"

        private const val WIDGET_ART_PX = 144
        private var cachedArtSource: Bitmap? = null
        private var cachedRoundedArt: Bitmap? = null
        // Unknown on a cold process start. Android notifies us when the first/last widget changes.
        private var widgetsPresent: Boolean? = null

        fun trimCache() {
            cachedArtSource = null
            cachedRoundedArt = null
        }

        fun requestUpdate(context: Context) {
            if (widgetsPresent == false) return
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val component = ComponentName(appCtx, DiffuseAppWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            widgetsPresent = ids.isNotEmpty()
            if (ids.isEmpty()) return
            updateWidgets(appCtx, manager, ids)
        }

        private fun updateWidgets(context: Context, manager: AppWidgetManager, widgetIds: IntArray) {
            PaletteHistoryStore.ensureLoaded(context)
            val prefs = context.getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)
            val activeStyle = RenderStyle.fromPreference(
                prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
            )
            val pinned = PaletteHistoryStore.pinnedSnapshot
            val rawTitle = MusicListenerService.currentTitle.trim()
            val waiting = rawTitle.isBlank() || rawTitle == "Diffuse Reborn" || rawTitle == "Waiting for music..."
            val title = when {
                !waiting -> rawTitle
                pinned != null -> pinned.title
                else -> "Nothing playing"
            }
            val rawArtist = MusicListenerService.currentArtist.trim()
            val artist = when {
                !waiting && rawArtist.isNotBlank() && rawArtist != "Waiting for music..." ->
                    if (MusicListenerService.currentIsPlaying) rawArtist else "$rawArtist · Paused"
                !waiting -> "Now playing"
                pinned != null -> if (pinned.artist.isNotBlank()) "Pinned · ${pinned.artist}" else "Pinned vibe"
                else -> "Play music to mirror colors"
            }

            val bpm = AdaptiveTempoTracker.liveBpm
            val badgeText = when {
                pinned != null -> "PINNED · ${activeStyle.pillLabel}"
                !waiting && MusicListenerService.currentIsPlaying && bpm > 0 -> "$bpm BPM · ${activeStyle.pillLabel}"
                else -> activeStyle.pillLabel
            }

            val artSource = if (pinned != null) {
                PaletteHistoryStore.pinnedArtwork?.takeUnless { it.isRecycled }
                    ?: MusicListenerService.currentAlbumArt?.takeUnless { it.isRecycled }
            } else {
                MusicListenerService.currentAlbumArt?.takeUnless { it.isRecycled }
            }
            val roundedArt = artSource?.let { getOrBuildRoundedWidgetBitmap(it) }

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                context, 10, openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val views = RemoteViews(context.packageName, R.layout.widget_diffuse).apply {
                setTextViewText(R.id.textWidgetTitle, title)
                setTextViewText(R.id.textWidgetArtist, artist)
                setTextViewText(R.id.textWidgetBadge, badgeText)
                setImageViewResource(
                    R.id.btnWidgetPlayPause,
                    if (!waiting && MusicListenerService.currentIsPlaying) R.drawable.ic_pause else R.drawable.ic_play
                )
                if (roundedArt != null) {
                    setImageViewBitmap(R.id.imgWidgetArt, roundedArt)
                } else {
                    setImageViewResource(R.id.imgWidgetArt, R.drawable.ic_music_placeholder)
                }

                setOnClickPendingIntent(R.id.imgWidgetArt, openAppPending)
                setOnClickPendingIntent(R.id.widgetTextCluster, openAppPending)
                setOnClickPendingIntent(R.id.btnWidgetPrev, actionPendingIntent(context, ACTION_WIDGET_PREV, 11))
                setOnClickPendingIntent(R.id.btnWidgetPlayPause, actionPendingIntent(context, ACTION_WIDGET_PLAY_PAUSE, 12))
                setOnClickPendingIntent(R.id.btnWidgetNext, actionPendingIntent(context, ACTION_WIDGET_NEXT, 13))
                setOnClickPendingIntent(R.id.btnWidgetStyle, actionPendingIntent(context, ACTION_WIDGET_NEXT_STYLE, 14))
            }

            manager.updateAppWidget(widgetIds, views)
        }

        private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, DiffuseAppWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun getOrBuildRoundedWidgetBitmap(source: Bitmap): Bitmap? {
            if (cachedArtSource === source && cachedRoundedArt?.isRecycled == false) {
                return cachedRoundedArt
            }
            return try {
                val scaled = Bitmap.createScaledBitmap(source, WIDGET_ART_PX, WIDGET_ART_PX, true)
                val out = Bitmap.createBitmap(WIDGET_ART_PX, WIDGET_ART_PX, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
                val r = WIDGET_ART_PX * 0.24f
                canvas.drawRoundRect(RectF(0f, 0f, WIDGET_ART_PX.toFloat(), WIDGET_ART_PX.toFloat()), r, r, paint)
                if (scaled !== source && !scaled.isRecycled) scaled.recycle()
                cachedArtSource = source
                cachedRoundedArt = out
                out
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun onEnabled(context: Context) {
        widgetsPresent = true
    }

    override fun onDisabled(context: Context) {
        widgetsPresent = false
        trimCache()
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        widgetsPresent = true
        updateWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_PREV -> {
                MusicListenerService.previous()
                requestUpdate(context)
            }
            ACTION_WIDGET_PLAY_PAUSE -> {
                MusicListenerService.togglePause()
                requestUpdate(context)
            }
            ACTION_WIDGET_NEXT -> {
                MusicListenerService.next()
                requestUpdate(context)
            }
            ACTION_WIDGET_NEXT_STYLE -> {
                val prefs = context.getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)
                val current = RenderStyle.fromPreference(
                    prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
                )
                val next = RenderStyle.next(current)
                prefs.edit().putString(RenderStyle.PREF_KEY, next.prefValue).apply()
                requestUpdate(context)
            }
        }
    }
}
