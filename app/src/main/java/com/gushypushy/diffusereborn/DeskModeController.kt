package com.gushypushy.diffusereborn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared controller powering both [DiffuseDreamService] (Android Screen Saver) and
 * [DeskModeActivity] (on-demand Desk Stand launch from the app).
 *
 * Includes OLED burn-in pixel shift (slow ±8 dp drift every 15 s), live charging indicator,
 * Liquid Glass Now Playing controls, swipe-to-cycle styles, and tap-to-pulse.
 */
internal class DeskModeController(
    private val context: Context,
    private val root: View,
    private val onRequestExit: () -> Unit
) {
    private val prefs = context.getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    private val previewView: DiffusePreviewView = root.findViewById(R.id.dreamPreview)
    private val touchSurface: View = root.findViewById(R.id.dreamTouchSurface)
    private val contentHost: View = root.findViewById(R.id.dreamContentHost)
    private val clockCluster: View = root.findViewById(R.id.dreamClockCluster)
    private val nowPlayingCard: LiquidGlassLayout = root.findViewById(R.id.dreamNowPlaying)
    private val batteryPill: TextView = root.findViewById(R.id.dreamBatteryPill)
    private val styleBadge: TextView = root.findViewById(R.id.dreamStyleBadge)
    private val albumArtView: ImageView = root.findViewById(R.id.dreamAlbumArt)
    private val albumArtHalo: View? = root.findViewById(R.id.dreamAlbumArtHalo)
    private val titleView: TextView = root.findViewById(R.id.dreamTrackTitle)
    private val artistView: TextView = root.findViewById(R.id.dreamTrackArtist)
    private val swatchesRow: LinearLayout = root.findViewById(R.id.dreamSwatches)
    private val playPauseBtn: ImageButton = root.findViewById(R.id.btnDreamPlayPause)

    private var started = false
    private var receiverRegistered = false
    private var burnInTick = 0
    private var lastArtwork: Bitmap? = null
    private var lastPalette: List<Int> = emptyList()
    private var lastAccent = 0
    private var lastIsPlaying: Boolean? = null

    private val metadataAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                MusicListenerService.ACTION_METADATA_CHANGED -> refreshState()
                Intent.ACTION_BATTERY_CHANGED -> updateBatteryPill(intent)
                Intent.ACTION_POWER_CONNECTED -> {
                    previewView.triggerPulse(1.1f)
                    refreshBatteryNow()
                }
            }
        }
    }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (!started) return
            // Metadata broadcasts update the card. Only BPM and the active style can change
            // between broadcasts, so leave the title, album and palette views alone here.
            refreshStyleBadge()
            applyBurnInShift()
            handler.postDelayed(this, 15_000L)
        }
    }

    init {
        PaletteHistoryStore.ensureLoaded(context)
        // Calm 30 fps pacing keeps Desk Stand silky while staying cool during overnight charging.
        previewView.maxFps = 30f
        installInsets()
        bindInteractions()
    }

    fun start() {
        if (started) return
        started = true
        MusicListenerService.setDreamVisible(true)
        previewView.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(MusicListenerService.ACTION_METADATA_CHANGED)
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(metadataAndBatteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(metadataAndBatteryReceiver, filter)
            }
            receiverRegistered = true
        }
        refreshState()
        // ACTION_BATTERY_CHANGED supplies the initial sticky value after registration.
        handler.removeCallbacks(periodicRefresh)
        handler.postDelayed(periodicRefresh, 15_000L)
    }

    fun stop() {
        if (!started) return
        started = false
        handler.removeCallbacks(periodicRefresh)
        previewView.onPause()
        MusicListenerService.setDreamVisible(false)
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(metadataAndBatteryReceiver) }
            receiverRegistered = false
        }
    }

    private fun installInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(contentHost) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            contentHost.setPaddingRelative(
                dp(22) + safe.left,
                dp(24) + safe.top,
                dp(22) + safe.right,
                dp(24) + safe.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(contentHost)
    }

    private fun attachSpringPress(target: View) {
        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(85L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(170L).start()
                }
            }
            false
        }
    }

    private fun bindInteractions() {
        val closeBtn = root.findViewById<View>(R.id.btnDreamClose)
        val prevBtn = root.findViewById<View>(R.id.btnDreamPrev)
        val nextBtn = root.findViewById<View>(R.id.btnDreamNext)
        val cycleBtn = root.findViewById<View>(R.id.btnDreamCycleStyle)
        attachSpringPress(closeBtn)
        attachSpringPress(prevBtn)
        attachSpringPress(playPauseBtn)
        attachSpringPress(nextBtn)
        attachSpringPress(cycleBtn)
        attachSpringPress(styleBadge)

        closeBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onRequestExit()
        }
        prevBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            MusicListenerService.previous()
        }
        playPauseBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            MusicListenerService.togglePause()
        }
        nextBtn.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            MusicListenerService.next()
        }
        val cycleNextStyle = View.OnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            stepStyle(forward = true)
        }
        cycleBtn.setOnClickListener(cycleNextStyle)
        styleBadge.setOnClickListener(cycleNextStyle)

        val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                touchSurface.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                previewView.triggerPulse(1.0f)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                touchSurface.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onRequestExit()
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) > dp(42) && abs(dx) > abs(dy) * 1.2f && abs(velocityX) > 220f) {
                    touchSurface.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    stepStyle(forward = dx < 0f)
                    return true
                }
                return false
            }
        })
        touchSurface.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
    }

    private fun stepStyle(forward: Boolean) {
        val current = RenderStyle.fromPreference(
            prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
        )
        val next = if (forward) RenderStyle.next(current) else RenderStyle.previous(current)
        prefs.edit().putString(RenderStyle.PREF_KEY, next.prefValue).apply()
        DiffuseAppWidgetProvider.requestUpdate(context)
        previewView.triggerPulse(0.8f)
        styleBadge.animate().cancel()
        styleBadge.alpha = 0.50f
        styleBadge.animate().alpha(1f).setDuration(190L).start()
        refreshStyleBadge()
    }

    private fun applyBurnInShift() {
        burnInTick++
        // Gentle ±8dp Lissajous drift every 15s protects OLED pixels during overnight charging
        // without keeping 120 Hz UI property animators running continuously.
        val phase = burnInTick * 0.42f
        val dx = sin(phase) * dp(8)
        val dy = cos(phase * 0.63f) * dp(7)
        clockCluster.animate().translationX(dx).translationY(dy).setDuration(800L).start()
        nowPlayingCard.animate().translationX(-dx * 0.45f).translationY(-dy * 0.35f).setDuration(800L).start()
    }

    private fun refreshBatteryNow() {
        val bm = context.getSystemService(BatteryManager::class.java)
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = bm?.isCharging == true
        if (pct in 0..100) {
            batteryPill.text = if (charging) "⚡ CHARGING · $pct%" else "DESK STAND · $pct%"
        } else {
            batteryPill.text = "DESK STAND"
        }
    }

    private fun updateBatteryPill(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (level >= 0) {
            val pct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            val label = when {
                status == BatteryManager.BATTERY_STATUS_FULL -> "✦ CHARGED · $pct%"
                charging -> "⚡ CHARGING · $pct%"
                else -> "DESK STAND · $pct%"
            }
            if (batteryPill.text != label) batteryPill.text = label
        }
    }

    private fun refreshStyleBadge() {
        val activeStyle = RenderStyle.fromPreference(
            prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
        )
        val bpm = AdaptiveTempoTracker.liveBpm
        val label = when {
            PaletteHistoryStore.pinnedSnapshot != null -> "PINNED  ·  ${activeStyle.pillLabel}"
            lastIsPlaying == true && bpm > 0 -> "$bpm BPM  ·  ${activeStyle.pillLabel}"
            else -> activeStyle.pillLabel
        }
        if (styleBadge.text != label) styleBadge.text = label
    }

    private fun refreshState() {
        val pinned = PaletteHistoryStore.getPinned(context)
        val rawTitle = MusicListenerService.currentTitle.trim()
        val waiting = rawTitle.isBlank() || rawTitle == "Diffuse Reborn" || rawTitle == "Waiting for music..."
        val isPlaying = !waiting && MusicListenerService.currentIsPlaying

        val title = when {
            !waiting -> rawTitle
            pinned != null -> pinned.title
            else -> "Nothing playing"
        }
        if (titleView.text != title) titleView.text = title
        val rawArtist = MusicListenerService.currentArtist.trim()
        val artist = when {
            !waiting && rawArtist.isNotBlank() && rawArtist != "Waiting for music..." ->
                if (isPlaying) rawArtist else "$rawArtist  ·  Paused"
            !waiting -> "Now playing"
            pinned != null -> if (pinned.artist.isNotBlank()) "Pinned  ·  ${pinned.artist}" else "Pinned vibe"
            else -> "Play music to mirror its palette"
        }
        if (artistView.text != artist) artistView.text = artist
        if (isPlaying != lastIsPlaying) {
            lastIsPlaying = isPlaying
            playPauseBtn.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            playPauseBtn.contentDescription = if (isPlaying) "Pause" else "Play"
            // Pace Desk Stand at 20 fps (120Hz/6) when paused overnight (-33% GPU power/heat)
            // and 30 fps (120Hz/4) while music is actively playing.
            previewView.maxFps = if (isPlaying) 30f else 20f
        }

        refreshStyleBadge()

        val art = if (pinned != null) {
            PaletteHistoryStore.pinnedArtwork?.takeUnless { it.isRecycled }
                ?: MusicListenerService.currentAlbumArt?.takeUnless { it.isRecycled }
        } else {
            MusicListenerService.currentAlbumArt?.takeUnless { it.isRecycled }
        }
        if (art !== lastArtwork) {
            if (art == null) albumArtView.setImageResource(R.drawable.ic_music_placeholder)
            else albumArtView.setImageBitmap(art)
            lastArtwork = art
        }
        albumArtHalo?.alpha = if (art == null) 0f else 0.85f
        albumArtView.alpha = if (art == null) 0.65f else 1f

        val colors = pinned?.colors ?: MusicListenerService.currentColors
        if (colors == lastPalette) return
        renderSwatches(colors)
        lastPalette = colors
        val accent = DiffuseFieldBuilder.accentHighlightColor(colors)
        if (accent != lastAccent) {
            lastAccent = accent
            nowPlayingCard.setGlassAccent(accent)
            val r = (255 * 0.72f + android.graphics.Color.red(accent) * 0.28f).toInt().coerceIn(0, 255)
            val g = (255 * 0.72f + android.graphics.Color.green(accent) * 0.28f).toInt().coerceIn(0, 255)
            val b = (255 * 0.72f + android.graphics.Color.blue(accent) * 0.28f).toInt().coerceIn(0, 255)
            styleBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(android.graphics.Color.argb(42, r, g, b))
                setStroke(dp(1), android.graphics.Color.argb(106, r, g, b))
            }
            albumArtHalo?.background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dp(34).toFloat()
                setColors(
                    intArrayOf(
                        android.graphics.Color.argb(124, android.graphics.Color.red(accent), android.graphics.Color.green(accent), android.graphics.Color.blue(accent)),
                        android.graphics.Color.TRANSPARENT
                    )
                )
            }
        }
    }

    private fun renderSwatches(colors: List<Int>) {
        val resolved = DiffuseFieldBuilder.resolveDisplayColors(colors)
        val count = minOf(5, resolved.size)
        while (swatchesRow.childCount < count) {
            val dot = View(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(dp(1), 0x80FFFFFF.toInt())
                }
            }
            val lp = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                if (swatchesRow.childCount > 0) marginStart = dp(5)
            }
            swatchesRow.addView(dot, lp)
        }
        for (index in 0 until swatchesRow.childCount) {
            val dot = swatchesRow.getChildAt(index)
            dot.visibility = if (index < count) View.VISIBLE else View.GONE
            if (index < count) (dot.background as GradientDrawable).setColor(resolved[index])
        }
    }

    private fun dp(value: Int): Int = (value * density + 0.5f).toInt()
}
