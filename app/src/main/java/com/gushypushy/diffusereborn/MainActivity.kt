package com.gushypushy.diffusereborn

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import kotlin.math.abs
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnPreDraw
import androidx.core.widget.doOnTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {

    private companion object {
        const val REQUEST_AUDIO_PERMISSION = 101
        const val PREFS_NAME = "diffuse_prefs"
        const val PRESETS_NAME = "diffuse_presets"
        const val STATE_TAB = "active_tab"
        const val STATE_ADVANCED = "advanced_expanded"
    }

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var mainScroll: ScrollView
    private lateinit var mainContainer: LinearLayout
    private lateinit var previewView: DiffusePreviewView
    private lateinit var previewScrim: View
    private lateinit var bottomActionBar: View
    private lateinit var previewShowcase: DiffusePreviewView
    private lateinit var rendererPill: TextView
    private lateinit var styleNameView: TextView
    private lateinit var styleDescriptionView: TextView
    private lateinit var styleDotsRow: StyleIndicatorView
    private lateinit var stylePreviewCard: View
    private lateinit var previewFlashOverlay: View
    private lateinit var previewGlassRim: View
    private lateinit var previewHintView: TextView
    private lateinit var styleGridContainer: LinearLayout
    private lateinit var albumArtView: ImageView
    private lateinit var liveDot: View
    private lateinit var titleView: TextView
    private lateinit var artistView: TextView
    private lateinit var mediaControlsRow: View
    private lateinit var btnMediaPlayPause: ImageButton
    private lateinit var permissionBanner: TextView
    private var permissionStatus: TextView? = null
    private var notificationButton: Button? = null
    private var audioButton: Button? = null
    private lateinit var paletteSwatches: AlbumColorStrip
    private lateinit var tabIndicator: View
    private lateinit var tabRow: LinearLayout
    private lateinit var tabBar: View
    private lateinit var tabViews: List<TextView>
    private val pageViews = arrayOfNulls<View>(4)
    private var fullscreenPeekOverlay: View? = null
    private var fullscreenControlsBar: View? = null
    private var peekStyleNameView: TextView? = null
    private var peekMetaView: TextView? = null
    private var lastBottomInsetPx = 0
    private lateinit var topHeaderBar: View
    private var batteryStatusView: TextView? = null
    private var tempoStatusView: TextView? = null
    private var advancedFluidGroup: View? = null
    private lateinit var recentPalettesSection: View
    private lateinit var recentPalettesRow: LinearLayout
    private lateinit var recentVibesHeader: TextView
    private lateinit var btnUnpinVibe: TextView
    private lateinit var topAuraGlow: View
    private lateinit var albumArtHalo: View
    private lateinit var setWallpaperButton: Button
    private var essentialsHintView: TextView? = null
    private var tuneResetHintView: TextView? = null
    private var lastHistoryVersion = -1L
    private var activeTabIndex = 0
    private var activityResumed = false
    private var isFullscreenPeek = false
    private var showcaseScrolledVisible = false
    private var advancedFluidExpanded = false
    private val tabEase = DecelerateInterpolator(2.2f)
    private data class StyleTileViews(
        val tile: LinearLayout,
        val subtitle: TextView,
        val activeDot: View,
        val emblem: StyleEmblemView
    )
    private val styleTiles = LinkedHashMap<RenderStyle, StyleTileViews>()
    private var displayedStyle: RenderStyle? = null
    private val moodChipViews = LinkedHashMap<String, TextView>()
    private val transitionChipViews = LinkedHashMap<TransitionStyle, TextView>()
    private val glassLayouts = ArrayList<LiquidGlassLayout>()
    private val glassCapsules = ArrayList<LiquidGlassCapsule>()
    private val glassSwitches = ArrayList<LiquidGlassSwitch>()
    private var activeMoodLabel: String? = null
    private var lastArtwork: Bitmap? = null
    private var lastPalette: List<Int> = emptyList()
    private var paletteAccent = 0
    private var lastDotTint: Int = 0
    private var lastPlayingState: Boolean? = null
    private var cachedAudioGranted: Boolean = false
    private var livePlaying = false
    private var liveDotVisible = true
    private var displayedBpm = 0
    private var nextTempoCheckNs = 0L
    private var receiverRegistered = false
    private val sliderEdits = SliderEdits()

    private data class SliderSetting(
        val rowId: Int,
        val key: String,
        val label: String,
        val caption: String,
        val defaultValue: Int = 50,
        val max: Int = 100,
        val min: Int = 0,
        val format: (Int) -> String = { "$it%" }
    )

    private fun SliderSetting.readValue() = prefs.getIntCompat(key, defaultValue).coerceIn(min, max)

    private data class SwitchSetting(
        val rowId: Int,
        val key: String,
        val label: String,
        val caption: String,
        val defaultValue: Boolean = false,
        val groupId: Int? = null
    )

    private data class LaunchableApp(val packageName: String, val label: String)
    private var visibleDialog: AlertDialog? = null

    private val sliderSettings = listOf(
        SliderSetting(R.id.rowFluidTurbulence, "fluid_turbulence", "Turbulence", "Amount of folding and mixing in the field.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidDetail, "fluid_detail", "Noise detail", "Fewer layers reduce GPU work.", defaultValue = 3, max = 5, min = 1, format = { if (it == 1) "1 layer" else "$it layers" }),
        SliderSetting(R.id.rowFluidPersistence, "fluid_persistence", "Fine detail strength", "How strongly smaller eddies influence the flow.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidFrequency, "fluid_frequency", "Eddy frequency", "Spacing between layers of turbulent detail.", defaultValue = 15, max = 100),
        SliderSetting(R.id.rowFluidSwirl, "fluid_swirl", "Swirl", "Slowly rotate the warped color field.", defaultValue = 0, max = 100),
        SliderSetting(R.id.rowFluidStretch, "fluid_stretch", "Stretch", "Stretch the fluid horizontally or vertically.", defaultValue = 25, max = 100),
        SliderSetting(R.id.rowFluidDirection, "fluid_direction", "Flow direction", "Direction of continuous movement.", defaultValue = 0, max = 360, format = { "$it°" }),
        SliderSetting(R.id.rowFluidFlow, "fluid_flow", "Flow travel", "Strength of directional movement.", defaultValue = 0, max = 100),
        SliderSetting(R.id.rowFluidMorph, "fluid_morph", "Morph speed", "How quickly the shapes evolve.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidOffsetX, "fluid_offset_x", "Color center X", "Shift the sampled artwork horizontally.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidOffsetY, "fluid_offset_y", "Color center Y", "Shift the sampled artwork vertically.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidContrast, "fluid_contrast", "Field contrast", "Separate or soften the colors in the field.", defaultValue = 50, max = 100),
        SliderSetting(R.id.rowFluidIdleSpeed, "fluid_idle_speed", "Paused motion", "At 0%, the wallpaper comes to rest when music pauses.", defaultValue = 16, max = 100),
        SliderSetting(R.id.rowFluidResponse, "fluid_response", "Pulse response", "How quickly the fluid follows audio energy.", defaultValue = 20, max = 100),
        SliderSetting(R.id.rowFluidTreble, "fluid_treble", "Treble influence", "Mix high frequencies into the audio pulse.", defaultValue = 0, max = 100),
        SliderSetting(R.id.rowAdaptiveTempoStrength, "adaptive_tempo_strength", "Tempo intensity", "How strongly BPM & song energy scale drift speed and pulse snap.", defaultValue = 60, max = 100),
        SliderSetting(R.id.rowFluidFps, "fluid_fps", "Frame rate", "Power saver limits the wallpaper to 30 fps or your lower cap.", defaultValue = 60, max = 60, min = 15, format = { "$it fps" }),
        SliderSetting(R.id.rowOgScale, "og_scale", "Field scale", "Controls how tightly the album colors fill the screen."),
        SliderSetting(R.id.rowOgSpeed, "og_speed", "Drift speed", "The center position is the original, relaxed pace.", format = { String.format(Locale.getDefault(), "%.2f×", it / 50f) }),
        SliderSetting(R.id.rowOgTransition, "og_transition", "Track transition", "Time taken to blend into a new album palette.", defaultValue = 16, max = 60, min = 1, format = { String.format(Locale.getDefault(), "%.1f s", it / 10f) }),
        SliderSetting(R.id.rowBeat, "beat", "Beat pulse", "Sets how strongly low frequencies push the field."),
        SliderSetting(R.id.rowOgStrength, "og_strength", "Pulse strength", "Limits the motion added by each beat."),
        SliderSetting(R.id.rowSat, "sat", "Saturation", "Adds or softens color from the current artwork."),
        SliderSetting(R.id.rowBright, "bright", "Brightness", "Adjusts the overall light level of the field."),
        SliderSetting(R.id.rowHue, "hue_shift", "Hue shift", "Rotate the palette without changing its structure.", defaultValue = 0, max = 360, format = { "$it°" }),
        SliderSetting(R.id.rowVignette, "vignette", "Vignette", "Darken the edges to give the center more depth.", defaultValue = 0),
        SliderSetting(R.id.rowGrain, "grain", "Film grain", "A fine texture that helps break up smooth gradients.", defaultValue = 22),
        SliderSetting(R.id.rowCenterSize, "center_size", "Artwork size", "Size of the optional cover image."),
        SliderSetting(R.id.rowCenterBlur, "center_blur", "Artwork blur", "Soften the optional cover image.", defaultValue = 0),
        SliderSetting(R.id.rowCenterOpacity, "center_opacity", "Artwork opacity", "Transparency of the optional cover image.", defaultValue = 100),
        SliderSetting(R.id.rowWidgetScale, "widget_scale", "Text size", "Scale the title and artist on the wallpaper."),
        SliderSetting(R.id.rowPosX, "pos_x", "Horizontal position", "Move the now-playing overlay left or right."),
        SliderSetting(R.id.rowPosY, "pos_y", "Vertical position", "Move the now-playing overlay up or down.")
    )

    private val switchSettings = listOf(
        SwitchSetting(R.id.rowInkTrails, "ink_trails", "Ink Trails", "Drag across empty space on the home screen to leave a ribbon of album color.", defaultValue = true),
        SwitchSetting(R.id.rowAdaptiveTempo, "adaptive_tempo", "Adaptive tempo", "Slows drift on chill tracks and tightens motion on upbeat music.", defaultValue = true, groupId = R.id.groupAdaptiveTempo),
        SwitchSetting(R.id.rowCenterArt, "center_art_on", "Center artwork", "Show the current cover in the wallpaper.", groupId = R.id.groupCenterArt),
        SwitchSetting(R.id.rowWidget, "widget_on", "Now-playing overlay", "Show the track title and artist.", defaultValue = true, groupId = R.id.groupWidget),
        SwitchSetting(R.id.rowPowerSaver, "power_saver", "Power saver", "Limit motion to 30 fps and reduce detail on demanding styles."),
        SwitchSetting(R.id.rowChargingPulse, "charging_pulse", "Charging pulse", "Fire a crystal refractive wave when plugging in a charger.", defaultValue = true),
        SwitchSetting(R.id.rowOledShield, "oled_low_battery_shield", "Low-battery OLED shield", "Dim brightness, deepen OLED blacks, and pause audio below 15%.", defaultValue = true),
        SwitchSetting(R.id.rowForceDark, "force_dark_icons", "Dark system icons", "Use dark launcher icons when supported."),
        SwitchSetting(R.id.rowDebug, "debug_mode", "Show frame rate", "Display renderer frame rate on the wallpaper.")
    )

    private val metadataReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == MusicListenerService.ACTION_METADATA_CHANGED) {
                refreshNowPlaying()
                refreshTempoStatus(cachedAudioGranted)
            }
        }
    }

    // Share the visible preview's cadence. A separate repeating animator for a 6dp dot would
    // otherwise keep compositing the entire activity at the panel refresh rate.
    private val onPreviewFrame = android.view.Choreographer.FrameCallback { frameNs ->
        flushSliderEdits()
        if (livePlaying && liveDotVisible) {
            val phase = (frameNs % 1_900_000_000L) * (2.0 * Math.PI / 1_900_000_000.0)
            liveDot.alpha = 0.69f + 0.31f * kotlin.math.cos(phase).toFloat()
        }
        if (livePlaying && frameNs >= nextTempoCheckNs) {
            nextTempoCheckNs = frameNs + 2_500_000_000L
            if (displayedBpm != AdaptiveTempoTracker.liveBpm) refreshNowPlaying()
            if (activeTabIndex == 1) refreshTempoStatus(cachedAudioGranted)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        setContentView(R.layout.activity_main)
        // Drop the cold-start dark window background once laid out since previewView paints an
        // opaque full-screen quad every frame (saves 1 full 1080x2340 overdraw pass per frame).
        window.decorView.post { window.setBackgroundDrawable(null) }
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mainScroll = findViewById(R.id.mainScroll)
        mainContainer = findViewById(R.id.mainContainer)
        previewView = findViewById(R.id.previewView)
        previewScrim = findViewById(R.id.previewScrim)
        bottomActionBar = findViewById(R.id.bottomActionBar)
        previewShowcase = findViewById(R.id.previewShowcase)
        rendererPill = findViewById(R.id.textRendererPill)
        styleNameView = findViewById(R.id.textStyleName)
        styleDescriptionView = findViewById(R.id.textStyleDescription)
        styleDotsRow = findViewById(R.id.styleDotsRow)
        stylePreviewCard = findViewById(R.id.stylePreviewCard)
        previewFlashOverlay = findViewById(R.id.previewFlashOverlay)
        previewGlassRim = findViewById(R.id.previewGlassRim)
        previewHintView = findViewById(R.id.textPreviewHint)
        styleGridContainer = findViewById(R.id.styleGridContainer)
        albumArtView = findViewById(R.id.imgAlbumArt)
        liveDot = findViewById(R.id.liveDot)
        titleView = findViewById(R.id.textTrackTitle)
        artistView = findViewById(R.id.textTrackArtist)
        mediaControlsRow = findViewById(R.id.mediaControlsRow)
        // Leave room for the track title on compact screens and with larger text.
        if (useCompactLayout()) {
            val island = findViewById<LinearLayout>(R.id.nowPlayingIsland)
            (mediaControlsRow.parent as ViewGroup).removeView(mediaControlsRow)
            island.addView(mediaControlsRow, 1, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })
            (mediaControlsRow as LinearLayout).gravity = android.view.Gravity.CENTER
        }
        btnMediaPlayPause = findViewById(R.id.btnMediaPlayPause)
        permissionBanner = findViewById(R.id.bannerPermission)
        paletteSwatches = findViewById(R.id.paletteSwatches)
        tabIndicator = findViewById(R.id.tabIndicator)
        tabRow = findViewById(R.id.tabRow)
        tabBar = findViewById(R.id.tabBarContainer)
        topHeaderBar = findViewById(R.id.topHeaderBar)
        recentPalettesSection = findViewById(R.id.recentPalettesSection)
        recentPalettesRow = findViewById(R.id.recentPalettesRow)
        recentVibesHeader = findViewById(R.id.textRecentVibesHeader)
        btnUnpinVibe = findViewById(R.id.btnUnpinVibe)
        topAuraGlow = findViewById(R.id.topAuraGlow)
        albumArtHalo = findViewById(R.id.albumArtHalo)
        setWallpaperButton = findViewById(R.id.btnSetWallpaper)
        essentialsHintView = findViewById(R.id.textEssentialsHint)
        PaletteHistoryStore.ensureLoaded(this)

        // Lock both preview surfaces to exact 120 Hz LTPO divisors:
        // - Ambient Kawase backdrop at 12 fps (120/10): sub-pixel smooth, cuts full-screen Settings
        //   overdraw & Liquid Glass card re-compositing by 40% vs 20 fps.
        // - Hero Showcase lens at 40 fps (120/3): eliminates 45 fps uneven VSync judder while
        //   Full-Screen Peek switches smoothly to sharp 60 fps AGSL.
        previewView.backdropSoftMode = true
        previewView.maxFps = 12f
        previewShowcase.maxFps = 40f

        collectLiquidGlassViews(findViewById(R.id.rootFrame))
        installWindowInsets()
        bindScrollParallax()
        advancedFluidExpanded = savedInstanceState?.getBoolean(STATE_ADVANCED) ?: false
        bindTabNavigation(savedInstanceState?.getInt(STATE_TAB) ?: 0)
        bindStylePicker()
        bindTransitionPicker()
        bindFullscreenPeek()
        bindSliders(findViewById(R.id.pageStyles))
        bindSwitches(findViewById(R.id.pageStyles))
        bindActions()
        if (savedInstanceState == null) runEntranceAnimation()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        flushSliderEdits()
        outState.putInt(STATE_TAB, activeTabIndex)
        outState.putBoolean(STATE_ADVANCED, advancedFluidExpanded)
        super.onSaveInstanceState(outState)
    }

    private fun runEntranceAnimation() {
        mainContainer.alpha = 0f
        mainContainer.translationY = dp(12).toFloat()
        mainContainer.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(260L)
            .setInterpolator(tabEase)
            .start()
    }

    private fun syncShowcasePlayback() {
        val showLens = activeTabIndex == 0 || activeTabIndex == 1
        val settingsVisible = activityResumed && !isFullscreenPeek
        val shouldRun = settingsVisible && showLens && showcaseScrolledVisible
        previewShowcase.frameObserver = if (shouldRun) onPreviewFrame else null
        previewView.frameObserver = if (settingsVisible && !shouldRun) onPreviewFrame else null
        if (shouldRun) previewShowcase.onResume() else previewShowcase.onPause()
    }

    private fun bindScrollParallax() {
        val fadeDistance = dp(72).toFloat()
        val topGap = dp(8)
        val minimum = dp(12)
        val dotRect = android.graphics.Rect()
        fun updateChrome() {
            val scrollY = mainScroll.scrollY
            val progress = (scrollY / fadeDistance).coerceIn(0f, 1f)
            topHeaderBar.alpha = 1f - progress * 0.55f
            topHeaderBar.translationY = -scrollY * 0.12f
            topAuraGlow.alpha = 1f - progress * 0.45f

            // These children are in mainContainer coordinates. Keep the actual controls (including
            // touch, focus and selection) above the scrolled content without adding a second bar.
            val shift = (scrollY + topGap - tabBar.top).coerceAtLeast(0)
            tabBar.translationY = shift.toFloat()
            if (tabBar.isActivated != (shift > 0)) tabBar.isActivated = shift > 0
            val visibleTop = tabBar.bottom + shift
            val visibleBottom = scrollY + mainScroll.height - mainScroll.paddingTop - bottomActionBar.height
            val visibleNow = stylePreviewCard.visibility == View.VISIBLE &&
                minOf(stylePreviewCard.bottom, visibleBottom) - maxOf(stylePreviewCard.top, visibleTop) > minimum
            liveDotVisible = shift == 0 && liveDot.getLocalVisibleRect(dotRect)
            if (visibleNow != showcaseScrolledVisible) {
                showcaseScrolledVisible = visibleNow
                syncShowcasePlayback()
            }
        }
        mainScroll.setOnScrollChangeListener { _, _, _, _, _ -> updateChrome() }
        val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateChrome() }
        tabBar.addOnLayoutChangeListener(layout)
        stylePreviewCard.addOnLayoutChangeListener(layout)
        mainScroll.addOnLayoutChangeListener(layout)
        bottomActionBar.addOnLayoutChangeListener(layout)
    }

    private fun collectLiquidGlassViews(view: View) {
        when (view) {
            is LiquidGlassLayout -> {
                glassLayouts.add(view)
                if (lastDotTint != 0) view.setGlassAccent(lastDotTint)
            }
            is LiquidGlassCapsule -> {
                glassCapsules.add(view)
                if (lastDotTint != 0) view.setGlassAccent(lastDotTint)
            }
            is LiquidGlassSwitch -> {
                glassSwitches.add(view)
                if (lastDotTint != 0) view.setAccentColor(lastDotTint)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectLiquidGlassViews(view.getChildAt(i))
            }
        }
    }

    private fun applyBackdropBlur(blurred: Boolean) {
        previewView.backdropSoftMode = blurred
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            previewView.setRenderEffect(null)
        }
    }

    private fun installWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(mainScroll) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            mainScroll.setPadding(0, safe.top, 0, 0)
            mainContainer.setPaddingRelative(
                dp(20) + safe.left,
                dp(18),
                dp(20) + safe.right,
                dp(124) + safe.bottom
            )
            bottomActionBar.setPaddingRelative(
                dp(24) + safe.left,
                dp(22),
                dp(24) + safe.right,
                dp(14) + safe.bottom
            )
            lastBottomInsetPx = safe.bottom
            val peekParams = fullscreenControlsBar?.layoutParams as? ViewGroup.MarginLayoutParams
            if (peekParams != null) {
                peekParams.bottomMargin = dp(24) + safe.bottom
                fullscreenControlsBar?.layoutParams = peekParams
            }
            insets
        }
        ViewCompat.requestApplyInsets(mainScroll)
    }

    private fun bindTabNavigation(initialTab: Int) {
        tabViews = listOf(
            findViewById(R.id.tabStyles),
            findViewById(R.id.tabTune),
            findViewById(R.id.tabOverlays),
            findViewById(R.id.tabSystem)
        )
        pageViews[0] = findViewById(R.id.pageStyles)
        tabRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            positionTabIndicator(activeTabIndex, animate = false)
        }
        for ((index, tab) in tabViews.withIndex()) {
            tab.setOnClickListener {
                tab.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (index == activeTabIndex) mainScroll.smoothScrollTo(0, 0)
                else selectTab(index, animate = true)
            }
        }
        selectTab(initialTab, animate = false)
    }

    /**
     * Inflates hidden tabs (`Tune`, `Overlays`, `System`) on first visit via [android.view.ViewStub],
     * cutting cold-start view hierarchy from ~520 views down to ~180 views (~65% fewer RenderNodes).
     */
    private fun ensurePageInflated(index: Int): View? {
        pageViews[index]?.let { return it }
        val stubId = when (index) {
            1 -> R.id.stubPageTune
            2 -> R.id.stubPageOverlays
            3 -> R.id.stubPageSystem
            else -> return pageViews[0]
        }
        val stub = findViewById<android.view.ViewStub>(stubId) ?: return null
        val inflated = stub.inflate()
        pageViews[index] = inflated
        collectLiquidGlassViews(inflated)
        bindSliders(inflated)
        bindSwitches(inflated)
        when (index) {
            1 -> bindTunePage(inflated)
            2 -> bindOverlaysPage(inflated)
            3 -> bindSystemPage(inflated)
        }
        return inflated
    }

    private fun bindTunePage(root: View) {
        tempoStatusView = root.findViewById(R.id.textTempoStatus)
        tuneResetHintView = root.findViewById(R.id.textTuneResetHint)
        updateCustomizedSliderHint()
        audioButton = root.findViewById<Button>(R.id.btnAudioPermission)?.also { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener {
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    showToast("Audio response is enabled.")
                } else {
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(android.Manifest.permission.RECORD_AUDIO),
                        REQUEST_AUDIO_PERMISSION
                    )
                }
            }
        }
        bindQuickMoods(root)
        val toggleAdvancedBtn = root.requireViewById<Button>(R.id.btnToggleAdvancedFluid)
        attachGlassPressSpring(toggleAdvancedBtn)
        if (advancedFluidExpanded) setAdvanced(root, true, animate = false)
        toggleAdvancedBtn.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setAdvanced(root, !advancedFluidExpanded, animate = true)
        }
        refreshPermissionState()
    }

    private fun setAdvanced(root: View, expanded: Boolean, animate: Boolean) {
        advancedFluidExpanded = expanded
        if (expanded && advancedFluidGroup == null) {
            val group = root.requireViewById<android.view.ViewStub>(R.id.stubAdvancedFluid).inflate()
            advancedFluidGroup = group
            bindSliders(group)
        }
        val toggle = root.requireViewById<Button>(R.id.btnToggleAdvancedFluid)
        toggle.isSelected = expanded
        toggle.text = if (expanded) "Advanced noise & vectors  −" else "Advanced noise & vectors  +"
        updateExpandableGroup(R.id.groupAdvancedFluid, expanded, animate)
    }

    private fun bindOverlaysPage(root: View) {
        root.findViewById<Button>(R.id.btnPinWidget)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                requestPinHomeWidget()
            }
        }
        root.findViewById<Button>(R.id.btnLaunchDeskMode)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                startActivity(Intent(this, DeskModeActivity::class.java))
            }
        }
        root.findViewById<Button>(R.id.btnDreamSettings)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                runCatching { startActivity(Intent(Settings.ACTION_DREAM_SETTINGS)) }
                    .onFailure {
                        showToast("Open Android Settings → Display → Screen saver and choose Diffuse Desk Stand.")
                    }
            }
        }
        root.findViewById<Button>(R.id.btnWhitelist)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { showAppFilterDialog(allowList = true) }
        }
        root.findViewById<Button>(R.id.btnBlacklist)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { showAppFilterDialog(allowList = false) }
        }
        updateSourceButtonLabels()
    }

    private fun bindSystemPage(root: View) {
        permissionStatus = root.findViewById(R.id.textPermissionStatus)
        batteryStatusView = root.findViewById(R.id.textBatteryStatus)
        notificationButton = root.findViewById<Button>(R.id.btnNotifPerm)?.also { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { openNotificationAccessSettings() }
        }
        root.findViewById<Button>(R.id.btnTestChargePulse)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                sendBroadcast(Intent(DiffuseWallpaperService.ACTION_CHARGE_PULSE).setPackage(packageName))
                previewView.triggerPulse(1.25f)
                previewShowcase.triggerPulse(1.25f)
                showToast("Charging pulse sent to live wallpaper")
            }
        }
        root.findViewById<Button>(R.id.btnSavePreset)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { showSavePresetDialog() }
        }
        root.findViewById<Button>(R.id.btnLoadPreset)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { showLoadPresetDialog() }
        }
        root.findViewById<Button>(R.id.btnResetAll)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { confirmReset() }
        }
        refreshPermissionState()
        refreshBatteryStatus()
    }

    private fun openNotificationAccessSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            .onFailure { showToast("Open Android Settings and enable notification access for Diffuse Reborn.") }
    }

    private fun positionTabIndicator(index: Int, animate: Boolean) {
        val totalWidth = tabRow.width
        if (totalWidth <= 0 || tabViews.isEmpty()) return
        val segmentWidth = totalWidth / tabViews.size
        if (tabIndicator.layoutParams.width != segmentWidth) {
            tabIndicator.layoutParams.width = segmentWidth
            tabIndicator.requestLayout()
        }
        val targetX = if (tabRow.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            (tabViews[index].right - totalWidth).toFloat()
        } else tabViews[index].left.toFloat()
        if (animate) {
            tabIndicator.animate().cancel()
            tabIndicator.animate()
                .translationX(targetX)
                .scaleX(1.06f)
                .setDuration(140L)
                .setInterpolator(tabEase)
                .withEndAction {
                    tabIndicator.animate()
                        .scaleX(1.0f)
                        .setDuration(120L)
                        .setInterpolator(tabEase)
                        .start()
                }
                .start()
        } else {
            tabIndicator.translationX = targetX
            tabIndicator.scaleX = 1.0f
        }
    }

    private fun selectTab(index: Int, animate: Boolean) {
        val clamped = index.coerceIn(0, pageViews.lastIndex)
        val changed = clamped != activeTabIndex
        if (changed) flushSliderEdits()
        val targetPage = ensurePageInflated(clamped)
        activeTabIndex = clamped
        for ((i, tab) in tabViews.withIndex()) {
            val selected = i == clamped
            tab.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xCCFFFFFF.toInt())
            tab.isSelected = selected
        }
        positionTabIndicator(clamped, animate = animate)

        // Morph the single shared live shader lens: full hero on Styles, crisp live monitor on Tune,
        // collapsed (zero GPU work) on Overlays & System.
        val lensVisible = clamped == 0 || clamped == 1
        stylePreviewCard.visibility = if (lensVisible) View.VISIBLE else View.GONE
        if (lensVisible) {
            val targetH = if (clamped == 0) dp(216) else dp(136)
            val lp = stylePreviewCard.layoutParams
            if (lp.height != targetH) {
                lp.height = targetH
                stylePreviewCard.layoutParams = lp
            }
            val fullMode = clamped == 0
            styleDescriptionView.visibility = if (fullMode) View.VISIBLE else View.GONE
            styleDotsRow.visibility = if (fullMode) View.VISIBLE else View.GONE
            updatePreviewHintLabel()
        }

        for (i in pageViews.indices) {
            pageViews[i]?.visibility = if (i == clamped) View.VISIBLE else View.GONE
        }
        // Lightweight GPU-only page reveal (alpha + subtle rise) avoids AutoTransition's full-tree
        // layout capture jank when switching tabs on 120 Hz displays.
        if (animate && changed && targetPage != null) {
            val top = if (tabBar.isActivated) (tabBar.top - dp(8)).coerceAtLeast(0) else 0
            if (mainScroll.scrollY != top) mainScroll.scrollTo(0, top)
            targetPage.animate().cancel()
            targetPage.alpha = 0f
            targetPage.translationY = dp(8).toFloat()
            targetPage.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(175L)
                .setInterpolator(tabEase)
                .start()
        }
        if (clamped == 3) refreshBatteryStatus()
        if (clamped == 1) refreshTempoStatus(cachedAudioGranted)
        syncShowcasePlayback()
    }

    private fun updatePreviewHintLabel(
        activeStyle: RenderStyle = RenderStyle.fromPreference(
            prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
        )
    ) {
        previewHintView.text = if (activeTabIndex == 0) {
            "${activeStyle.ordinal + 1} / ${RenderStyle.entries.size}  ·  TAP TO PULSE"
        } else {
            "FULL SCREEN"
        }
    }

    private fun attachStyleSwipeGesture(
        target: View,
        onSwipeDown: (() -> Unit)? = null,
        onSingleTap: () -> Unit
    ) {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onSingleTap()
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
                if (onSwipeDown != null && dy > dp(64) && dy > abs(dx) * 1.35f && velocityY > 260f) {
                    target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSwipeDown()
                    return true
                }
                if (abs(dx) > dp(42) && abs(dx) > abs(dy) * 1.25f && abs(velocityX) > 220f) {
                    target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val current = RenderStyle.fromPreference(
                        prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
                    )
                    val next = if (dx < 0f) RenderStyle.next(current) else RenderStyle.previous(current)
                    selectRenderStyle(next)
                    return true
                }
                return false
            }
        })
        var downX = 0f
        var downY = 0f
        val maxTiltPx = dp(8).toFloat()
        target.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (abs(dx) > dp(12) && abs(dx) > abs(dy)) {
                        target.parent?.requestDisallowInterceptTouchEvent(true)
                        if (target === stylePreviewCard) {
                            target.translationX = (dx * 0.08f).coerceIn(-maxTiltPx, maxTiltPx)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (target === stylePreviewCard && target.translationX != 0f) {
                        target.animate().cancel()
                        target.animate().translationX(0f).setDuration(190L).setInterpolator(tabEase).start()
                    }
                }
            }
            detector.onTouchEvent(event)
        }
    }

    private fun bindFullscreenPeek() {
        val openPeek = View.OnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            enterFullscreenPeek()
        }
        findViewById<View>(R.id.btnExpandPreview)?.let {
            attachGlassPressSpring(it)
            it.setOnClickListener(openPeek)
        }
        attachGlassPressSpring(previewHintView)
        previewHintView.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (activeTabIndex == 1) {
                enterFullscreenPeek()
            } else {
                previewShowcase.triggerPulse(1.0f)
                previewView.triggerPulse(0.75f)
            }
        }
        findViewById<View>(R.id.btnBottomPeek)?.setOnClickListener(openPeek)
    }

    private fun ensureFullscreenPeekInflated(): View? {
        fullscreenPeekOverlay?.let { return it }
        val stub = findViewById<android.view.ViewStub>(R.id.stubFullscreenPeek) ?: return null
        val overlay = stub.inflate()
        fullscreenPeekOverlay = overlay
        fullscreenControlsBar = overlay.findViewById(R.id.fullscreenControlsBar)
        peekStyleNameView = overlay.findViewById(R.id.textPeekStyleName)
        peekMetaView = overlay.findViewById(R.id.textPeekMeta)
        collectLiquidGlassViews(overlay)

        val peekParams = fullscreenControlsBar?.layoutParams as? ViewGroup.MarginLayoutParams
        if (peekParams != null) {
            peekParams.bottomMargin = dp(24) + lastBottomInsetPx
            fullscreenControlsBar?.layoutParams = peekParams
        }

        overlay.findViewById<View>(R.id.fullscreenTapSurface)?.let { surface ->
            attachStyleSwipeGesture(surface, onSwipeDown = { exitFullscreenPeek() }) {
                previewView.triggerPulse(1.0f)
            }
        }
        overlay.findViewById<View>(R.id.btnPeekPrev)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val current = RenderStyle.fromPreference(
                    prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
                )
                selectRenderStyle(RenderStyle.previous(current))
            }
        }
        overlay.findViewById<View>(R.id.btnPeekNext)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val current = RenderStyle.fromPreference(
                    prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
                )
                selectRenderStyle(RenderStyle.next(current))
            }
        }
        overlay.findViewById<View>(R.id.btnPeekClose)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                exitFullscreenPeek()
            }
        }
        refreshStyleSelection()
        return overlay
    }

    private fun enterFullscreenPeek() {
        if (isFullscreenPeek) return
        val overlay = ensureFullscreenPeekInflated() ?: return
        val controls = fullscreenControlsBar ?: return
        flushSliderEdits()
        isFullscreenPeek = true
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        syncShowcasePlayback()
        topAuraGlow.visibility = View.INVISIBLE
        previewView.maxFps = 60f
        applyBackdropBlur(false)
        mainScroll.animate().alpha(0f).setDuration(200L).withEndAction {
            if (isFullscreenPeek) mainScroll.visibility = View.INVISIBLE
        }.start()
        bottomActionBar.animate().alpha(0f).setDuration(180L).withEndAction {
            if (isFullscreenPeek) bottomActionBar.visibility = View.INVISIBLE
        }.start()
        previewScrim.animate().alpha(0f).setDuration(220L).start()

        overlay.alpha = 0f
        overlay.visibility = View.VISIBLE
        controls.translationY = dp(20).toFloat()
        overlay.animate().alpha(1f).setDuration(220L).start()
        controls.animate()
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(tabEase)
            .start()
        previewView.triggerPulse(0.7f)
    }

    private fun exitFullscreenPeek() {
        if (!isFullscreenPeek) return
        isFullscreenPeek = false
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        previewView.maxFps = 12f
        applyBackdropBlur(true)
        fullscreenPeekOverlay?.let { overlay ->
            overlay.animate().alpha(0f).setDuration(180L).withEndAction {
                if (!isFullscreenPeek) overlay.visibility = View.GONE
            }.start()
        }

        mainScroll.visibility = View.VISIBLE
        topAuraGlow.visibility = View.VISIBLE
        bottomActionBar.visibility = View.VISIBLE
        mainScroll.animate().alpha(1f).setDuration(220L).start()
        bottomActionBar.animate().alpha(1f).setDuration(220L).start()
        previewScrim.animate().alpha(1f).setDuration(220L).start()
        syncShowcasePlayback()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (isFullscreenPeek) {
            exitFullscreenPeek()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun useCompactLayout(): Boolean = with(resources.configuration) {
        screenWidthDp / fontScale < 365f
    }

    private fun bindStylePicker() {
        styleGridContainer.removeAllViews()
        styleTiles.clear()
        val columns = if (useCompactLayout()) 1 else 2
        val rows = RenderStyle.entries.chunked(columns)
        for ((rowIndex, pair) in rows.withIndex()) {
            val rowLayout = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIndex > 0) topMargin = dp(10)
                }
            }
            for ((colIndex, style) in pair.withIndex()) {
                val tileViews = createStyleTile(style)
                val tileParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (colIndex > 0) marginStart = dp(10)
                }
                rowLayout.addView(tileViews.tile, tileParams)
                styleTiles[style] = tileViews
            }
            if (pair.size < columns) {
                val spacer = View(this)
                rowLayout.addView(
                    spacer,
                    LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = dp(10) }
                )
            }
            styleGridContainer.addView(rowLayout)
        }

        attachStyleSwipeGesture(stylePreviewCard) {
            previewShowcase.triggerPulse(1.0f)
            previewView.triggerPulse(0.75f)
        }
        attachGlassPressSpring(rendererPill)
        rendererPill.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val current = RenderStyle.fromPreference(
                prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
            )
            selectRenderStyle(RenderStyle.next(current))
        }
    }

    private fun bindTransitionPicker() {
        val row = findViewById<LinearLayout>(R.id.transitionStylesRow) ?: return
        row.removeAllViews()
        transitionChipViews.clear()
        for ((index, style) in TransitionStyle.entries.withIndex()) {
            val chip = TextView(this).apply {
                text = style.shortLabel
                setTextColor(0xE8FFFFFF.toInt())
                textSize = 12.5f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setBackgroundResource(R.drawable.liquid_chip_bg)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                isFocusable = true
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) marginStart = dp(8)
            }
            attachGlassPressSpring(chip)
            chip.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                prefs.edit().putString(TransitionStyle.PREF_KEY, style.prefValue).apply()
                refreshTransitionSelection(style)
                // Demo the newly selected transition live on both preview lenses!
                previewShowcase.triggerTransitionDemo()
                previewView.triggerTransitionDemo()
            }
            transitionChipViews[style] = chip
            row.addView(chip, params)
        }
        refreshTransitionSelection()
    }

    private fun refreshTransitionSelection(
        active: TransitionStyle = TransitionStyle.fromPreference(
            prefs.getString(TransitionStyle.PREF_KEY, TransitionStyle.CROSSFADE.prefValue)
        )
    ) {
        for ((style, chip) in transitionChipViews) {
            val selected = style == active
            chip.setBackgroundResource(
                if (selected) R.drawable.liquid_glass_tab_selected else R.drawable.liquid_chip_bg
            )
            chip.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xC8FFFFFF.toInt())
        }
    }

    private data class QuickMood(
        val label: String,
        val ints: Map<String, Int>,
        val booleans: Map<String, Boolean> = emptyMap()
    )

    private fun bindQuickMoods(root: View) {
        val row = root.findViewById<LinearLayout>(R.id.quickMoodsRow) ?: return
        row.removeAllViews()
        moodChipViews.clear()
        val moods = listOf(
            QuickMood(
                label = "Balanced",
                ints = mapOf(
                    "og_scale" to 50, "og_speed" to 50, "sat" to 50, "bright" to 50,
                    "fluid_contrast" to 50, "fluid_turbulence" to 50, "vignette" to 0,
                    "beat" to 50, "og_strength" to 50, "fluid_detail" to 3, "fluid_fps" to 60
                ),
                booleans = mapOf("power_saver" to false)
            ),
            QuickMood(
                label = "Vivid",
                ints = mapOf(
                    "sat" to 74, "bright" to 56, "fluid_contrast" to 60,
                    "beat" to 70, "og_strength" to 66, "fluid_turbulence" to 60, "vignette" to 12
                )
            ),
            QuickMood(
                label = "Dreamy",
                ints = mapOf(
                    "og_scale" to 72, "og_speed" to 32, "sat" to 46, "bright" to 48,
                    "fluid_contrast" to 42, "fluid_turbulence" to 34, "vignette" to 24
                )
            ),
            QuickMood(
                label = "OLED Deep",
                ints = mapOf(
                    "bright" to 34, "sat" to 64, "fluid_contrast" to 64,
                    "vignette" to 52, "grain" to 18
                )
            ),
            QuickMood(
                label = "Eco Battery",
                ints = mapOf(
                    "fluid_fps" to 30, "fluid_detail" to 2, "fluid_idle_speed" to 8,
                    "bright" to 44, "vignette" to 30
                ),
                booleans = mapOf("power_saver" to true)
            )
        )
        for ((index, mood) in moods.withIndex()) {
            val chip = TextView(this).apply {
                text = mood.label
                setTextColor(0xE8FFFFFF.toInt())
                textSize = 12.5f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setBackgroundResource(R.drawable.liquid_chip_bg)
                setPadding(dp(15), dp(9), dp(15), dp(9))
                isClickable = true
                isFocusable = true
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) marginStart = dp(8)
            }
            attachGlassPressSpring(chip)
            chip.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                flushSliderEdits()
                val editor = prefs.edit()
                mood.ints.forEach { (k, v) -> editor.putInt(k, v) }
                mood.booleans.forEach { (k, v) -> editor.putBoolean(k, v) }
                editor.apply()
                setActiveMoodChip(mood.label)
                refreshSettingsControls()
                previewShowcase.triggerPulse(0.8f)
                previewView.triggerPulse(0.75f)
                showToast("${mood.label} vibe applied")
            }
            moodChipViews[mood.label] = chip
            row.addView(chip, params)
        }
    }

    private fun setActiveMoodChip(label: String?) {
        activeMoodLabel = label
        for ((name, chip) in moodChipViews) {
            val active = name == label
            chip.setBackgroundResource(
                if (active) R.drawable.liquid_glass_tab_selected else R.drawable.liquid_chip_bg
            )
            chip.setTextColor(if (active) 0xFFFFFFFF.toInt() else 0xD8FFFFFF.toInt())
        }
    }

    private fun createStyleTile(style: RenderStyle): StyleTileViews {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(66)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setBackgroundResource(R.drawable.style_tile_bg)
            contentDescription = "${style.prefValue}. ${style.subtitle}"
        }

        val emblem = StyleEmblemView(this, style)
        tile.addView(emblem, LinearLayout.LayoutParams(dp(30), dp(30)))

        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        val titleText = TextView(this).apply {
            text = style.prefValue
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleRow.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val activeDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFFFFFFF.toInt())
            }
            visibility = View.INVISIBLE
        }
        titleRow.addView(
            activeDot,
            LinearLayout.LayoutParams(dp(5), dp(5)).apply { marginStart = dp(5) }
        )
        textColumn.addView(titleRow)

        val subtitleText = TextView(this).apply {
            text = style.subtitle
            setTextColor(0x94FFFFFF.toInt())
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        textColumn.addView(
            subtitleText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
            }
        )

        tile.addView(
            textColumn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
            }
        )

        tile.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            view.animate().cancel()
            view.scaleX = 0.96f
            view.scaleY = 0.96f
            view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(tabEase)
                .start()
            selectRenderStyle(style)
        }
        return StyleTileViews(tile, subtitleText, activeDot, emblem)
    }

    private fun selectRenderStyle(style: RenderStyle) {
        if (style != displayedStyle) {
            prefs.edit().putString(RenderStyle.PREF_KEY, style.prefValue).apply()
            refreshStyleSelection(style)
            refreshBatteryStatus()
            DiffuseAppWidgetProvider.requestUpdate(this)
        }
        previewView.triggerPulse(0.65f)
        if (isFullscreenPeek) {
            peekStyleNameView?.let { p ->
                p.animate().cancel()
                p.alpha = 0.55f
                p.animate().alpha(1f).setDuration(190L).setInterpolator(tabEase).start()
            }
            return
        }
        if (activeTabIndex > 1 || !showcaseScrolledVisible) return
        previewShowcase.triggerPulse(0.75f)
        // Subtle optical specular flash, typography crossfade & glass breath on the showcase lens.
        styleNameView.animate().cancel()
        styleNameView.alpha = 0.55f
        styleNameView.animate().alpha(1f).setDuration(190L).setInterpolator(tabEase).start()
        previewFlashOverlay.animate().cancel()
        previewFlashOverlay.alpha = 0.16f
        previewFlashOverlay.animate().alpha(0f).setDuration(240L).setInterpolator(tabEase).start()
        stylePreviewCard.animate().cancel()
        stylePreviewCard.scaleX = 0.988f
        stylePreviewCard.scaleY = 0.988f
        stylePreviewCard.animate().translationX(0f).scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(tabEase).start()
    }

    private fun refreshStyleSelection(
        activeStyle: RenderStyle = RenderStyle.fromPreference(
            prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
        )
    ) {
        peekStyleNameView?.text = activeStyle.prefValue
        peekMetaView?.text = "${activeStyle.ordinal + 1} / ${RenderStyle.entries.size}  ·  Swipe or tap"
        val activeDotColor = activeDotHarmonizedColor()
        styleDotsRow.select(activeStyle, activeDotColor, activityResumed && !isFullscreenPeek)
        (styleTiles[activeStyle]?.activeDot?.background as? GradientDrawable)?.setColor(activeDotColor)
        if (displayedStyle == activeStyle) return
        displayedStyle = activeStyle
        rendererPill.text = activeStyle.pillLabel
        rendererPill.contentDescription = "${activeStyle.prefValue}. Tap for next style"
        styleNameView.text = activeStyle.prefValue
        styleDescriptionView.text = activeStyle.description
        updatePreviewHintLabel(activeStyle)
        for ((style, views) in styleTiles) {
            val selected = style == activeStyle
            if (views.tile.isSelected == selected) continue
            views.tile.setBackgroundResource(
                if (selected) R.drawable.style_tile_selected_bg else R.drawable.style_tile_bg
            )
            views.tile.isSelected = selected
            views.subtitle.setTextColor(if (selected) 0xE6FFFFFF.toInt() else 0x94FFFFFF.toInt())
            views.activeDot.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            views.emblem.setActive(selected)
        }
    }

    private fun activeDotHarmonizedColor(): Int {
        val tint = if (lastDotTint != 0) lastDotTint else return 0xF5FFFFFF.toInt()
        val r = (255 * 0.55f + Color.red(tint) * 0.45f).toInt().coerceIn(0, 255)
        val g = (255 * 0.55f + Color.green(tint) * 0.45f).toInt().coerceIn(0, 255)
        val b = (255 * 0.55f + Color.blue(tint) * 0.45f).toInt().coerceIn(0, 255)
        return Color.argb(248, r, g, b)
    }

    private fun showSliderValue(value: TextView, setting: SliderSetting, progress: Int) {
        val label = setting.format(progress)
        if (value.text != label) value.text = label
        val modified = progress != setting.defaultValue
        if (value.tag == modified) return
        value.tag = modified
        value.setBackgroundResource(if (modified) R.drawable.liquid_value_pill_modified else R.drawable.liquid_value_pill)
        value.setTextColor(if (modified) Color.WHITE else 0xC8FFFFFF.toInt())
        value.isClickable = modified
        value.isFocusable = modified
        value.contentDescription = if (modified) {
            "Reset ${setting.label} to ${setting.format(setting.defaultValue)}"
        } else null
    }

    private fun flushSliderEdits() {
        if (!sliderEdits.hasPending) return
        val editor = prefs.edit()
        sliderEdits.drain { key, value -> editor.putInt(key, value) }
        editor.apply()
    }

    private fun bindSliders(scope: View = mainContainer) {
        for (setting in sliderSettings) {
            val row = scope.findViewById<View>(setting.rowId) ?: continue
            val label = row.findViewById<TextView>(R.id.sliderLabel) ?: continue
            val caption = row.findViewById<TextView>(R.id.sliderCaption) ?: continue
            val value = row.findViewById<TextView>(R.id.sliderValue) ?: continue
            val seek = row.findViewById<SeekBar>(R.id.sliderBar) ?: continue

            label.text = setting.label
            caption.text = setting.caption
            caption.visibility = View.VISIBLE
            seek.max = setting.max
            seek.min = setting.min
            // Every included row has the same child id. Restore from its own preference only.
            seek.isSaveEnabled = false
            val current = setting.readValue()
            seek.progress = current
            seek.contentDescription = setting.label
            value.setOnClickListener {
                if (seek.progress != setting.defaultValue) {
                    value.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    seek.progress = setting.defaultValue
                    sliderEdits.queue(setting.key, setting.defaultValue, setting.defaultValue)
                    flushSliderEdits()
                    setActiveMoodChip(null)
                    updateCustomizedSliderHint()
                    showToast("${setting.label} reset")
                }
            }
            showSliderValue(value, setting, current)
            var lastTrackedProgress = current
            var dragging = false
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    showSliderValue(value, setting, progress)
                    if (fromUser) {
                        if (progress == setting.defaultValue && lastTrackedProgress != setting.defaultValue) {
                            seek.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        if (sliderEdits.queue(setting.key, progress, setting.defaultValue)) updateCustomizedSliderHint()
                        // Keyboard and accessibility changes need no touch-up to take effect.
                        if (!dragging) flushSliderEdits()
                        if (activeMoodLabel != null) setActiveMoodChip(null)
                    }
                    lastTrackedProgress = progress
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    dragging = true
                    lastTrackedProgress = seek.progress
                    value.animate().scaleX(1.10f).scaleY(1.10f).setDuration(110L).start()
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    dragging = false
                    flushSliderEdits()
                    value.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }
            })
        }
    }

    private fun bindSwitches(scope: View = mainContainer) {
        for (setting in switchSettings) {
            val row = scope.findViewById<View>(setting.rowId) ?: continue
            val label = row.findViewById<TextView>(R.id.switchLabel) ?: continue
            val caption = row.findViewById<TextView>(R.id.switchCaption) ?: continue
            val toggle = row.findViewById<LiquidGlassSwitch>(R.id.switchToggle) ?: continue

            label.text = setting.label
            caption.text = setting.caption
            caption.visibility = View.VISIBLE
            toggle.setChecked(prefs.getBooleanCompat(setting.key, setting.defaultValue), animate = false)
            toggle.contentDescription = setting.label
            setting.groupId?.let { updateExpandableGroup(it, toggle.isChecked, animate = false) }
            toggle.setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(setting.key, checked).apply()
                setting.groupId?.let { updateExpandableGroup(it, checked, animate = true) }
                if (setting.key == "power_saver" ||
                    setting.key == "oled_low_battery_shield" ||
                    setting.key == "charging_pulse" ||
                    setting.key == "widget_on" ||
                    setting.key == "center_art_on"
                ) {
                    refreshBatteryStatus()
                }
            }
            row.setOnClickListener { toggle.toggle() }
        }
    }

    private fun refreshSettingsControls() {
        for (setting in sliderSettings) {
            // Include controls behind unopened ViewStubs in the review count.
            val progress = setting.readValue()
            sliderEdits.observe(setting.key, progress, setting.defaultValue)
            val row = mainContainer.findViewById<View>(setting.rowId) ?: continue
            val seek = row.findViewById<SeekBar>(R.id.sliderBar) ?: continue
            if (seek.progress != progress) seek.progress = progress
        }

        for (setting in switchSettings) {
            val row = mainContainer.findViewById<View>(setting.rowId) ?: continue
            val toggle = row.findViewById<LiquidGlassSwitch>(R.id.switchToggle) ?: continue
            val desired = prefs.getBooleanCompat(setting.key, setting.defaultValue)
            toggle.setChecked(desired, animate = false, notifyListener = false)
            setting.groupId?.let {
                updateExpandableGroup(it, desired, animate = false)
            }
        }
        refreshStyleSelection()
        refreshTransitionSelection()
        refreshBatteryStatus()
        if (pageViews[2] != null) updateSourceButtonLabels()
        updateCustomizedSliderHint()
    }

    private fun updateCustomizedSliderHint() {
        val count = sliderEdits.count
        fun update(hint: TextView?) {
            if (hint == null || hint.tag == count) return
            hint.tag = count
            hint.text = if (count > 0) "Review changes · $count" else "Tap a value to reset"
            hint.setTextColor(if (count > 0) Color.WHITE else 0xBCFFFFFF.toInt())
            hint.setBackgroundResource(if (count > 0) R.drawable.tuning_review_bg else 0)
            hint.setOnClickListener(if (count > 0) reviewClick else null)
            hint.isClickable = count > 0
            hint.isFocusable = count > 0
        }
        update(essentialsHintView)
        update(tuneResetHintView)
    }

    private val reviewClick = View.OnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        flushSliderEdits()
        showSliderReview()
    }

    private fun showSliderReview() {
        val changed = sliderSettings.filter { sliderEdits.isModified(it.key) }
        if (changed.isEmpty()) return
        val checked = BooleanArray(changed.size)
        val rows = changed.map { setting ->
            val now = setting.format(setting.readValue())
            val original = setting.format(setting.defaultValue)
            SpannableString("${setting.label}\n$now  →  $original default").apply {
                val start = setting.label.length + 1
                setSpan(RelativeSizeSpan(0.83f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(0xC0FFFFFF.toInt()), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }.toTypedArray()
        val dialog = showGlassDialog(
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Your adjustments")
                .setMultiChoiceItems(rows, checked) { d, index, selected ->
                    checked[index] = selected
                    (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = checked.any { it }
                }
                .setNeutralButton("All", null)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset selected") { _, _ ->
                    val editor = prefs.edit()
                    changed.forEachIndexed { i, setting -> if (checked[i]) editor.remove(setting.key) }
                    editor.apply()
                    setActiveMoodChip(null)
                    refreshSettingsControls()
                }
        )
        val reset = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        reset.isEnabled = false
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val select = !checked.all { it }
            checked.fill(select)
            for (i in checked.indices) dialog.listView.setItemChecked(i, select)
            reset.isEnabled = select
        }
    }

    private fun refreshWallpaperStatus() {
        val isActive = runCatching {
            WallpaperManager.getInstance(this).wallpaperInfo?.packageName == packageName
        }.getOrDefault(false)
        setWallpaperButton.text = when {
            useCompactLayout() -> if (isActive) "Active  ✓" else "Set wallpaper"
            isActive -> "Wallpaper active  ✓"
            else -> "Set as live wallpaper"
        }
        setWallpaperButton.contentDescription = if (isActive) "Wallpaper active. Open wallpaper settings" else "Set as live wallpaper"
    }

    private fun refreshBatteryStatus() {
        val statusView = batteryStatusView ?: return
        val powerSaver = prefs.getBooleanCompat("power_saver", false)
        val oledShieldOn = prefs.getBooleanCompat("oled_low_battery_shield", true)
        val fpsCap = prefs.getIntCompat("fluid_fps", 60).coerceIn(15, if (powerSaver) 30 else 60)
        val modeTag = if (powerSaver) "Power saver" else "Adaptive"
        val paused = prefs.getIntCompat("fluid_idle_speed", 16)
        val idleLabel = if (paused == 0 || prefs.getIntCompat("og_speed", 50) == 0) "Still when paused" else "Paused motion $paused%"
        val shieldTag = when {
            oledShieldOn && DiffuseWallpaperService.liveOledShieldActive -> "OLED shield active"
            oledShieldOn -> "OLED shield at 15%"
            else -> "OLED shield off"
        }
        statusView.text = "$modeTag · Up to $fpsCap fps\n$idleLabel · $shieldTag"
    }

    private fun updateExpandableGroup(groupId: Int, expanded: Boolean, animate: Boolean) {
        val group = findViewById<View>(groupId) ?: return
        val targetVisibility = if (expanded) View.VISIBLE else View.GONE
        if (group.visibility == targetVisibility) return
        if (animate) {
            TransitionManager.beginDelayedTransition(
                group.parent as ViewGroup,
                AutoTransition().setDuration(180L)
            )
        }
        group.visibility = targetVisibility
    }

    private fun bindActions() {
        permissionBanner.setOnClickListener { openNotificationAccessSettings() }

        findViewById<View>(R.id.btnSearchSettings)?.let { button ->
            attachGlassPressSpring(button)
            button.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                showSettingSearch()
            }
        }

        findViewById<View>(R.id.textAppWordmark)?.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (mainScroll.scrollY > 0) {
                mainScroll.smoothScrollTo(0, 0)
            } else {
                previewShowcase.triggerPulse(0.85f)
                previewView.triggerPulse(0.70f)
            }
        }

        attachGlassPressSpring(setWallpaperButton)
        findViewById<View>(R.id.btnBottomPeek)?.let { attachGlassPressSpring(it) }
        findViewById<View>(R.id.btnHeaderDeskMode)?.let {
            attachGlassPressSpring(it)
            it.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                startActivity(Intent(this, DeskModeActivity::class.java))
            }
        }

        setWallpaperButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                putExtra(
                    WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                    ComponentName(this@MainActivity, DiffuseWallpaperService::class.java)
                )
            }
            runCatching { startActivity(intent) }
                .onFailure { runCatching { startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)) } }
        }

        findViewById<View>(R.id.btnMediaPrev)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                MusicListenerService.previous()
            }
        }
        attachGlassPressSpring(btnMediaPlayPause)
        btnMediaPlayPause.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            MusicListenerService.togglePause()
        }
        findViewById<View>(R.id.btnMediaNext)?.let { btn ->
            attachGlassPressSpring(btn)
            btn.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                MusicListenerService.next()
            }
        }

        btnUnpinVibe.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            PaletteHistoryStore.unpin(this)
            refreshNowPlaying()
            previewShowcase.triggerPulse(0.65f)
            showToast("Returned to live album colors")
        }

        // 1-tap cover art inside Now Playing island to pin/unpin the active vibe effortlessly.
        albumArtView.isClickable = true
        attachGlassPressSpring(albumArtView)
        albumArtView.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val pinned = PaletteHistoryStore.getPinned(this)
            if (pinned != null) {
                PaletteHistoryStore.unpin(this)
                refreshNowPlaying()
                previewShowcase.triggerPulse(0.65f)
                showToast("Unpinned \"${pinned.title}\"")
                return@setOnClickListener
            }
            val id = PaletteHistoryStore.buildSnapshotId(MusicListenerService.currentTitle, MusicListenerService.currentArtist)
            val currentSnap = if (MusicListenerService.currentPaletteReady()) {
                PaletteHistoryStore.getHistory(this).firstOrNull { it.id == id }
            } else null
            if (currentSnap != null) {
                PaletteHistoryStore.pin(this, currentSnap)
                refreshNowPlaying()
                previewShowcase.triggerPulse(0.85f)
                previewView.triggerPulse(0.70f)
                showToast("Pinned \"${currentSnap.title}\"")
            } else {
                previewShowcase.triggerPulse(0.85f)
                showToast(if (livePlaying) "Waiting for the current artwork" else "Play a track to pin its colors")
            }
        }
    }

    private fun attachGlassPressSpring(target: View) {
        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).setInterpolator(tabEase).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(tabEase).start()
                }
            }
            false
        }
    }

    private fun requestPinHomeWidget() {
        val manager = android.appwidget.AppWidgetManager.getInstance(this)
        val provider = ComponentName(this, DiffuseAppWidgetProvider::class.java)
        if (manager.isRequestPinAppWidgetSupported) {
            val requested = runCatching { manager.requestPinAppWidget(provider, null, null) }.getOrDefault(false)
            if (requested) {
                showToast("Place the Diffuse Liquid Glass widget on your home screen.")
                return
            }
        }
        showToast("Long-press your home screen → Widgets → Diffuse Liquid Glass to add it.")
    }

    private fun refreshPermissionState() {
        val notificationGranted = isNotificationAccessGranted()
        permissionBanner.visibility = if (notificationGranted) View.GONE else View.VISIBLE
        permissionStatus?.text = if (notificationGranted) {
            "Music access is ready. Diffuse mirrors live playback artwork and palette."
        } else {
            "Allow notification access so Diffuse can mirror the current track and album artwork."
        }
        notificationButton?.text = if (notificationGranted) "Manage notification access" else "Grant notification access"

        val audioGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        cachedAudioGranted = audioGranted
        audioButton?.text = if (audioGranted) "Audio response enabled" else "Allow audio response"
        audioButton?.isEnabled = !audioGranted
        audioButton?.alpha = if (audioGranted) 0.60f else 1f
        refreshTempoStatus(audioGranted)
    }

    private fun refreshTempoStatus(audioGranted: Boolean) {
        val status = tempoStatusView ?: return
        if (!audioGranted) {
            status.text = "Allow audio response below to track live BPM and song energy."
            return
        }
        if (AdaptiveTempoTracker.liveActive && MusicListenerService.currentIsPlaying) {
            val mult = String.format(Locale.getDefault(), "%.2f×", AdaptiveTempoTracker.liveSpeedMultiplier)
            val bpm = AdaptiveTempoTracker.liveBpm
            val vibe = when {
                AdaptiveTempoTracker.liveSpeedMultiplier >= 1.22f -> "Upbeat"
                AdaptiveTempoTracker.liveSpeedMultiplier <= 0.85f -> "Chill"
                else -> "Groove"
            }
            status.text = if (bpm > 0) {
                "Live · $bpm BPM · $vibe ($mult flow)"
            } else {
                "Live · $vibe energy ($mult flow)"
            }
        } else {
            status.text = "Tracks BPM & song energy automatically while music plays on the home screen."
        }
    }

    private fun isNotificationAccessGranted(): Boolean {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return manager.isNotificationListenerAccessGranted(
            ComponentName(this, MusicListenerService::class.java)
        )
    }

    private fun refreshNowPlaying() {
        val pinned = PaletteHistoryStore.getPinned(this)
        val rawTitle = MusicListenerService.currentTitle.trim()
        val waiting = rawTitle.isBlank() || rawTitle == "Diffuse Reborn" || rawTitle == "Waiting for music..."
        titleView.text = when {
            !waiting -> rawTitle
            pinned != null -> pinned.title
            else -> "Nothing playing"
        }
        livePlaying = !waiting && MusicListenerService.currentIsPlaying
        if (!livePlaying) liveDot.alpha = if (pinned != null) 1f else 0.30f
        albumArtView.contentDescription = if (pinned != null) "Unpin ${pinned.title}" else "Pin the current album colors"

        val artist = MusicListenerService.currentArtist.trim()
        val liveBpm = if (!waiting && MusicListenerService.currentIsPlaying) AdaptiveTempoTracker.liveBpm else 0
        displayedBpm = liveBpm
        artistView.text = when {
            !waiting && artist.isNotBlank() && artist != "Waiting for music..." -> when {
                MusicListenerService.currentIsPlaying && liveBpm > 0 -> "$artist  ·  $liveBpm BPM"
                MusicListenerService.currentIsPlaying -> artist
                else -> "$artist  ·  Paused"
            }
            !waiting -> if (liveBpm > 0) "Now playing  ·  $liveBpm BPM" else "Now playing"
            pinned != null -> if (pinned.artist.isNotBlank()) "Pinned  ·  ${pinned.artist}" else "Pinned vibe"
            else -> "Play music to mirror its palette"
        }

        val art = if (waiting && pinned != null) {
            PaletteHistoryStore.pinnedArtwork?.takeUnless { it.isRecycled }
        } else {
            MusicListenerService.currentAlbumArt?.takeUnless { it.isRecycled }
        }
        var artCrossfaded = false
        if (art !== lastArtwork) {
            val hadPrevious = lastArtwork != null
            if (art == null) albumArtView.setImageResource(R.drawable.ic_music_placeholder)
            else albumArtView.setImageBitmap(art)
            lastArtwork = art
            if (hadPrevious && art != null) {
                artCrossfaded = true
                albumArtView.animate().cancel()
                albumArtView.alpha = 0.58f
                albumArtView.scaleX = 0.94f
                albumArtView.scaleY = 0.94f
                albumArtView.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(210L)
                    .setInterpolator(tabEase)
                    .start()
            }
        }

        val colors = pinned?.colors ?: MusicListenerService.currentColors
        val showSwatches = !waiting || pinned != null
        paletteSwatches.visibility = if (showSwatches) View.VISIBLE else View.GONE
        mediaControlsRow.visibility = if (waiting) View.GONE else View.VISIBLE
        val playingNow = MusicListenerService.currentIsPlaying
        if (playingNow != lastPlayingState) {
            lastPlayingState = playingNow
            btnMediaPlayPause.setImageResource(
                if (playingNow) R.drawable.ic_pause else R.drawable.ic_play
            )
            btnMediaPlayPause.contentDescription = if (playingNow) "Pause" else "Play"
        }
        if (lastPalette != colors) {
            paletteSwatches.setPalette(colors)
            paletteAccent = DiffuseFieldBuilder.accentHighlightColor(colors)
            lastPalette = colors
        }
        val dotTint = if (showSwatches) paletteAccent else 0xFF83E6B2.toInt()
        if (dotTint != lastDotTint) {
            lastDotTint = dotTint
            liveDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dotTint)
            }
            // Propagate album optical accent subtly to every Liquid Glass surface, capsule & toggle.
            for (layout in glassLayouts) layout.setGlassAccent(dotTint)
            for (capsule in glassCapsules) capsule.setGlassAccent(dotTint)
            (tabIndicator as? LiquidGlassPillIndicator)?.setGlassAccent(dotTint)
            for (sw in glassSwitches) sw.setAccentColor(dotTint)

            // Subtle optical refraction tint blended 28% with pure glass white on the showcase lens rim.
            val r = (255 * 0.72f + Color.red(dotTint) * 0.28f).toInt().coerceIn(0, 255)
            val g = (255 * 0.72f + Color.green(dotTint) * 0.28f).toInt().coerceIn(0, 255)
            val b = (255 * 0.72f + Color.blue(dotTint) * 0.28f).toInt().coerceIn(0, 255)
            val rimColor = Color.argb(110, r, g, b)
            previewGlassRim.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), rimColor)
            }
            // Harmonize the top-right active style capsule rim subtly with the current album glass tint.
            rendererPill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(40, r, g, b))
                setStroke(dp(1), Color.argb(104, r, g, b))
            }
            // Subtle album-accented ambient aura at top of screen + soft glowing halo under cover art.
            topAuraGlow.background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(46, Color.red(dotTint), Color.green(dotTint), Color.blue(dotTint)),
                    Color.TRANSPARENT
                )
            )
            albumArtHalo.background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dp(32).toFloat()
                setColors(
                    intArrayOf(
                        Color.argb(120, Color.red(dotTint), Color.green(dotTint), Color.blue(dotTint)),
                        Color.TRANSPARENT
                    )
                )
            }
            refreshStyleSelection()
        }
        albumArtHalo.alpha = if (art == null) 0f else 0.85f
        if (!artCrossfaded) albumArtView.alpha = if (art == null) 0.65f else 1f
        if (PaletteHistoryStore.stateVersion != lastHistoryVersion) {
            refreshRecentPalettes()
        }
    }

    private fun refreshRecentPalettes() {
        lastHistoryVersion = PaletteHistoryStore.stateVersion
        val history = PaletteHistoryStore.getHistory(this)
        val pinned = PaletteHistoryStore.getPinned(this)
        val items = if (pinned != null && history.none { it.id == pinned.id }) {
            listOf(pinned) + history
        } else {
            history
        }

        if (items.isEmpty()) {
            recentPalettesSection.visibility = View.GONE
            recentPalettesRow.removeAllViews()
            return
        }
        recentPalettesSection.visibility = View.VISIBLE
        if (pinned != null) {
            recentVibesHeader.text = "PINNED  ·  ${pinned.title.uppercase(Locale.getDefault())}"
            btnUnpinVibe.visibility = View.VISIBLE
        } else {
            recentVibesHeader.text = "RECENT VIBES  ·  TAP TO PIN"
            btnUnpinVibe.visibility = View.GONE
        }

        while (recentPalettesRow.childCount > items.size) {
            recentPalettesRow.removeViewAt(recentPalettesRow.childCount - 1)
        }
        for ((index, snap) in items.withIndex()) {
            val isPinned = pinned?.id == snap.id
            val chip = recentPalettesRow.getChildAt(index) as? TextView ?: createVibeChip(index)
            if (chip.tag == snap && chip.isSelected == isPinned) continue
            chip.tag = snap
            chip.isSelected = isPinned
            chip.text = snap.title
            chip.setTextColor(if (isPinned) Color.WHITE else 0xDDFFFFFF.toInt())
            chip.setBackgroundResource(if (isPinned) R.drawable.liquid_glass_tab_selected else R.drawable.liquid_chip_bg)
            chip.contentDescription = when {
                isPinned -> "Unpin ${snap.title}"
                snap.artist.isBlank() -> "Pin ${snap.title}"
                else -> "Pin ${snap.title} by ${snap.artist}"
            }
            val c0 = snap.colors.getOrElse(0) { 0xFF6B8EF7.toInt() }
            val c1 = snap.colors.getOrElse(1) { c0 }
            val orb = chip.compoundDrawablesRelative[0] as GradientDrawable
            orb.setColors(intArrayOf(c0, c1))
            orb.setStroke(dp(1), if (isPinned) Color.WHITE else 0x80FFFFFF.toInt())
        }
    }

    private fun createVibeChip(index: Int): TextView {
        val chip = TextView(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            isFocusable = true
            setPadding(dp(10), dp(7), dp(13), dp(7))
            minHeight = dp(38)
            maxWidth = dp(156)
            textSize = 12f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            compoundDrawablePadding = dp(7)
            val orb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                orientation = GradientDrawable.Orientation.TL_BR
                setBounds(0, 0, dp(15), dp(15))
            }
            setCompoundDrawablesRelative(orb, null, null, null)
            setOnClickListener { view ->
                val snap = view.tag as PaletteSnapshot
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val nowPinned = PaletteHistoryStore.togglePin(this@MainActivity, snap)
                refreshNowPlaying()
                previewShowcase.triggerPulse(0.75f)
                previewView.triggerPulse(0.6f)
                showToast(if (nowPinned) "Pinned \"${snap.title}\"" else "Returned to live album colors")
            }
        }
        attachGlassPressSpring(chip)
        recentPalettesRow.addView(chip, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { if (index > 0) marginStart = dp(7) })
        return chip
    }

    private fun showAppFilterDialog(allowList: Boolean) {
        val settingKey = if (allowList) "allowed_apps" else "blocked_apps"
        val apps = loadLaunchableApps()
        if (apps.isEmpty()) {
            showToast("No launchable apps were found.")
            return
        }

        val selected = (prefs.getStringSet(settingKey, emptySet()) ?: emptySet()).toMutableSet()
        val checked = BooleanArray(apps.size) { apps[it].packageName in selected }
        val labels = apps.map { it.label }.toTypedArray()
        val title = if (allowList) "Allow music from" else "Block music from"

        showGlassDialog(
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    val packageName = apps[which].packageName
                    if (isChecked) selected.add(packageName) else selected.remove(packageName)
                }
                .setNeutralButton("Clear") { _, _ ->
                    prefs.edit().remove(settingKey).apply()
                    updateSourceButtonLabels()
                }
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    prefs.edit().putStringSet(settingKey, selected.toSet()).apply()
                    updateSourceButtonLabels()
                }
        )
    }

    private fun buildSettingSearch(): SettingSearch {
        val entries = ArrayList<SettingSearch.Entry>(sliderSettings.size + switchSettings.size)
        val tabs = listOf("Styles", "Tune", "Overlays", "System")
        val disabled = mutableMapOf<Int, SwitchSetting>()
        for (setting in switchSettings) {
            val page = settingPage(setting.rowId)
            val enabled = prefs.getBooleanCompat(setting.key, setting.defaultValue)
            if (!enabled && setting.groupId != null) disabled[setting.groupId] = setting
            val extra = if (setting.rowId == R.id.rowPowerSaver) "battery" else ""
            entries.add(SettingSearch.Entry(setting.rowId, page, setting.label, if (enabled) "On" else "Off",
                tabs[page], "${setting.key} ${setting.caption} $extra"))
        }
        for (setting in sliderSettings) {
            val page = settingPage(setting.rowId)
            val parent = when (setting.rowId) {
                R.id.rowCenterSize, R.id.rowCenterBlur, R.id.rowCenterOpacity -> disabled[R.id.groupCenterArt]
                R.id.rowWidgetScale, R.id.rowPosX, R.id.rowPosY -> disabled[R.id.groupWidget]
                R.id.rowAdaptiveTempoStrength -> disabled[R.id.groupAdaptiveTempo]
                else -> null
            }
            val section = when {
                parent != null -> " · ${parent.label} off"
                isAdvancedSetting(setting.rowId) -> " · Advanced"
                setting.rowId == R.id.rowFluidFps || setting.rowId == R.id.rowFluidIdleSpeed -> " · Motion & battery"
                else -> ""
            }
            // A disabled feature opens at its switch. Searching must never change a preference.
            entries.add(SettingSearch.Entry(parent?.rowId ?: setting.rowId, page, setting.label,
                setting.format(setting.readValue()), tabs[page] + section, "${setting.key} ${setting.caption}"))
        }
        return SettingSearch(entries)
    }

    private fun showSettingSearch() {
        flushSliderEdits()
        val search = buildSettingSearch()
        val content = layoutInflater.inflate(R.layout.search_settings, null)
        val input = content.requireViewById<EditText>(R.id.searchQuery)
        val list = content.requireViewById<ListView>(R.id.searchResults)
        list.emptyView = content.requireViewById(R.id.searchEmpty)
        var results = search.find("")
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = results.size
            override fun getItem(position: Int) = results[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.item_search_result, parent, false)
                val entry = getItem(position)
                row.requireViewById<TextView>(R.id.resultLabel).text = entry.label
                row.requireViewById<TextView>(R.id.resultLocation).text = entry.location
                row.requireViewById<TextView>(R.id.resultValue).text = entry.value
                return row
            }
        }
        list.adapter = adapter
        input.doOnTextChanged { text, _, _, _ ->
            results = search.find(text.toString())
            adapter.notifyDataSetChanged()
            list.setSelection(0)
        }
        input.requestFocus()
        val dialog = showGlassDialog(AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setView(content))
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        content.requireViewById<View>(R.id.closeSearch).setOnClickListener { dialog.dismiss() }
        fun choose(index: Int) {
            val entry = results.getOrNull(index) ?: return
            dialog.dismiss()
            openSettingSearchResult(entry)
        }
        list.setOnItemClickListener { _, _, position, _ -> choose(position) }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            choose(0)
            true
        }
    }

    private fun settingPage(rowId: Int): Int = when (rowId) {
        R.id.rowOgScale, R.id.rowOgSpeed, R.id.rowOgTransition, R.id.rowInkTrails -> 0
        R.id.rowCenterArt, R.id.rowCenterSize, R.id.rowCenterBlur, R.id.rowCenterOpacity,
        R.id.rowWidget, R.id.rowWidgetScale, R.id.rowPosX, R.id.rowPosY -> 2
        R.id.rowPowerSaver, R.id.rowChargingPulse, R.id.rowOledShield,
        R.id.rowForceDark, R.id.rowDebug -> 3
        else -> 1
    }

    private fun isAdvancedSetting(rowId: Int) = when (rowId) {
        R.id.rowFluidDetail, R.id.rowFluidPersistence, R.id.rowFluidFrequency, R.id.rowFluidDirection,
        R.id.rowFluidFlow, R.id.rowFluidOffsetX, R.id.rowFluidOffsetY -> true
        else -> false
    }

    private fun openSettingSearchResult(entry: SettingSearch.Entry) {
        selectTab(entry.page, animate = false)
        val page = pageViews[entry.page] ?: return
        if (isAdvancedSetting(entry.rowId)) setAdvanced(page, true, animate = false)
        val row = page.requireViewById<View>(entry.rowId)
        // Wait for the requested page and any expanded group to have their real positions.
        mainScroll.doOnPreDraw {
            if (activeTabIndex != entry.page) return@doOnPreDraw
            val bounds = android.graphics.Rect(0, 0, row.width, row.height)
            mainContainer.offsetDescendantRectToMyCoords(row, bounds)
            mainScroll.scrollTo(0, (bounds.top - tabBar.height - dp(20)).coerceAtLeast(0))
            val highlight = GradientDrawable().apply {
                cornerRadius = dp(15).toFloat()
                setColor(0x35FFFFFF)
                setBounds(0, 0, row.width, row.height)
            }
            row.overlay.add(highlight)
            android.animation.ObjectAnimator.ofInt(highlight, "alpha", 255, 0).apply {
                duration = 1100L
                doOnEnd { row.overlay.remove(highlight) }
                start()
            }
        }
    }

    private fun loadLaunchableApps(): List<LaunchableApp> {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcherIntent, 0)
            .asSequence()
            .mapNotNull { info ->
                val activityInfo = info.activityInfo ?: return@mapNotNull null
                if (activityInfo.packageName == packageName) return@mapNotNull null
                LaunchableApp(
                    activityInfo.packageName,
                    info.loadLabel(packageManager)?.toString()?.trim().takeUnless { it.isNullOrBlank() }
                        ?: activityInfo.packageName
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.getDefault()) }
            .toList()
    }

    private fun updateSourceButtonLabels() {
        val allowed = prefs.getStringSet("allowed_apps", emptySet())?.size ?: 0
        val blocked = prefs.getStringSet("blocked_apps", emptySet())?.size ?: 0
        findViewById<Button>(R.id.btnWhitelist)?.text = if (allowed == 0) "Allowed apps · All" else "Allowed apps · $allowed"
        findViewById<Button>(R.id.btnBlacklist)?.text = if (blocked == 0) "Blocked apps · None" else "Blocked apps · $blocked"
    }

    private fun showSavePresetDialog() {
        val dialogBuilder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        val input = EditText(dialogBuilder.context).apply {
            hint = "Preset name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0x80FFFFFF.toInt())
        }
        val wrapper = LinearLayout(dialogBuilder.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(input)
        }
        showGlassDialog(
            dialogBuilder
                .setTitle("Save current settings")
                .setView(wrapper)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ -> savePreset(input.text.toString()) }
        )
    }

    private fun savePreset(name: String) {
        val cleanedName = name.trim()
        if (cleanedName.isEmpty()) {
            showToast("Enter a name for this preset.")
            return
        }

        val values = JSONObject()
        prefs.all.forEach { (key, value) ->
            if (value !is Set<*>) values.put(key, value)
        }
        getSharedPreferences(PRESETS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(cleanedName, values.toString())
            .apply()
        showToast("Preset saved.")
    }

    private fun showLoadPresetDialog() {
        val store = getSharedPreferences(PRESETS_NAME, Context.MODE_PRIVATE)
        val names = store.all.keys.sorted()
        if (names.isEmpty()) {
            showToast("Save a preset first.")
            return
        }

        showGlassDialog(
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Load preset")
                .setItems(names.toTypedArray()) { _, which -> loadPreset(store.getString(names[which], null)) }
                .setNegativeButton("Cancel", null)
        )
    }

    private fun loadPreset(jsonText: String?) {
        if (jsonText.isNullOrBlank()) return
        runCatching {
            val json = JSONObject(jsonText)
            val editor = prefs.edit()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                when (val value = json.get(key)) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Double -> editor.putFloat(key, value.toFloat())
                    is String -> editor.putString(key, value)
                }
            }
            editor.apply()
            setActiveMoodChip(null)
            refreshSettingsControls()
            refreshNowPlaying()
        }.onFailure { showToast("That preset could not be loaded.") }
    }

    private fun confirmReset() {
        showGlassDialog(
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Reset settings?")
                .setMessage("All wallpaper settings and app filters will return to their defaults. Saved presets will stay available.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset") { _, _ ->
                    prefs.edit().clear().apply()
                    setActiveMoodChip(null)
                    refreshSettingsControls()
                    refreshPermissionState()
                    showToast("Settings reset.")
                }
        )
    }

    private fun showGlassDialog(builder: AlertDialog.Builder): AlertDialog {
        flushSliderEdits()
        visibleDialog?.dismiss()
        val dialog = builder.create()
        visibleDialog = dialog
        dialog.setOnDismissListener {
            if (visibleDialog === dialog) {
                visibleDialog = null
                previewShowcase.setCoveredByDialog(false)
                previewView.setCoveredByDialog(false)
            }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.liquid_glass_dialog_bg)
        previewShowcase.setCoveredByDialog(true)
        previewView.setCoveredByDialog(true)
        return dialog
    }

    override fun onDestroy() {
        visibleDialog?.dismiss()
        visibleDialog = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        if (!receiverRegistered) {
            val filter = IntentFilter(MusicListenerService.ACTION_METADATA_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(metadataReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(metadataReceiver, filter)
            }
            receiverRegistered = true
        }
        MusicListenerService.setAppVisible(true)
    }

    override fun onStop() {
        MusicListenerService.setAppVisible(false)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(metadataReceiver) }
            receiverRegistered = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        previewView.onResume()
        syncShowcasePlayback()
        refreshSettingsControls()
        refreshPermissionState()
        refreshWallpaperStatus()
        refreshNowPlaying()
    }

    override fun onPause() {
        activityResumed = false
        flushSliderEdits()
        styleDotsRow.snapToSelection()
        previewShowcase.onPause()
        previewView.onPause()
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            DiffusePreviewView.trimTransientCaches()
            DiffuseFieldBuilder.trimCache()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_AUDIO_PERMISSION) {
            refreshPermissionState()
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                showToast("Audio response is enabled.")
            } else {
                showToast("The wallpaper still works without audio response.")
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
