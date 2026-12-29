package com.gushypushy.diffusereborn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.palette.graphics.Palette
import java.util.concurrent.Executors
import kotlin.math.hypot

class MusicListenerService : NotificationListenerService() {

    companion object {
        const val ACTION_SURGE = "com.gushypushy.diffusereborn.ACTION_SURGE"
        const val ACTION_METADATA_CHANGED = "com.gushypushy.diffusereborn.ACTION_METADATA_CHANGED"

        @Volatile
        var currentColors: List<Int> = listOf(
            Color.LTGRAY, Color.LTGRAY, Color.LTGRAY, Color.LTGRAY, Color.LTGRAY
        )

        @Volatile
        var currentTitle: String = "Diffuse Reborn"

        @Volatile
        var currentArtist: String = "Waiting for music..."

        @Volatile
        var currentAlbum: String = ""

        @Volatile
        var currentPackageName: String = ""

        @Volatile
        var currentIsPlaying: Boolean = false

        @Volatile
        var currentAlbumArt: Bitmap? = null

        @Volatile private var isHomeVisible = false
        @Volatile private var isAppVisible = false
        @Volatile private var isDreamVisible = false
        private var instance: MusicListenerService? = null

        private var blockedPackages: Set<String> = emptySet()
        private var allowedPackages: Set<String> = emptySet()

        private fun isAnyConsumerVisible(): Boolean = isHomeVisible || isAppVisible || isDreamVisible

        fun setHomeState(visible: Boolean) {
            isHomeVisible = visible
            if (visible) {
                instance?.reloadPreferences()
                instance?.startPolling()
            } else if (!isAnyConsumerVisible()) {
                instance?.stopPolling()
            }
        }

        fun setAppVisible(visible: Boolean) {
            isAppVisible = visible
            if (visible) {
                instance?.reloadPreferences()
                instance?.startPolling()
            } else if (!isAnyConsumerVisible()) {
                instance?.stopPolling()
            }
        }

        fun setDreamVisible(visible: Boolean) {
            isDreamVisible = visible
            if (visible) {
                instance?.reloadPreferences()
                instance?.startPolling()
            } else if (!isAnyConsumerVisible()) {
                instance?.stopPolling()
            }
        }

        fun forceCheck() {
            instance?.let { service ->
                if (!service.checkMediaSession()) service.checkActiveNotifications()
            }
        }

        fun togglePause() {
            instance?.triggerPlayPause()
        }

        // NEW: next/previous for the island buttons
        fun next() {
            instance?.triggerNext()
        }

        fun previous() {
            instance?.triggerPrevious()
        }
    }

