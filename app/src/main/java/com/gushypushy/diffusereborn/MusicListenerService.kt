package com.gushypushy.diffusereborn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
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
            instance?.syncObservation()
        }

        fun setAppVisible(visible: Boolean) {
            isAppVisible = visible
            instance?.syncObservation()
        }

        fun setDreamVisible(visible: Boolean) {
            isDreamVisible = visible
            instance?.syncObservation()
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

        fun currentPaletteReady(): Boolean = instance?.let { it.lastProcessedTrack == it.activeTrack } == true
    }

    private val bitmapExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "diffuse-artwork-worker").apply { isDaemon = true }
    }
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    private val progressFilter = PlaybackPolicy.ProgressFilter()
    // One immutable identity per track. Progress notifications and artwork workers read the
    // same snapshot without joining four strings or observing a partially updated track.
    private data class Track(val pkg: String, val title: String, val artist: String, val album: String)
    @Volatile private var activeTrack = Track(currentPackageName, currentTitle, currentArtist, currentAlbum)
    @Volatile private var artworkGeneration = 0L
    @Volatile private var lastProcessedTrack: Track? = null
    @Volatile private var lastArtworkFingerprint = 0L
    private var pendingArtwork: java.lang.ref.WeakReference<Bitmap>? = null
    private var pendingTrack: Track? = null
    private var trackedController: MediaController? = null
    private var observing = false
    private var sessionsListenerRegistered = false
    private var checkQueued = false
    private var checkArtwork = false
    private var notificationKey: String? = null
    private val sessionManager by lazy { getSystemService(MediaSessionManager::class.java) }
    private val listenerName by lazy { ComponentName(this, MusicListenerService::class.java) }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "blocked_apps" || key == "allowed_apps" || key == null) {
            reloadPreferences()
            requestCheck(artwork = true)
        }
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            // Position, speed and buffered position don't drive the wallpaper. The periodic
            // recovery check stays scheduled, and metadata callbacks always request fresh art.
            if (state != null && progressFilter.isPositionOnly(state.state, state.activeQueueItemId)) return
            requestCheck()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            requestCheck(artwork = true)
        }

        override fun onSessionDestroyed() {
            requestCheck(artwork = true)
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener {
        requestCheck(artwork = true)
    }

    // A player often posts playback, metadata and notification events in one main-loop turn.
    // Merge that burst, including any request for updated artwork, into one session query.
    private fun requestCheck(artwork: Boolean = false) {
        if (!observing) return
        progressFilter.reset()
        checkArtwork = checkArtwork || artwork
        if (checkQueued) return
        checkQueued = true
        handler.removeCallbacks(mediaCheck)
        handler.post(mediaCheck)
    }

    private val mediaCheck = object : Runnable {
        override fun run() {
            checkQueued = false
            if (!observing) return
            progressFilter.reset()
            val artwork = checkArtwork
            checkArtwork = false
            attachSessionListeners()
            val delay = try {
                refreshMedia(artwork)
            } catch (e: RuntimeException) {
                android.util.Log.w("DiffuseMedia", "Media session query failed", e)
                4_000L
            }
            if (observing && !checkQueued && delay != null) handler.postDelayed(this, delay)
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
        disconnect()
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
        syncObservation()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        disconnect()
    }

    private fun disconnect() {
        if (instance === this) {
            instance = null
            setPaused()
        }
        syncObservation()
        artworkGeneration++
        pendingArtwork = null
    }

    private fun syncObservation() {
        val visible = instance === this && isAnyConsumerVisible()
        if (visible == observing) return
        observing = visible
        if (visible) {
            requestCheck(artwork = true)
        } else {
            handler.removeCallbacks(mediaCheck)
            checkQueued = false
            checkArtwork = false
            notificationKey = null
            progressFilter.reset()
            detachSessionListeners()
        }
    }

    private fun attachSessionListeners() {
        if (sessionsListenerRegistered) return
        runCatching {
            sessionManager.addOnActiveSessionsChangedListener(activeSessionsListener, listenerName, handler)
            sessionsListenerRegistered = true
        }
    }

    private fun detachSessionListeners() {
        trackController(null)
        if (sessionsListenerRegistered) {
            runCatching {
                sessionManager.removeOnActiveSessionsChangedListener(activeSessionsListener)
            }
            sessionsListenerRegistered = false
        }
    }

    private fun trackController(controller: MediaController?) {
        if (trackedController?.sessionToken == controller?.sessionToken) return
        runCatching { trackedController?.unregisterCallback(controllerCallback) }
        trackedController = null
        if (controller != null) {
            runCatching { controller.registerCallback(controllerCallback, handler) }
                .onSuccess { trackedController = controller }
        }
    }

    private fun isPackageAllowed(pkg: String): Boolean {
        if (blockedPackages.contains(pkg)) return false
        if (allowedPackages.isNotEmpty()) return allowedPackages.contains(pkg)
        return true
    }

    private fun publishTrack(pkg: String, title: String, artist: String, album: String, playing: Boolean) {
        val track = activeTrack
        if (track.pkg != pkg || track.title != title || track.artist != artist || track.album != album) {
            activeTrack = Track(pkg, title, artist, album)
            currentPackageName = pkg
            currentTitle = title
            currentArtist = artist
            currentAlbum = album
        } else if (currentIsPlaying == playing) return
        currentIsPlaying = playing
        notifyMediaChanged()
    }

    private fun notifyMediaChanged() {
        sendBroadcast(Intent(ACTION_METADATA_CHANGED).setPackage(packageName))
        DiffuseAppWidgetProvider.requestUpdate(this)
    }

    private fun pickActiveController(): MediaController? {
        trackedController?.takeIf { isPackageAllowed(it.packageName) }?.let { return it }
        return try {
            val controllers = sessionManager.getActiveSessions(listenerName).filter { isPackageAllowed(it.packageName) }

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
        if (!observing || sbn == null || !isPackageAllowed(sbn.packageName) || !sbn.isMedia()) return
        // Progress notifications from a fully subscribed player carry no new session information.
        if (notificationKey == null && trackedController?.packageName == sbn.packageName &&
            currentPackageName == sbn.packageName && lastProcessedTrack == activeTrack &&
            sbn.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString() == currentTitle
        ) return
        requestCheck()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && sbn.key == notificationKey) requestCheck()
    }

    private fun StatusBarNotification.isMedia(): Boolean =
        notification.category == android.app.Notification.CATEGORY_TRANSPORT ||
            notification.extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION)

    private fun setPaused() {
        if (!currentIsPlaying) return
        // Keep the last palette, but let the renderer release audio and return to paused motion.
        currentIsPlaying = false
        notifyMediaChanged()
    }

    private fun refreshMedia(forceArtwork: Boolean): Long? {
        val sessions = sessionManager.getActiveSessions(listenerName).filter { isPackageAllowed(it.packageName) }
        // Reading playbackState crosses Binder. Read each candidate once, in system priority order.
        var chosen: MediaController? = null
        var playback: PlaybackState? = null
        var metadata: MediaMetadata? = null
        for (candidate in sessions) {
            val candidateState = candidate.playbackState
            if (metadata != null && candidateState?.state != PlaybackState.STATE_PLAYING) continue
            val data = candidate.metadata
            if (chosen == null || data != null) {
                chosen = candidate
                metadata = data
                playback = candidateState
                if (playback?.state == PlaybackState.STATE_PLAYING && data != null) break
            }
        }
        val state = playback?.state
        val changed = chosen?.sessionToken != trackedController?.sessionToken
        trackController(chosen)
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val sessionHasTitle = chosen != null && title.isNotBlank()
        if (chosen != null && sessionHasTitle) {
            publishTrack(chosen.packageName, title,
                metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
                metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
                state == PlaybackState.STATE_PLAYING)
        }

        val cached = sessionHasTitle && !forceArtwork && !changed && notificationKey == null &&
            currentAlbumArt?.isRecycled == false && activeTrack == lastProcessedTrack
        var art = if (cached) null else runCatching {
            metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        }.getOrNull()?.takeUnless { it.isRecycled }
        val incomplete = !sessionHasTitle || (!cached && art == null)
        val fallback = if (incomplete) activeNotifications?.firstOrNull {
            isPackageAllowed(it.packageName) && it.isMedia() &&
                (!sessionHasTitle || it.packageName == chosen?.packageName)
        } else null
        notificationKey = fallback?.key

        // Notification artwork may fill a gap, but it must never turn a paused session back on.
        if (!sessionHasTitle) {
            val extras = fallback?.notification?.extras
            val fallbackTitle = extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
            if (fallback != null && fallbackTitle.isNotBlank()) {
                if (chosen?.packageName != fallback.packageName) art = null
                publishTrack(fallback.packageName, fallbackTitle,
                    extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty(), "",
                    chosen?.packageName != fallback.packageName || state == null || state == PlaybackState.STATE_PLAYING)
            } else {
                art = null
                setPaused()
            }
        }
        if (art == null && fallback != null && fallback.packageName == currentPackageName) {
            val extras = fallback.notification.extras
            art = getBitmapFromBundle(extras, "android.largeIcon") ?: getBitmapFromBundle(extras, "android.picture")
        }
        if (art != null && !art.isRecycled) processBitmapFast(art)

        val callbacksReady = sessionsListenerRegistered && (chosen == null || trackedController != null)
        progressFilter.resolved(state, playback?.activeQueueItemId ?: -1L,
            ready = callbacksReady && sessions.size == 1 && !incomplete &&
                (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_PAUSED))
        return PlaybackPolicy.nextCheckMs(
            callbacksReady = callbacksReady,
            controllerCount = sessions.size,
            playing = currentIsPlaying,
            needsFallback = incomplete && (chosen != null || fallback != null)
        )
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
        val track = activeTrack
        if (pendingArtwork?.get() === original && pendingTrack == track) return
        // Fast-path check before spawning executor work: Binder unparcels a new Bitmap instance on
        // every session poll, so reference equality misses even when the cover art hasn't changed.
        val quickFp = fastBitmapFingerprint(original)
        if (quickFp != 0L && quickFp == lastArtworkFingerprint && track == lastProcessedTrack &&
            currentAlbumArt?.isRecycled == false
        ) {
            pendingArtwork = java.lang.ref.WeakReference(original)
            pendingTrack = track
            return
        }
        pendingArtwork = java.lang.ref.WeakReference(original)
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
                    if (generation != artworkGeneration || track != activeTrack) return@execute
                    // Consecutive tracks can share a cover. Reuse the palette and still make the
                    // new song available for pinning, without starting a redundant field fade.
                    if (track != lastProcessedTrack) {
                        PaletteHistoryStore.recordTrack(this, track.title, track.artist, currentColors, published)
                        handler.post {
                            if (generation == artworkGeneration && track == activeTrack) {
                                lastArtworkFingerprint = fp
                                lastProcessedTrack = track
                                sendBroadcast(Intent(ACTION_METADATA_CHANGED).setPackage(packageName))
                            }
                        }
                    }
                    if (published !== original && published !== currentAlbumArt) published.recycle()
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
                if (generation == artworkGeneration && track == activeTrack) {
                    PaletteHistoryStore.recordTrack(
                        context = this@MusicListenerService,
                        title = track.title,
                        artist = track.artist,
                        colors = colors,
                        artwork = published
                    )
                }
                handler.post {
                    if (generation != artworkGeneration || track != activeTrack) {
                        if (published !== original && published !== currentAlbumArt) published.recycle()
                        return@post
                    }
                    lastArtworkFingerprint = fp
                    lastProcessedTrack = track
                    currentColors = colors
                    currentAlbumArt = published
                    notifyMediaChanged()
                }
            } catch (e: Exception) {
                if (artBitmap !== original && artBitmap !== currentAlbumArt) artBitmap?.recycle()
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