    private val bitmapExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "diffuse-artwork-worker").apply { isDaemon = true }
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    private var lastNotifyKey: String = ""
    private var lastNotificationCheckMs = 0L
    private var lastNotificationPkg = ""
    @Volatile private var artworkGeneration = 0L
    @Volatile private var lastProcessedTrack = ""
    @Volatile private var lastArtworkFingerprint = 0L
    private var pendingArtwork: Bitmap? = null
    private var pendingTrack = ""
    private var trackedController: android.media.session.MediaController? = null
    private var sessionsListenerRegistered = false
    private fun trackKey() = "$currentPackageName|$currentTitle|$currentArtist|$currentAlbum"

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "blocked_apps" || key == "allowed_apps" || key == null) {
            reloadPreferences()
        }
    }

    private val controllerCallback = object : android.media.session.MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            if (!isAnyConsumerVisible()) return
            checkMediaSession()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            if (!isAnyConsumerVisible()) return
            checkMediaSession(forceArtCheck = true)
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
        if (!isAnyConsumerVisible()) return@OnActiveSessionsChangedListener
        checkMediaSession(forceArtCheck = true)
    }

    private val pollRunner = object : Runnable {
        override fun run() {
            if (!isAnyConsumerVisible()) return
            if (!checkMediaSession(forceArtCheck = false)) checkActiveNotifications()
            // Live MediaController callbacks deliver instant track/play changes; only poll at 15s
            // while a controller is attached, falling back to 4s when waiting for a session.
            val intervalMs = if (trackedController != null) 15_000L else 4_000L
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        reloadPreferences()
    }

    override fun onDestroy() {
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }
        detachSessionListeners()
        bitmapExecutor.shutdownNow()
        super.onDestroy()
    }

    fun reloadPreferences() {
        blockedPackages = prefs.getStringSet("blocked_apps", emptySet()) ?: emptySet()
        allowedPackages = prefs.getStringSet("allowed_apps", emptySet()) ?: emptySet()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        reloadPreferences()
        attachSessionListeners()
        if (isAnyConsumerVisible()) {
            startPolling()
            forceCheck()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        detachSessionListeners()
        stopPolling()
    }

    private fun attachSessionListeners() {
        if (sessionsListenerRegistered) return
        runCatching {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val component = ComponentName(this, MusicListenerService::class.java)
            manager.addOnActiveSessionsChangedListener(activeSessionsListener, component, handler)
            sessionsListenerRegistered = true
        }
    }

    private fun detachSessionListeners() {
        runCatching { trackedController?.unregisterCallback(controllerCallback) }
        trackedController = null
        if (sessionsListenerRegistered) {
            runCatching {
                val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                manager.removeOnActiveSessionsChangedListener(activeSessionsListener)
            }
            sessionsListenerRegistered = false
        }
    }

    private fun trackController(controller: android.media.session.MediaController?) {
        if (trackedController?.sessionToken == controller?.sessionToken) return
        runCatching { trackedController?.unregisterCallback(controllerCallback) }
        trackedController = controller
        if (controller != null) {
            runCatching { controller.registerCallback(controllerCallback, handler) }
        }
    }

    fun startPolling() {
        handler.removeCallbacks(pollRunner)
        handler.post(pollRunner)
    }

    fun stopPolling() {
        handler.removeCallbacks(pollRunner)
    }

    private fun isPackageAllowed(pkg: String): Boolean {
        if (blockedPackages.contains(pkg)) return false
        if (allowedPackages.isNotEmpty()) return allowedPackages.contains(pkg)
        return true
    }

    private fun notifyMetadataChangedIfNeeded() {
        val key =
            "${currentPackageName}|${currentTitle}|${currentArtist}|${currentAlbum}|${currentIsPlaying}|${currentAlbumArt?.hashCode() ?: 0}|${currentColors.joinToString(",")}"
        if (key == lastNotifyKey) return
        lastNotifyKey = key

        // App-only broadcast
        val intent = Intent(ACTION_METADATA_CHANGED).setPackage(packageName)
        sendBroadcast(intent)
        DiffuseAppWidgetProvider.requestUpdate(this)
    }

    private fun pickActiveController(): android.media.session.MediaController? {
        return try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val component = ComponentName(this, MusicListenerService::class.java)
            val controllers = manager.getActiveSessions(component)

            controllers.firstOrNull {
                val state = it.playbackState?.state ?: PlaybackState.STATE_NONE
                state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_PAUSED
            } ?: controllers.firstOrNull()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun triggerPlayPause() {
        try {
            val controller = pickActiveController() ?: return
            val state = controller.playbackState?.state ?: return
            if (state == PlaybackState.STATE_PLAYING) controller.transportControls.pause()
            else controller.transportControls.play()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // NEW
    private fun triggerNext() {
        try {
            val controller = pickActiveController() ?: return
            controller.transportControls.skipToNext()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // NEW
    private fun triggerPrevious() {
        try {
            val controller = pickActiveController() ?: return
            controller.transportControls.skipToPrevious()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !isAnyConsumerVisible()) return
        if (!isPackageAllowed(sbn.packageName)) return

        // Ignore unrelated chat/system notifications so we don't wake Binder IPC on every ping.
        val notification = sbn.notification ?: return
        val extras = notification.extras
        val isMediaNotification = notification.category == android.app.Notification.CATEGORY_TRANSPORT ||
            extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) ||
            sbn.packageName == currentPackageName
        if (!isMediaNotification) return

        // Coalesce burst progress updates from the same media app within 250 ms.
        val now = android.os.SystemClock.uptimeMillis()
        if (sbn.packageName == lastNotificationPkg && now - lastNotificationCheckMs < 250L) return
        lastNotificationPkg = sbn.packageName
        lastNotificationCheckMs = now

        try {
            // MediaSession is preferred
            if (checkMediaSession()) return
            checkNotificationExtras(sbn)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkActiveNotifications() {
        try {
            val notifications = activeNotifications
            for (sbn in notifications) {
                if (!isPackageAllowed(sbn.packageName)) continue
                checkNotificationExtras(sbn)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkMediaSession(forceArtCheck: Boolean = false): Boolean {
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val component = ComponentName(this, MusicListenerService::class.java)
            val controllers = manager.getActiveSessions(component).sortedByDescending {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            }

            for (controller in controllers) {
                if (!isPackageAllowed(controller.packageName)) continue
                trackController(controller)

                val pkg = controller.packageName
                val state = controller.playbackState?.state ?: PlaybackState.STATE_NONE
                val isPlaying = state == PlaybackState.STATE_PLAYING

                val metadata = controller.metadata
                if (metadata != null) {
                    val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
                    val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
                    val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""

                    if (title.isNotEmpty()) {
                        currentPackageName = pkg
                        currentTitle = title
                        currentArtist = artist
                        currentAlbum = album
                        currentIsPlaying = isPlaying
                        notifyMetadataChangedIfNeeded()
                        // Skip heavy Binder Bitmap unparceling on periodic safety polls when the
                        // active track and decoded cover art are already up to date.
                        if (!forceArtCheck && trackKey() == lastProcessedTrack && currentAlbumArt?.isRecycled == false) {
                            return true
                        }
                    }

                    val bitmap = try {
                        metadata.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                            ?: metadata.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    } catch (e: SecurityException) {
                        null
                    }

                    if (bitmap != null && !bitmap.isRecycled) {
                        processBitmapFast(bitmap)
                    }
                    // A session can have fresh track text but omit its image. Let the notification
                    // fallback supply artwork in that case so the renderer can recolor immediately.
                    return title.isNotEmpty() && bitmap != null && !bitmap.isRecycled
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return false
    }

    private fun checkNotificationExtras(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val extras = notification.extras
        if (notification.category != android.app.Notification.CATEGORY_TRANSPORT &&
            !extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION)) return
        val pkg = sbn.packageName

        val title = extras.getString("android.title") ?: ""
        val artist = extras.getString("android.text") ?: ""

        if (title.isNotEmpty()) {
            currentPackageName = pkg
            currentTitle = title
            currentArtist = artist
            if (currentAlbum.isEmpty()) currentAlbum = ""
            // Notification doesn't always provide playing state; assume playing
            currentIsPlaying = true
            notifyMetadataChangedIfNeeded()
        }

        val bitmap = getBitmapFromBundle(extras, "android.largeIcon")
            ?: getBitmapFromBundle(extras, "android.picture")

        if (bitmap != null && !bitmap.isRecycled) processBitmapFast(bitmap)
    }

    private fun getBitmapFromBundle(bundle: Bundle, key: String): Bitmap? {
        return if (Build.VERSION.SDK_INT >= 33) {
            bundle.getParcelable(key, Bitmap::class.java)
        } else {
            @Suppress("DEPRECATION")
            bundle.getParcelable(key)
        }
    }

    private fun fastBitmapFingerprint(bitmap: Bitmap): Long {
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return 0L
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0L
        var hash = (w.toLong() shl 32) xor h.toLong()
        for (gy in 0 until 4) {
            val y = ((gy * 2 + 1) * h) / 8
            for (gx in 0 until 4) {
                val x = ((gx * 2 + 1) * w) / 8
                hash = hash * 31L + bitmap.getPixel(x.coerceIn(0, w - 1), y.coerceIn(0, h - 1)).toLong()
            }
        }
        return hash
    }

    private fun processBitmapFast(original: Bitmap) {
        val track = trackKey()
        if (pendingArtwork === original && pendingTrack == track) return
        // Fast-path check before spawning executor work: Binder unparcels a new Bitmap instance on
        // every session poll, so reference equality misses even when the cover art hasn't changed.
        val quickFp = fastBitmapFingerprint(original)
        if (quickFp != 0L && quickFp == lastArtworkFingerprint && track == lastProcessedTrack &&
            currentAlbumArt?.isRecycled == false
        ) {
            pendingArtwork = original
            pendingTrack = track
            return
        }
        pendingArtwork = original
        pendingTrack = track
        val generation = ++artworkGeneration
        bitmapExecutor.execute {
            var artBitmap: Bitmap? = null
            try {
                if (generation != artworkGeneration) return@execute
                val working = if (original.config == Bitmap.Config.HARDWARE) original.copy(Bitmap.Config.ARGB_8888, false) else original
                val fp = if (quickFp != 0L) quickFp else fastBitmapFingerprint(working)
                if (fp != 0L && fp == lastArtworkFingerprint && track == lastProcessedTrack &&
                    currentAlbumArt?.isRecycled == false
                ) {
                    if (working !== original) working.recycle()
                    return@execute
                }
                val targetSize = maxOf(working.width, working.height).coerceIn(256, 512)
                artBitmap = Bitmap.createScaledBitmap(working, targetSize, targetSize, true)
                if (working !== original && working !== artBitmap) working.recycle()
                val published = artBitmap
                if (currentAlbumArt?.sameAs(published) == true) {
                    lastArtworkFingerprint = fp
                    lastProcessedTrack = track
                    if (published !== currentAlbumArt) published.recycle()
                    return@execute
                }
                val colorBitmap = Bitmap.createScaledBitmap(published, 64, 64, true)
                val palette = Palette.from(colorBitmap)
                    .resizeBitmapArea(0)
                    .maximumColorCount(16)
                    .generate()
                colorBitmap.recycle()
                val swatches = palette.swatches.filter {
                    it.hsl[1] > 0.25f && it.hsl[2] > 0.15f && it.hsl[2] < 0.85f
                }.sortedByDescending { it.population }
                val primary = swatches.firstOrNull() ?: palette.dominantSwatch
                val color = primary?.rgb ?: Color.DKGRAY
                val colors = listOf(
                    color,
                    palette.getLightVibrantColor(manipulateColor(color, 1.3f)),
                    palette.getDarkVibrantColor(manipulateColor(color, 0.7f)),
                    swatches.firstOrNull { it != primary }?.rgb ?: manipulateColor(color, 0.9f),
                    palette.getMutedColor(Color.rgb(40, 40, 40))
                ).distinct().toMutableList()
                while (colors.size < 5) colors.add(colors[0])
                // Record palette history + 128px thumbnail scaling off the main thread so track
                // switches never stall DiffuseWallpaperService's Choreographer render loop.
                if (generation == artworkGeneration && track == trackKey()) {
                    PaletteHistoryStore.recordTrack(
                        context = this@MusicListenerService,
                        title = currentTitle,
                        artist = currentArtist,
                        colors = colors,
                        artwork = published
                    )
                }
                handler.post {
                    if (generation != artworkGeneration || track != trackKey()) {
                        if (published !== currentAlbumArt) published.recycle()
                        return@post
                    }
                    lastArtworkFingerprint = fp
                    lastProcessedTrack = track
                    currentColors = colors
                    currentAlbumArt = published
                    notifyMetadataChangedIfNeeded()
                    android.util.Log.d("DiffuseTransition", "artwork ready generation=$generation track=$currentTitle")
                }
            } catch (e: Exception) {
                if (artBitmap !== currentAlbumArt) artBitmap?.recycle()
                e.printStackTrace()
            }
        }
    }

    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}
