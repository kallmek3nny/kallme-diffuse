package com.gushypushy.diffusereborn

import android.app.WallpaperColors
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class DiffuseWallpaperService : WallpaperService() {

    private var activeEngines = 0

    override fun onCreateEngine(): Engine {
        return DiffuseEngine()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            DiffuseFieldBuilder.trimCache()
            PaletteHistoryStore.trimArtworkCache()
            DiffuseAppWidgetProvider.trimCache()
        }
    }

    companion object {
        // Direct AGSL port of the original Diffuse `noise.frag` domain-warp.
        // Warps a pre-blurred album-art "field" with domain-warped fbm noise, exactly
        // like the OpenGL original (u_texture -> field, u_timeScaled/u_scale/u_border uniforms).
        // The track-change crossfade (the original `fade.frag` rule) now lives inside
        // OG_DIFFUSE_AGSL below, applied per-fragment after the warp lookup rather than as a
        // separate pre-pass into an intermediate bitmap.

        // Motion constants lifted verbatim from the original Player.java:
        //   timeSpeedTarget = 0.5f when playing, 0.08f when paused
        //   timeSpeed += (target - timeSpeed) * deltaTime * 0.2f
        //   timeScaled += deltaTime * timeSpeed, wrapping at 10000
        //   border eases toward its target at deltaTime * 1.0f
        // The original's 0.5 target is scaled by its own fluid-scale uniform before reaching the
        // warp; on our Canvas path the uv domain is smaller, so 0.5 reads noticeably faster than the
        // real app. 0.22 matches the observed drift rate of the original on a 1440p panel. The
        // Speed slider (og_speed, 50 = 1.0x) multiplies this, so the old rate is still reachable.
        private const val OG_SPEED_PLAYING = 0.22f
        private const val OG_SPEED_PAUSED = 0.035f
        private const val OG_SPEED_EASE = 0.2f
        private const val OG_TIME_WRAP = 10000f
        private const val OG_BORDER_EASE = 1.0f

        const val ACTION_CHARGE_PULSE = "com.gushypushy.diffusereborn.ACTION_CHARGE_PULSE"

        @Volatile var liveOledShieldActive: Boolean = false
            private set

    }

    inner class DiffuseEngine : Engine(),
        SharedPreferences.OnSharedPreferenceChangeListener,
        Choreographer.FrameCallback {

        private val choreographer = Choreographer.getInstance()
        private val powerManager = getSystemService(PowerManager::class.java)
        private val keyguardManager = getSystemService(android.app.KeyguardManager::class.java)
        private var screenOn = powerManager.isInteractive
        private var keyguardLocked = keyguardManager?.isKeyguardLocked == true
        private var wallpaperVisible = false
        private var surfaceReady = false
        private var drawing = false
        private var visualizer: Visualizer? = null
        private val tempoTracker = AdaptiveTempoTracker()
        private var isAdaptiveTempoEnabled = true
        private var adaptiveTempoStrength = 0.60f
        private var hasAudioPermission = false
        private var visualizerRetryAfterMs = 0L
        private var lastVisualizerPlayingState = false
        @Volatile private var visualizerSilentSleep = false
        @Volatile private var silentFftTicks = 0
        @Volatile private var bassEnergy = 0f
        @Volatile private var trebleEnergy = 0f
        private lateinit var prefs: SharedPreferences

        private val destRect = RectF()

        // --- SURGE & CHARGING PULSE LOGIC ---
        private var surgeProgress = 0f
        private var chargePulseProgress = 0f
        private val chargePulseColors = IntArray(5)
        private val chargePulseStops = floatArrayOf(0f, 0.56f, 0.78f, 0.90f, 1f)
        private var pulsePalette: List<Int>? = null
        private var pulseAccent = 0
        private val chargePulsePaint by lazy {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                isDither = true
            }
        }
        private val surgeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    MusicListenerService.ACTION_SURGE -> {
                        surgeProgress = 1.0f
                        wakeRenderer()
                    }
                    MusicListenerService.ACTION_METADATA_CHANGED -> {
                        // Includes pin/unpin and playback-only updates on the same album.
                        if (drawing) syncVisualizerWithPlayback()
                        wakeRenderer()
                    }
                    ACTION_CHARGE_PULSE -> triggerChargePulse()
                }
            }
        }

        // --- SCREEN, BATTERY & THERMAL RECEIVERS ---
        private val batteryManager = getSystemService(android.os.BatteryManager::class.java)
        private var systemPowerSave = powerManager.isPowerSaveMode
        private var batteryLow = false
        private var isCharging = false
        private var isChargingPulseEnabled = true
        private var isOledShieldEnabled = true
        private var lastOledShieldActive = false
        private var thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        } else {
            0
        }
        private var thermalListenerRegistered = false
        private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
            thermalStatus = status
            updateEffectiveFrameRate()
            wakeRenderer()
        }
        private val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> {
                        screenOn = true
                        keyguardLocked = keyguardManager?.isKeyguardLocked == true
                        updateDrawingState()
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOn = false
                        keyguardLocked = true
                        updateDrawingState()
                    }
                    Intent.ACTION_USER_PRESENT -> {
                        keyguardLocked = false
                        updateEffectiveFrameRate()
                        wakeRenderer()
                    }
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        systemPowerSave = powerManager.isPowerSaveMode
                        updateEffectiveFrameRate()
                        wakeRenderer()
                    }
                    Intent.ACTION_BATTERY_LOW -> {
                        batteryLow = true
                        syncBatteryShieldState()
                    }
                    Intent.ACTION_BATTERY_OKAY -> {
                        batteryLow = false
                        syncBatteryShieldState()
                    }
                    Intent.ACTION_POWER_CONNECTED -> {
                        isCharging = true
                        syncBatteryShieldState()
                        if (isChargingPulseEnabled) triggerChargePulse()
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        isCharging = false
                        refreshBatteryState()
                    }
                }
            }
        }

        private fun triggerChargePulse() {
            chargePulseProgress = 1.0f
            if (surgeProgress < 0.85f) surgeProgress = 0.85f
            wakeRenderer()
            updateEffectiveFrameRate()
        }

        private fun isOledShieldActive(): Boolean = isOledShieldEnabled && batteryLow && !isCharging

        private fun refreshBatteryState() {
            val bm = batteryManager
            if (bm != null) {
                isCharging = bm.isCharging
                val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (pct in 1..15) {
                    batteryLow = true
                } else if (pct > 15) {
                    batteryLow = false
                }
            }
            syncBatteryShieldState()
        }

        private fun syncBatteryShieldState() {
            val active = isOledShieldActive()
            liveOledShieldActive = active
            if (active != lastOledShieldActive) {
                lastOledShieldActive = active
                buildOgTuneFilter()
                wakeRenderer()
                if (drawing) syncVisualizerWithPlayback()
            }
            updateEffectiveFrameRate()
        }

        // --- ALBUM ART CROSSFADE ---
        private var activeArt: Bitmap? = null
        private var oldArt: Bitmap? = null
        private var artFadeProgress = 1.0f

        // --- CENTER ART CONFIG ---
        private var isCenterArtEnabled = false
        private var centerArtBlur = 0f
        private var centerArtOpacity = 255
        private var centerArtScale = 1.0f
        private var centerArtBitmap: Bitmap? = null
        private var lastProcessedArt: Bitmap? = null
        @Volatile private var centerArtGeneration = 0L
        private var centerArtPending = false
        private val centerArtPaint by lazy {
            Paint().apply {
                isAntiAlias = true
                isFilterBitmap = true
            }
        }

        // WIDGET PAINTS (lazy so native SkPaint memory stays zero when Now Playing overlay is off)
        private val titlePaint by lazy {
            Paint().apply {
                color = Color.WHITE
                textAlign = Paint.Align.CENTER
                isAntiAlias = true
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
        }
        private val artistPaint by lazy {
            Paint().apply {
                color = Color.LTGRAY
                textAlign = Paint.Align.CENTER
                isAntiAlias = true
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
        }
        private val artPaint by lazy {
            Paint().apply {
                isAntiAlias = true
                isFilterBitmap = true
            }
        }
        private val artFadePaint by lazy {
            Paint().apply {
                isAntiAlias = true
                isFilterBitmap = true
            }
        }

        private val gestureDetector by lazy {
            GestureDetector(this@DiffuseWallpaperService, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (isDoubleTapEnabled) {
                        MusicListenerService.togglePause()
                        surgeProgress = 0.5f // Visual Feedback
                        return true
                    }
                    return super.onDoubleTap(e)
                }
            })
        }

        // VIGNETTE (zero-VRAM cached GPU RadialGradient shader)
        private val vignettePaint by lazy { Paint().apply { isDither = true } }
        private var vignetteBitmap: Bitmap? = null
        private var vignetteShader: RadialGradient? = null
        private var vignetteShaderW = 0
        private var vignetteShaderH = 0
        private var screenW = 0
        private var screenH = 0

        // COLORS & TRANSITION
        private var oldColors: List<Int> = MusicListenerService.currentColors
        private var targetColors: List<Int> = MusicListenerService.currentColors
        private var fadeProgress = 1.0f

        // SETTINGS
        private var userSpeed = 0.006f
        private var userBright = 1.0f
        private var userBeatPulse = 1.0f
        private var userSat = 1.0f
        private var userVignette = 0f
        private var userGrainOpacity = 0.22f
        private var userGrainAlpha = 4
        private var isWidgetEnabled = true
        private var userPosX = 0.5f
        private var userPosY = 0.5f
        private var userWidgetScale = 1.0f
        private val inkTrails by lazy { InkTrails() }
        private var isInkTrailsEnabled = false
        private var hasInkTrails = false
        private var inkPointerId = MotionEvent.INVALID_POINTER_ID
        private var isPowerSaver = false
        private var isLightMode = false
        private var isForceDarkIcons = false
        private var isDebug = false
        private var isDoubleTapEnabled = false
        private var userHue = 0f
        private val glassPath by lazy { Path() }
        // --- REAL OG DIFFUSE (blurred-album field warped by FBM noise, a la the original GL app) ---
        // Colour tuning (saturation / brightness / hue) folded directly into the GPU shader as a
        // 3x3 FP16 matrix (zero Skia ColorMatrixColorFilter post-pass); ColorFilter kept for API < 33 fallback.
        private var ogTuneFilter: android.graphics.ColorMatrixColorFilter? = null
        private var ogColorMatrix3x3: FloatArray? = null
        private var ogFieldSource: Any? = null      // album Bitmap or pinned/idle key this field was built from
        private var ogFieldNew: Bitmap? = null       // current blurred field
        private var ogFieldOld: Bitmap? = null       // previous field (for crossfade)
        private var ogFieldBlend: Bitmap? = null      // per-frame crossfade composite
        private var ogFieldBlendCanvas: Canvas? = null
        private var fluidTurbulence = 1f
        private var fluidComplexity = 3f
        private var fluidPersistence = 0.5f
        private var fluidFrequency = 1.3f
        private var fluidSwirl = 0f
        private var fluidStretch = 1f
        private var fluidDirection = 0f
        private var fluidFlow = 0f
        private var fluidMorph = 1f
        private var fluidOffsetX = 0f
        private var fluidOffsetY = 0f
        private var fluidContrast = 1f
        private var fluidPausedSpeed = 0.16f
        private var fluidResponse = 1f
        private var fluidTreble = 0f
        private var lastTune = Triple(Float.NaN, Float.NaN, Float.NaN)
        private var currentStyle: RenderStyle = RenderStyle.OG_DIFFUSE
        private var compiledStyle: RenderStyle? = null
        private var currentTransitionStyle: TransitionStyle = TransitionStyle.CROSSFADE
        private var ogRuntimeShader: android.graphics.RuntimeShader? = null
        private val ogShaderCache = java.util.EnumMap<RenderStyle, Any>(RenderStyle::class.java)
        private var ogUniformsDirty = true
        private var ogBoundField: BitmapShader? = null
        private var ogBoundOldField: BitmapShader? = null
        private var ogBoundMix = Float.NaN
        private var ogBoundBorder = Float.NaN
        private var ogBoundVignette = Float.NaN
        private val grainPoints = FloatArray(36 * 2)
        private val grainPaint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.6f
            isAntiAlias = true
        }
        private var ogWarpFailed = false
        private var lastFrameUsedAgsl = false
        private var ogShaderWidth = 0f
        private var ogShaderHeight = 0f
        private var shaderRenderNode: android.graphics.RenderNode? = null
        private var shaderLayerW = 0
        private var shaderLayerH = 0
        private val shaderUpscalePaint = Paint().apply {
            isFilterBitmap = true
            isDither = true
            isAntiAlias = false
            // Opaque overwrite lets Adreno tile-based renderer skip reading the previous frame's
            // 10 MB framebuffer from DRAM (~600 MB/s bandwidth saved at 60 fps).
            blendMode = android.graphics.BlendMode.SRC
        }
        private var fluidTravelX = 0f
        private var fluidTravelY = 0f
        private var ogFieldShaderBitmap: Bitmap? = null
        private var ogFieldShader: BitmapShader? = null
        private var ogOldFieldShaderBitmap: Bitmap? = null
        private var ogOldFieldShader: BitmapShader? = null
        private var idleFieldBitmap: Bitmap? = null
        private var idleFieldColors: List<Int> = emptyList()
        private val ogFieldPaint = Paint().apply {
            isAntiAlias = false
            isFilterBitmap = true
            isDither = true
            // Shader outputs opaque alpha=1; BlendMode.SRC avoids loading previous offscreen tile data.
            blendMode = android.graphics.BlendMode.SRC
        }
        private val ogFieldMatrix = android.graphics.Matrix()
        private var ogNoiseClock = 0f          // == u_timeScaled in the original
        private var ogSpeedEased = 0.08f       // eases 0.08 (paused) -> 0.5 (playing)
        private var ogBorderEased = 0f         // beat-driven zoom border
        private var ogPendingDtSec = 0f
        private var ogLastDtSec = 1f / 60f     // last frame delta in seconds, for time-based easing
        // The original Diffuse exposed exactly three graphics sliders; these are their values.
        private var ogUserScale = 1.0f         // u_scale (slider * 1.2 + 0.4)
        private var ogUserSpeed = 1.0f         // multiplier on the timeSpeed target
        private var ogUserStrength = 1.0f      // amplitude of the beat-driven u_border zoom
        // Album-art field crossfade, on its own clock (see ensureOgFields). 0 = fully old field,
        // 1 = fully new. Advances in real seconds so the fade is the same length on any refresh rate.
        private var ogFadeProgress = 1f
        private var ogFadeSeconds = 1.6f
        // Field builds run on the shared LITTLE-core daemon worker in DiffuseFieldBuilder.
        private val ogFieldExecutor = DiffuseFieldBuilder.fieldExecutor
        private val ogFieldHandler = Handler(Looper.getMainLooper())
        private var ogFieldBuilding: Any? = null
        @Volatile private var ogFieldGeneration = 0L
        @Volatile private var engineDestroyed = false
        private fun easedFieldMix(): Float {
            val t = ogFadeProgress.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
        // Resolution of the soft RGBA_F16 colour field. Because the Kawase down-chain shrinks art
        // to 8x8 before upsampling, 256px RGBA_F16 + FILTER_MODE_LINEAR is mathematically lossless
        // for the blur spectrum while staying 4x smaller (512 KB, L2-cache resident on mobile GPUs).
        private val ogFieldPx = 256            // resolution of the soft color field
        private val ogBlendPaint by lazy { Paint().apply { isAntiAlias = true; isFilterBitmap = true } }
        private val ogOverlayPaint by lazy {
            Paint().apply {
                isAntiAlias = false
                isDither = true
            }
        }

        // DEBUG FPS
        private var frames = 0
        private var fps = 0
        private val debugPaint by lazy {
            Paint().apply {
                color = Color.GREEN
                textSize = 60f
                style = Paint.Style.FILL
            }
        }

        private var time = 0f
        private val hsvCache = FloatArray(3)

        private var TARGET_FPS = 60f
        private var effectiveFps = 60f
        private var frameIntervalNs = (1_000_000_000L / TARGET_FPS).toLong()
        private var appliedFrameRate = 0f
        private var slowDriftCapActive = false
        private var pausedIdleSec = 0f
        private var parked = false
        private var settingsDirty = false
        private val slowMotionFactor = 0.25f
        private var lastFrameTimeNs = System.nanoTime()
        private var lastDrawTimeNs = 0L
        private var debugLastTimeNs = System.nanoTime()

        override fun onCreate(surfaceHolder: android.view.SurfaceHolder?) {
            super.onCreate(surfaceHolder)
            // Opaque RGBX format lets Android HWC / SurfaceFlinger skip wallpaper alpha blending.
            surfaceHolder?.setFormat(PixelFormat.RGBX_8888)

            try {
                PaletteHistoryStore.ensureLoaded(this@DiffuseWallpaperService)
                prefs = getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)
                prefs.registerOnSharedPreferenceChangeListener(this)
                refreshAudioPermissionCache()
                refreshBatteryState()
                updateSettings()

                val filter = IntentFilter().apply {
                    addAction(MusicListenerService.ACTION_SURGE)
                    addAction(MusicListenerService.ACTION_METADATA_CHANGED)
                    addAction(ACTION_CHARGE_PULSE)
                }
                val screenFilter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                    addAction(Intent.ACTION_BATTERY_LOW)
                    addAction(Intent.ACTION_BATTERY_OKAY)
                    addAction(Intent.ACTION_POWER_CONNECTED)
                    addAction(Intent.ACTION_POWER_DISCONNECTED)
                }

                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(surgeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                    registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_EXPORTED)
                } else {
                    registerReceiver(surgeReceiver, filter)
                    registerReceiver(screenReceiver, screenFilter)
                }
                runCatching {
                    powerManager.addThermalStatusListener(thermalListener)
                    thermalListenerRegistered = true
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        override fun onDestroy() {
            engineDestroyed = true
            ogFieldGeneration++
            updateDrawingState()
            super.onDestroy()
            try {
                unregisterReceiver(surgeReceiver)
                unregisterReceiver(screenReceiver)
                if (thermalListenerRegistered) {
                    runCatching { powerManager.removeThermalStatusListener(thermalListener) }
                    thermalListenerRegistered = false
                }
                prefs.unregisterOnSharedPreferenceChangeListener(this)
                vignetteBitmap?.recycle()
                vignetteShader = null
                clearCenterArt()
                // Drop pending main-thread publishes; shared fields from DiffuseFieldBuilder are
                // released via nulling (never recycled manually since previews may still sample them).
                ogFieldHandler.removeCallbacksAndMessages(null)
                ogFieldBuilding = null
                ogFieldNew = null
                ogFieldOld = null
                ogFieldBlend?.recycle()
                idleFieldBitmap = null
                ogFieldShaderBitmap = null
                ogOldFieldShaderBitmap = null
                ogFieldShader = null
                ogOldFieldShader = null
                ogBoundField = null
                ogBoundOldField = null
                ogRuntimeShader = null
                ogShaderCache.clear()
                shaderRenderNode?.discardDisplayList()
                shaderRenderNode = null
                shaderLayerW = 0
                shaderLayerH = 0
            } catch (e: Exception) {}
        }

        override fun onTouchEvent(event: MotionEvent?) {
            super.onTouchEvent(event)
            if (event == null || !drawing) return
            if (isDoubleTapEnabled) gestureDetector.onTouchEvent(event)
            if (!isInkTrailsEnabled) return

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    inkPointerId = event.getPointerId(0)
                    val palette = PaletteHistoryStore.pinnedSnapshot?.colors ?: MusicListenerService.currentColors
                    val color = applyTuning(palette.firstOrNull() ?: Color.LTGRAY)
                    val ink = lerpColor(color, Color.WHITE, if (Color.luminance(color) < 0.24f) 0.45f else 0.18f)
                    inkTrails.begin(event.x, event.y, min(screenW, screenH), ink)
                }
                MotionEvent.ACTION_MOVE -> {
                    val pointer = event.findPointerIndex(inkPointerId)
                    if (pointer < 0) return
                    for (index in 0 until event.historySize) {
                        inkTrails.move(
                            event.getHistoricalX(pointer, index),
                            event.getHistoricalY(pointer, index),
                            event.getHistoricalEventTime(index)
                        )
                    }
                    inkTrails.move(event.getX(pointer), event.getY(pointer), event.eventTime)
                    hasInkTrails = true
                    wakeRenderer()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> inkPointerId = MotionEvent.INVALID_POINTER_ID
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == inkPointerId) inkPointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
        }

        private fun clearInkTrails() {
            if (hasInkTrails) inkTrails.clear()
            hasInkTrails = false
            inkPointerId = MotionEvent.INVALID_POINTER_ID
        }

        override fun onSurfaceCreated(holder: android.view.SurfaceHolder?) {
            super.onSurfaceCreated(holder)
            surfaceReady = true
            updateDrawingState()
        }

        override fun onSurfaceDestroyed(holder: android.view.SurfaceHolder?) {
            surfaceReady = false
            appliedFrameRate = 0f
            shaderRenderNode?.discardDisplayList()
            shaderRenderNode = null
            shaderLayerW = 0
            shaderLayerH = 0
            updateDrawingState()
            super.onSurfaceDestroyed(holder)
        }

        private fun lerpColor(c1: Int, c2: Int, p: Float): Int {
            val inv = 1.0f - p
            val a = (Color.alpha(c1) * inv + Color.alpha(c2) * p).toInt()
            val r = (Color.red(c1) * inv + Color.red(c2) * p).toInt()
            val g = (Color.green(c1) * inv + Color.green(c2) * p).toInt()
            val b = (Color.blue(c1) * inv + Color.blue(c2) * p).toInt()
            return Color.argb(a, r, g, b)
        }

        private fun applyTuning(color: Int): Int {
            val a = Color.alpha(color)
            Color.colorToHSV(color, hsvCache)
            hsvCache[0] = (hsvCache[0] + userHue) % 360f
            hsvCache[1] *= userSat
            val finalColor = Color.HSVToColor(a, hsvCache)
            val fR = (Color.red(finalColor) * userBright).toInt().coerceIn(0, 255)
            val fG = (Color.green(finalColor) * userBright).toInt().coerceIn(0, 255)
            val fB = (Color.blue(finalColor) * userBright).toInt().coerceIn(0, 255)
            return Color.argb(a, fR, fG, fB)
        }

        override fun onSurfaceChanged(holder: android.view.SurfaceHolder?, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            if (width != screenW || height != screenH) {
                screenW = width
                screenH = height
                surfaceDiagonal = hypot(width.toDouble(), height.toDouble()).toFloat()
                vignetteBitmap?.recycle()
                vignetteBitmap = null
                vignetteShader = null
                vignetteShaderW = 0
                vignetteShaderH = 0
                ogUniformsDirty = true
                wakeRenderer()
                clearInkTrails()
            }
            applySurfaceFrameRate()
        }

        override fun onSurfaceRedrawNeeded(holder: android.view.SurfaceHolder?) {
            super.onSurfaceRedrawNeeded(holder)
            wakeRenderer()
        }

        override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
            if (key == "allowed_apps" || key == "blocked_apps") return
            // Preview edits and preset loads may deliver dozens of keys in a single frame.
            // Icon hints and shield state also have consumers outside the render loop.
            if (key == null || key == "force_dark_icons" || key == "oled_low_battery_shield") {
                updateSettings()
            } else {
                settingsDirty = true
                wakeRenderer()
            }
        }

        override fun onComputeColors(): WallpaperColors? {
            if (Build.VERSION.SDK_INT >= 27) {
                if (isForceDarkIcons) {
                    return WallpaperColors(Color.valueOf(Color.BLACK), null, null, 0)
                }
                if (isLightMode) {
                    return WallpaperColors(Color.valueOf(Color.WHITE), null, null, WallpaperColors.HINT_SUPPORTS_DARK_TEXT)
                } else {
                    return WallpaperColors(Color.valueOf(Color.BLACK), null, null, 0)
                }
            }
            return super.onComputeColors()
        }

        private fun updateSettings() {
            settingsDirty = false
            // --- Field (the three graphics sliders the original app exposed) ---
            ogUserScale = (prefs.getIntCompat("og_scale", 50).toFloat() / 100f) * 1.2f + 0.4f
            ogUserSpeed = (prefs.getIntCompat("og_speed", 50).toFloat() / 50f)
            ogUserStrength = (prefs.getIntCompat("og_strength", 50).toFloat() / 50f)

            // --- Reactivity ---
            userBeatPulse = (prefs.getIntCompat("beat", 50).toFloat() / 50f) * 2.0f
            isAdaptiveTempoEnabled = prefs.getBooleanCompat("adaptive_tempo", true)
            adaptiveTempoStrength = prefs.getIntCompat("adaptive_tempo_strength", 60).coerceIn(0, 100) / 100f
            if (!isAdaptiveTempoEnabled || adaptiveTempoStrength <= 0f) {
                tempoTracker.reset()
            }

            // --- Colour ---
            userSat = (prefs.getIntCompat("sat", 50).toFloat() / 50f) * 1.25f
            userBright = (prefs.getIntCompat("bright", 50).toFloat() / 50f) * 1.0f
            userHue = prefs.getIntCompat("hue_shift", 0).toFloat()
            val tuning = Triple(userSat, userBright, userHue)
            if (tuning != lastTune) { buildOgTuneFilter(); lastTune = tuning }

            // --- Depth / finish ---
            userVignette = (prefs.getIntCompat("vignette", 0).toFloat() / 100f) * 200f
            if (userVignette == 0f) {
                vignetteBitmap?.recycle()
                vignetteBitmap = null
                vignetteShader = null
                vignetteShaderW = 0
                vignetteShaderH = 0
            }
            userGrainOpacity = prefs.getIntCompat("grain", 22).toFloat() / 100f
            userGrainAlpha = (userGrainOpacity * 20f).toInt().coerceIn(0, 28)

            // --- Now Playing overlay ---
            isWidgetEnabled = prefs.getBooleanCompat("widget_on", true)
            userWidgetScale = 0.5f + (prefs.getIntCompat("widget_scale", 50).toFloat() / 50f)
            if (isWidgetEnabled) {
                titlePaint.textSize = 50f * userWidgetScale
                artistPaint.textSize = 35f * userWidgetScale
            } else {
                // Disabling the overlay mid-fade must not leave the frame rate in burst mode.
                activeArt = null
                oldArt = null
                artFadeProgress = 1f
            }
            userPosX = prefs.getIntCompat("pos_x", 50).toFloat() / 100f
            userPosY = prefs.getIntCompat("pos_y", 50).toFloat() / 100f

            // --- Album art centrepiece ---
            isCenterArtEnabled = prefs.getBooleanCompat("center_art_on", false)
            val blur = prefs.getIntCompat("center_blur", 0).toFloat() / 100f
            centerArtOpacity = (prefs.getIntCompat("center_opacity", 100).toFloat() / 100f * 255).toInt()
            if (!isCenterArtEnabled || centerArtOpacity == 0) {
                clearCenterArt()
            } else if (centerArtBlur != blur) {
                cancelCenterArtRequest()
            }
            centerArtBlur = blur
            centerArtScale = 0.5f + (prefs.getIntCompat("center_size", 50).toFloat() / 50f)

            // --- System ---
            isPowerSaver = prefs.getBooleanCompat("power_saver", false)
            isChargingPulseEnabled = prefs.getBooleanCompat("charging_pulse", true)
            isOledShieldEnabled = prefs.getBooleanCompat("oled_low_battery_shield", true)
            isDebug = prefs.getBooleanCompat("debug_mode", false)
            val inkEnabled = prefs.getBooleanCompat("ink_trails", true)
            if (isInkTrailsEnabled != inkEnabled) {
                isInkTrailsEnabled = inkEnabled
                setTouchEventsEnabled(inkEnabled || isDoubleTapEnabled)
                if (!inkEnabled) clearInkTrails()
            }

            val wasForceDark = isForceDarkIcons
            isForceDarkIcons = prefs.getBooleanCompat("force_dark_icons", false)

            ogFadeSeconds = (prefs.getIntCompat("og_transition", 16).toFloat() / 10f).coerceIn(0.1f, 6.0f)
            currentTransitionStyle = TransitionStyle.fromPreference(
                prefs.getString(TransitionStyle.PREF_KEY, TransitionStyle.CROSSFADE.prefValue)
            )

            val nextStyle = RenderStyle.fromPreference(
                prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
            )
            if (nextStyle != currentStyle) {
                currentStyle = nextStyle
                ogRuntimeShader = null
                compiledStyle = null
                ogWarpFailed = false
            }

            if (wasForceDark != isForceDarkIcons && Build.VERSION.SDK_INT >= 27) {
                notifyColorsChanged()
            }

            fluidTurbulence = prefs.getIntCompat("fluid_turbulence", 50) / 50f
            val detail = prefs.getIntCompat("fluid_detail", 3).coerceIn(1, 5).toFloat()
            val persistence = 0.2f + prefs.getIntCompat("fluid_persistence", 50) / 100f * 0.6f
            val frequency = 1f + prefs.getIntCompat("fluid_frequency", 15) / 100f * 2f
            if (detail != fluidComplexity || persistence != fluidPersistence || frequency != fluidFrequency) {
                ogRuntimeShader = null
                ogShaderCache.clear()
                compiledStyle = null
                ogWarpFailed = false
            }
            fluidComplexity = detail
            fluidPersistence = persistence
            fluidFrequency = frequency
            fluidSwirl = prefs.getIntCompat("fluid_swirl", 0) / 100f * 3.141593f
            fluidStretch = 0.5f + prefs.getIntCompat("fluid_stretch", 25) / 100f * 2f
            fluidDirection = prefs.getIntCompat("fluid_direction", 0) / 180f * 3.141593f
            fluidFlow = prefs.getIntCompat("fluid_flow", 0) / 100f * 0.15f
            fluidMorph = prefs.getIntCompat("fluid_morph", 50) / 50f
            fluidOffsetX = (prefs.getIntCompat("fluid_offset_x", 50) - 50) / 100f
            fluidOffsetY = (prefs.getIntCompat("fluid_offset_y", 50) - 50) / 100f
            fluidContrast = prefs.getIntCompat("fluid_contrast", 50) / 50f
            fluidPausedSpeed = prefs.getIntCompat("fluid_idle_speed", 16) / 100f
            fluidResponse = 0.2f + prefs.getIntCompat("fluid_response", 20) / 100f * 4f
            fluidTreble = prefs.getIntCompat("fluid_treble", 0) / 100f
            TARGET_FPS = prefs.getIntCompat("fluid_fps", 60).coerceIn(15, 60).toFloat()
            ogUniformsDirty = true
            wakeRenderer()
            syncBatteryShieldState()
            if (drawing) {
                syncVisualizerWithPlayback()
            }
        }

        private fun computeEffectiveFps(): Float {
            var capped = TARGET_FPS
            if (isPowerSaver || systemPowerSave || batteryLow || keyguardLocked) capped = min(capped, 30f)
            if (isOledShieldActive() && chargePulseProgress <= 0.005f) capped = min(capped, 20f)
            if (thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                capped = min(capped, 20f)
            } else if (thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                capped = min(capped, 30f)
            }
            val transientBurst = ogFadeProgress < 1f ||
                fadeProgress < 1f ||
                artFadeProgress < 1f ||
                hasInkTrails ||
                surgeProgress > 0.01f ||
                chargePulseProgress > 0.005f ||
                ogBorderEased > 0.008f
            if (transientBurst) return capped
            if (!MusicListenerService.currentIsPlaying) {
                // Sub-pixel paused drift (<0.2 px/frame) is indistinguishable at 20 fps (120Hz/6)
                // while cutting GPU + SurfaceFlinger wakeups another 17%; faster idle drift keeps 24-30 fps.
                val pausedCap = when {
                    ogSpeedEased < 0.022f -> 20f
                    fluidPausedSpeed <= 0.22f -> 24f
                    else -> 30f
                }
                return min(capped, pausedCap)
            }
            // Dreamy/slow drift while playing without active beat pulse looks identical at 30 fps;
            // hysteresis (0.072 down / 0.095 up) prevents LTPO 30<->60 Hz ping-ponging under adaptive tempo.
            if (slowDriftCapActive) {
                if (ogSpeedEased > 0.095f) slowDriftCapActive = false
            } else if (ogSpeedEased < 0.072f) {
                slowDriftCapActive = true
            }
            if (slowDriftCapActive) return min(capped, 30f)
            return capped
        }

        private fun refreshAudioPermissionCache() {
            hasAudioPermission =
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }

        private fun updateEffectiveFrameRate() {
            val nextFps = computeEffectiveFps()
            if (nextFps != effectiveFps) {
                effectiveFps = nextFps
                frameIntervalNs = (1_000_000_000L / effectiveFps).toLong()
            }
            applySurfaceFrameRate()
        }

        private fun applySurfaceFrameRate() {
            if (!surfaceReady) return
            // Release the surface's refresh-rate request while the engine posts no frames.
            val rate = PlaybackPolicy.surfaceRate(drawing, parked, effectiveFps)
            if (appliedFrameRate == rate) return
            val surface = surfaceHolder.surface
            if (!surface.isValid) return
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(
                        rate,
                        Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    )
                } else {
                    surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                }
                appliedFrameRate = rate
            }
        }

        private fun syncVisualizerWithPlayback() {
            val isPlaying = MusicListenerService.currentIsPlaying
            if (isPlaying != lastVisualizerPlayingState) {
                visualizerSilentSleep = false
                silentFftTicks = 0
            }
            lastVisualizerPlayingState = isPlaying
            val shouldRun = drawing && usesAudioResponse() && isPlaying && !visualizerSilentSleep
            if (shouldRun) {
                pausedIdleSec = 0f
                if (visualizer == null && hasAudioPermission) {
                    trySetupVisualizer()
                }
            } else if (visualizer != null && (!usesAudioResponse() || !drawing || visualizerSilentSleep || pausedIdleSec >= 1.5f)) {
                stopVisualizer()
            }
        }

        private fun updateDrawingState() {
            val shouldDraw = screenOn && wallpaperVisible && surfaceReady && !engineDestroyed
            if (drawing == shouldDraw) return
            if (shouldDraw && settingsDirty) updateSettings()
            drawing = shouldDraw
            parked = false
            if (drawing) {
                if (activeEngines++ == 0) MusicListenerService.setHomeState(true)
                refreshAudioPermissionCache()
                visualizerRetryAfterMs = 0L
                visualizerSilentSleep = false
                silentFftTicks = 0
                lastFrameTimeNs = System.nanoTime()
                lastDrawTimeNs = 0L
                ogPendingDtSec = 0f
                pausedIdleSec = 0f
                debugLastTimeNs = lastFrameTimeNs
                frames = 0
                updateEffectiveFrameRate()
                syncVisualizerWithPlayback()
                choreographer.postFrameCallback(this)
            } else {
                choreographer.removeFrameCallback(this)
                applySurfaceFrameRate()
                stopVisualizer()
                clearInkTrails()
                if (centerArtPending) cancelCenterArtRequest()
                // Release the offscreen GPU compositing layer texture immediately while hidden/screen off
                // so zero shader layer VRAM sits resident while the user is in other apps or locked.
                shaderRenderNode?.discardDisplayList()
                shaderRenderNode = null
                shaderLayerW = 0
                shaderLayerH = 0
                if (--activeEngines == 0) MusicListenerService.setHomeState(false)
            }
        }

        /** Only a parked, visible engine has no scheduled callback. Repeated events coalesce. */
        private fun wakeRenderer() {
            if (!drawing || !parked) return
            parked = false
            lastFrameTimeNs = System.nanoTime()
            lastDrawTimeNs = 0L
            ogPendingDtSec = 0f
            choreographer.postFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!drawing) return
            if (settingsDirty) updateSettings()
            val dtNs = frameTimeNanos - lastFrameTimeNs
            lastFrameTimeNs = frameTimeNanos

            val dtMs = (dtNs.toFloat() / 1_000_000f).coerceIn(0f, PlaybackPolicy.MAX_FRAME_SECONDS * 1000f)
            val dtSec = dtMs / 1000f
            time += userSpeed * (dtMs / 16.6667f) * slowMotionFactor

            val isPlayingNow = MusicListenerService.currentIsPlaying
            if (isPlayingNow) {
                pausedIdleSec = 0f
                if (!lastVisualizerPlayingState) {
                    syncVisualizerWithPlayback()
                } else if (visualizerSilentSleep) {
                    if (visualizer != null) stopVisualizer()
                } else if (visualizer == null && hasAudioPermission && usesAudioResponse() &&
                    frameTimeNanos / 1_000_000L >= visualizerRetryAfterMs
                ) {
                    trySetupVisualizer()
                }
            } else {
                pausedIdleSec = (pausedIdleSec + dtSec).coerceAtMost(10f)
                if (tempoTracker.speedMultiplier != 1f || tempoTracker.currentBpm != 0) {
                    tempoTracker.relaxTowardNeutral(dtSec)
                }
                if (visualizer != null && pausedIdleSec >= 1.5f) {
                    stopVisualizer()
                }
                lastVisualizerPlayingState = false
            }

            ogPendingDtSec += dtSec
            if (ogFadeProgress < 1f) {
                ogFadeProgress = (ogFadeProgress + dtSec / ogFadeSeconds).coerceAtMost(1f)
                if (ogFadeProgress == 1f) {
                    ogFieldOld = null
                    ogOldFieldShaderBitmap = null
                    ogOldFieldShader = null
                }
            }
            val tempoSpeed = if (isPlayingNow && isAdaptiveTempoEnabled) tempoTracker.speedMultiplier else 1f
            val playSpeed = (if (isPlayingNow) OG_SPEED_PLAYING * tempoSpeed else OG_SPEED_PLAYING * fluidPausedSpeed) * ogUserSpeed
            ogSpeedEased += (playSpeed - ogSpeedEased) * dtSec * OG_SPEED_EASE
            ogNoiseClock += dtSec * ogSpeedEased
            if (ogNoiseClock > OG_TIME_WRAP) ogNoiseClock -= OG_TIME_WRAP

            if (surgeProgress > 0.01f) {
                surgeProgress *= kotlin.math.exp(-3.71f * dtSec)
            } else {
                surgeProgress = 0f
            }
            if (chargePulseProgress > 0.005f) {
                chargePulseProgress = (chargePulseProgress - dtSec / 1.35f).coerceAtLeast(0f)
            } else {
                chargePulseProgress = 0f
            }

            updateEffectiveFrameRate()

            if (lastDrawTimeNs == 0L || frameTimeNanos - lastDrawTimeNs >= frameIntervalNs - 3_500_000L) {
                ogLastDtSec = ogPendingDtSec
                ogPendingDtSec = 0f
                val posted = draw()
                lastDrawTimeNs = frameTimeNanos
                // Evaluate after posting: draw() may have started a new field or artwork fade.
                if (posted && playSpeed == 0f && PlaybackPolicy.canPark(
                        playbackNeedsFrames = isPlayingNow && PlaybackPolicy.playbackNeedsFrames(
                            clock = ogNoiseClock, easedSpeed = ogSpeedEased, pulse = ogBorderEased,
                            shaderActive = lastFrameUsedAgsl, marquee = marqueeActive,
                            audioExpected = hasAudioPermission && !visualizerSilentSleep && usesAudioResponse()
                        ),
                        targetSpeed = playSpeed,
                        easedSpeed = ogSpeedEased,
                        pulse = ogBorderEased,
                        animating = ogFadeProgress < 1f || fadeProgress < 1f || artFadeProgress < 1f ||
                            hasInkTrails || surgeProgress > 0f || chargePulseProgress > 0f || settingsDirty,
                        capturingAudio = visualizer != null,
                        debug = isDebug
                    )
                ) {
                    parked = true
                    applySurfaceFrameRate()
                    return
                }
            }

            // Tight 2ms scheduling slack hits exact VSync cadence on 120Hz LTPO panels without double-wakes.
            val nextFrameInMs = ((lastDrawTimeNs + frameIntervalNs - System.nanoTime()) / 1_000_000L - 2L).coerceAtLeast(0L)
            choreographer.postFrameCallbackDelayed(this, nextFrameInMs)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            wallpaperVisible = visible
            if (visible) {
                screenOn = powerManager.isInteractive
                keyguardLocked = keyguardManager?.isKeyguardLocked == true
                refreshBatteryState()
            }
            updateDrawingState()
        }

        private fun usesAudioResponse() =
            !isOledShieldActive() && (
                (userBeatPulse > 0f && ogUserStrength > 0f) ||
                    userVignette > 0f ||
                    (isAdaptiveTempoEnabled && adaptiveTempoStrength > 0f)
                )

        private fun trySetupVisualizer() {
            if (visualizer != null || !usesAudioResponse() || !hasAudioPermission) return
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (nowMs < visualizerRetryAfterMs) return
            try {
                visualizer = Visualizer(0)
                val range = Visualizer.getCaptureSizeRange()
                // 256-point FFT halves AudioFlinger DSP cost & Binder payload vs 512 while keeping
                // crisp kick/bass (bins 1-2: ~172-344 Hz) and treble (bins 3-11: ~516-1890 Hz).
                val captureSize = 256.coerceIn(range[0], range[1])
                visualizer?.captureSize = captureSize
                val trebleStart = when {
                    captureSize <= 256 -> 3
                    captureSize <= 512 -> 5
                    else -> 10
                }
                val trebleEnd = when {
                    captureSize <= 256 -> 11
                    captureSize <= 512 -> 15
                    else -> 30
                }
                val trebleCount = (trebleEnd - trebleStart).toFloat()
                val ecoRate = isPowerSaver || systemPowerSave || batteryLow || thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
                val captureRate = if (ecoRate) Visualizer.getMaxCaptureRate() / 3 else Visualizer.getMaxCaptureRate() / 2
                visualizer?.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                        if (v !== visualizer || !drawing) return
                        if (fft != null && fft.size > trebleEnd * 2) {
                            var bassMag = 0f
                            for (i in 1 until 3) {
                                val r = fft[i * 2].toFloat()
                                val iVal = fft[i * 2 + 1].toFloat()
                                // Fast float sqrt avoids StrictMath.hypot(Double) overhead on audio thread.
                                bassMag += sqrt(r * r + iVal * iVal)
                            }
                            val rawBass = bassMag * 0.5f
                            val targetBass = ((rawBass - 5f) / 72f).coerceIn(0f, 1f)
                            val bassEase = if (targetBass > bassEnergy) 0.34f else 0.12f
                            bassEnergy += (targetBass - bassEnergy) * bassEase

                            var trebleMag = 0f
                            for (i in trebleStart until trebleEnd) {
                                val r = fft[i * 2].toFloat()
                                val iVal = fft[i * 2 + 1].toFloat()
                                trebleMag += sqrt(r * r + iVal * iVal)
                            }
                            val rawTreble = trebleMag / trebleCount
                            val targetTreble = ((rawTreble - 4f) / 68f).coerceIn(0f, 1f)
                            val trebleEase = if (targetTreble > trebleEnergy) 0.28f else 0.10f
                            trebleEnergy += (targetTreble - trebleEnergy) * trebleEase

                            if (rawBass < 1f && rawTreble < 1f) {
                                // Auto-sleep AudioFlinger DSP tap after ~15s of digital silence (e.g. muted volume);
                                // wakes automatically on track change, visibility change, or play/pause toggle.
                                if (++silentFftTicks >= 150) {
                                    visualizerSilentSleep = true
                                }
                            } else {
                                silentFftTicks = 0
                            }

                            if (isAdaptiveTempoEnabled && adaptiveTempoStrength > 0f) {
                                tempoTracker.onAudioSample(
                                    bass = targetBass,
                                    treble = targetTreble,
                                    uptimeMs = android.os.SystemClock.uptimeMillis(),
                                    strength = adaptiveTempoStrength
                                )
                            }
                        }
                    }
                }, captureRate, false, true)
                visualizer?.enabled = true
                visualizerRetryAfterMs = 0L
            } catch (e: Exception) {
                visualizerRetryAfterMs = nowMs + 10_000L
                stopVisualizer()
            }
        }

        private fun stopVisualizer() {
            runCatching { visualizer?.release() }
            visualizer = null
            bassEnergy = 0f
            trebleEnergy = 0f
            tempoTracker.reset()
        }

        private var marqueeActive = false
        private var cachedMarqueeTitle = ""
        private var cachedMarqueeTitleSize = 0f
        private var cachedMarqueeTitleWidth = 0f
        private var cachedMarqueeArtist = ""
        private var cachedMarqueeArtistSize = 0f
        private var cachedMarqueeArtistWidth = 0f

        private fun measureCachedText(text: String, paint: Paint): Float {
            val size = paint.textSize
            if (paint === titlePaint) {
                if (text == cachedMarqueeTitle && size == cachedMarqueeTitleSize) return cachedMarqueeTitleWidth
                val w = paint.measureText(text)
                cachedMarqueeTitle = text
                cachedMarqueeTitleSize = size
                cachedMarqueeTitleWidth = w
                return w
            }
            if (paint === artistPaint) {
                if (text == cachedMarqueeArtist && size == cachedMarqueeArtistSize) return cachedMarqueeArtistWidth
                val w = paint.measureText(text)
                cachedMarqueeArtist = text
                cachedMarqueeArtistSize = size
                cachedMarqueeArtistWidth = w
                return w
            }
            return paint.measureText(text)
        }

        private fun drawMarquee(canvas: Canvas, text: String, cx: Float, cy: Float, paint: Paint, maxWidth: Float) {
            val textWidth = measureCachedText(text, paint)
            val shouldScroll = text.length > 12 && textWidth > maxWidth

            if (!shouldScroll) {
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(text, cx, cy, paint)
            } else {
                marqueeActive = true
                paint.textAlign = Paint.Align.LEFT
                val speed = 100f
                val gap = 150f
                val loopWidth = textWidth + gap
                val shift = (time * speed) % loopWidth

                canvas.save()
                canvas.clipRect(cx - (maxWidth/2 + 20), cy - 100, cx + (maxWidth/2 + 20), cy + 100)
                val startX = (cx - (maxWidth/2))
                val drawX = startX + (maxWidth) - shift

                canvas.drawText(text, drawX, cy, paint)
                if (drawX + textWidth + gap < cx + (maxWidth/2)) {
                    canvas.drawText(text, drawX + loopWidth, cy, paint)
                }
                if (drawX > startX) {
                    canvas.drawText(text, drawX - loopWidth, cy, paint)
                }
                canvas.restore()
            }
        }

        private fun withAlpha(color: Int, alpha: Int): Int {
            return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        }

        /**
         * Refresh the field pair when the album art changes, keeping the previous one for crossfade.
         *
         * The field swap drives its OWN fade clock ([ogFadeProgress]) rather than reusing the global
         * colour-transition [fadeProgress]. Two reasons:
         *  - The palette transition and the album-art transition do not fire on the same frame
         *    (Palette runs async), so fadeProgress was routinely already at 1.0 by the time the new
         *    field existed - the crossfade branch never ran, which is why track changes hard-cut.
         *  - The original app faded the field over a fixed wall-clock duration, independent of any
         *    colour easing.
         */
        private fun ensureOgFields() {
            val pinned = PaletteHistoryStore.pinnedSnapshot
            val artToBlur = (if (pinned != null) PaletteHistoryStore.pinnedArtwork else MusicListenerService.currentAlbumArt)
                ?.takeUnless { it.isRecycled }
            val fallbackColors = pinned?.colors ?: MusicListenerService.currentColors
            // Palette lists are stable until the next track. They also key a pin with no bitmap
            // after a restart, without building a string at the display frame rate.
            val targetKey: Any = artToBlur ?: fallbackColors
            if (ogFieldBuilding != null && ogFieldBuilding != targetKey) {
                // A -> B -> A before B finishes: cancel B even on a cache hit for A.
                ogFieldGeneration++
                ogFieldBuilding = null
            }
            if (pinned == null && artToBlur == null && ogFieldNew == null) return
            if (ogFieldSource == targetKey && ogFieldNew?.isRecycled == false) return
            if (ogFieldBuilding == targetKey) return

            ogFieldBuilding = targetKey
            val generation = ++ogFieldGeneration
            ogFieldExecutor.execute {
                if (engineDestroyed || generation != ogFieldGeneration) return@execute
                val next = DiffuseFieldBuilder.getOrBuildSharedField(targetKey, artToBlur, fallbackColors, ogFieldPx)
                ogFieldHandler.post {
                    if (engineDestroyed || generation != ogFieldGeneration) {
                        if (generation == ogFieldGeneration) ogFieldBuilding = null
                        return@post
                    }
                    ogFieldBuilding = null
                    if (next == null) return@post
                    if (artToBlur != null && artToBlur.isRecycled) return@post
                    val previous = ogFieldNew
                    val older = ogFieldOld
                    val start = if (previous != null && older != null && ogFadeProgress < 1f) {
                        val snapshot = Bitmap.createBitmap(ogFieldPx, ogFieldPx, Bitmap.Config.RGBA_F16)
                        val c = Canvas(snapshot)
                        c.drawBitmap(older, 0f, 0f, null)
                        ogBlendPaint.alpha = (easedFieldMix() * 255f).toInt().coerceIn(0, 255)
                        c.drawBitmap(previous, 0f, 0f, ogBlendPaint)
                        snapshot
                    } else previous ?: ensureIdleField()
                    ogFieldOld = start
                    ogFieldNew = next
                    ogFieldSource = targetKey
                    ogFadeProgress = if (start == null) 1f else 0f
                    wakeRenderer()
                    visualizerSilentSleep = false
                    silentFftTicks = 0
                    tempoTracker.onTrackChanged()
                }
            }
        }

        private fun drawOgDiffuseReal(canvas: Canvas, w: Float, h: Float) {
            ensureOgFields()
            val albumField = ogFieldNew?.takeUnless { it.isRecycled }
            val isIdleField = albumField == null
            val newField = albumField ?: ensureIdleField()

            if (newField == null || newField.isRecycled) {
                // Some players publish metadata without cover art. Keep the idle state atmospheric
                // by using a cached, palette-derived wash instead of a single flat color.
                canvas.drawColor(Color.DKGRAY)
                return
            }

            // Track-change crossfade state. On API 33+ this is handed straight to the warp shader,
            // which mixes the two fields per-fragment. It is NOT pre-composited into an intermediate
            // bitmap any more: that required a software Canvas, and a software Canvas cannot draw a
            // RuntimeShader, so every fade threw and the frame fell back to the flat background
            // colour for the whole ogFadeSeconds window.
            val fieldFade = if (isIdleField) 1f else easedFieldMix()
            val prevField = ogFieldOld?.takeIf { fieldFade < 0.999f && !it.isRecycled }

            // Beat-reactive zoom border scaled by adaptive BPM/energy cadence when enabled.
            val tempoActive = isAdaptiveTempoEnabled && MusicListenerService.currentIsPlaying
            val tempoPulse = if (tempoActive) tempoTracker.pulseMultiplier else 1f
            val tempoResponse = if (tempoActive) tempoTracker.responseMultiplier else 1f
            val beatTarget = (((bassEnergy + trebleEnergy * fluidTreble) * userBeatPulse * tempoPulse + surgeProgress * 0.6f) * ogUserStrength).coerceIn(0f, 1.4f)
            if (beatTarget > 0.0001f || ogBorderEased > 0.0005f) {
                ogBorderEased += (beatTarget - ogBorderEased) * (1f - kotlin.math.exp(-ogLastDtSec * fluidResponse * tempoResponse))
                if (beatTarget <= 0.0001f && ogBorderEased < 0.0005f) ogBorderEased = 0f
            } else {
                ogBorderEased = 0f
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !ogWarpFailed) {
                try {
                    drawOgWarpShader(canvas, w, h, newField, prevField, fieldFade)
                    lastFrameUsedAgsl = true
                    return
                } catch (e: RuntimeException) {
                    ogWarpFailed = true
                    lastFrameUsedAgsl = false
                    ogRuntimeShader = null
                    compiledStyle = null
                    ogBoundField = null
                    ogBoundOldField = null
                    ogFieldPaint.shader = null
                    ogFieldPaint.colorFilter = null
                    android.util.Log.w("DiffuseWallpaper", "Using bitmap drift after shader failure for ${currentStyle.prefValue}", e)
                }
            }
            lastFrameUsedAgsl = false
            drawFieldBackground(canvas)
            val field = if (prevField != null) {
                val blend = ensureOgBlendBitmap()
                if (blend != null) {
                    val bc = ogFieldBlendCanvas!!
                    destRect.set(0f, 0f, ogFieldPx.toFloat(), ogFieldPx.toFloat())
                    bc.drawBitmap(prevField, null, destRect, null)
                    ogBlendPaint.alpha = (fieldFade * 255f).toInt().coerceIn(0, 255)
                    bc.drawBitmap(newField, null, destRect, ogBlendPaint)
                    blend
                } else newField
            } else newField
            drawOgFieldFallback(canvas, w, h, field)
        }

        private fun drawFieldBackground(canvas: Canvas) {
            val invT = 1f - fadeProgress
            val visualProgress = 1f - invT * invT * invT * invT * invT
            val old = applyTuning(oldColors.getOrElse(0) { Color.GRAY })
            val new = applyTuning(targetColors.getOrElse(0) { Color.GRAY })
            canvas.drawColor(lerpColor(old, new, visualProgress))
        }

        /** Build a soft, organic palette field once per palette. A multi-stop diagonal gradient
         * created straight bands across the wallpaper when media metadata had no cover image. */
        private fun ensureIdleField(): Bitmap? {
            val current = idleFieldBitmap
            if (current != null && !current.isRecycled && idleFieldColors === targetColors) return current

            val bitmap = DiffuseFieldBuilder.getOrBuildSharedField(targetColors, null, targetColors, ogFieldPx)
            idleFieldBitmap = bitmap
            idleFieldColors = targetColors
            return bitmap
        }

        private fun ensureOgBlendBitmap(): Bitmap? {
            val existing = ogFieldBlend
            if (existing != null && !existing.isRecycled) return existing
            return try {
                val b = Bitmap.createBitmap(ogFieldPx, ogFieldPx, Bitmap.Config.RGBA_F16)
                ogFieldBlend = b
                ogFieldBlendCanvas = Canvas(b)
                b
            } catch (_: Exception) { null }
        }

        private fun drawOgWarpShader(
            canvas: Canvas,
            w: Float,
            h: Float,
            field: Bitmap,
            oldField: Bitmap?,
            fieldMix: Float
        ) {
            val shader = ogRuntimeShader?.takeIf { compiledStyle == currentStyle }
                ?: ((ogShaderCache[currentStyle] as? android.graphics.RuntimeShader)
                    ?: android.graphics.RuntimeShader(
                        currentStyle.buildAgsl(
                            noiseLayers = fluidComplexity.toInt(),
                            persistence = fluidPersistence,
                            frequency = fluidFrequency
                        )
                    ).also { ogShaderCache[currentStyle] = it }).also {
                    ogRuntimeShader = it
                    compiledStyle = currentStyle
                    ogBoundField = null
                    ogBoundOldField = null
                    ogBoundMix = Float.NaN
                    ogBoundBorder = Float.NaN
                    ogBoundVignette = Float.NaN
                    ogUniformsDirty = true
                }
            val fieldShader = cachedFieldShader(field, previous = false)
            if (fieldShader !== ogBoundField) {
                fieldShader.setLocalMatrix(null)
                shader.setInputShader("field", fieldShader)
                ogBoundField = fieldShader
            }
            val prevShader = if (oldField == null) fieldShader else cachedFieldShader(oldField, previous = true)
            if (prevShader !== ogBoundOldField) {
                prevShader.setLocalMatrix(null)
                shader.setInputShader("fieldOld", prevShader)
                ogBoundOldField = prevShader
            }
            val mix = if (oldField == null) 1f else fieldMix
            if (mix != ogBoundMix) {
                shader.setFloatUniform("fieldMix", mix)
                ogBoundMix = mix
            }
            val renderScale = computeEffectiveRenderScale()
            val useScaledLayer = renderScale < 0.99f && w >= 480f && h >= 480f
            val targetW = if (useScaledLayer) ((w * renderScale).toInt() and 1.inv()).coerceAtLeast(320) else w.toInt()
            val targetH = if (useScaledLayer) ((h * renderScale).toInt() and 1.inv()).coerceAtLeast(320) else h.toInt()
            val drawW = targetW.toFloat()
            val drawH = targetH.toFloat()

            if (ogUniformsDirty || drawW != ogShaderWidth || drawH != ogShaderHeight) {
                shader.setFloatUniform("resolution", drawW, drawH)
                shader.setFloatUniform("fieldRes", ogFieldPx.toFloat(), ogFieldPx.toFloat())
                shader.setFloatUniform("scale", ogUserScale)
                shader.setFloatUniform("turbulence", fluidTurbulence)
                shader.setFloatUniform("stretch", fluidStretch)
                shader.setFloatUniform("morph", fluidMorph)
                shader.setFloatUniform("offsetX", fluidOffsetX)
                shader.setFloatUniform("offsetY", fluidOffsetY)
                shader.setFloatUniform("contrast", fluidContrast)
                RenderStyle.setStaticPrecomputedUniforms(
                    shader, drawW, drawH, fluidStretch, ogColorMatrix3x3, currentTransitionStyle, userGrainOpacity
                )
                if (fluidSwirl == 0f) shader.setFloatUniform("rotation", 1f, 0f)
                if (fluidFlow == 0f) shader.setFloatUniform("travel", 0f, 0f)
                fluidTravelX = cos(fluidDirection)
                fluidTravelY = sin(fluidDirection)
                ogShaderWidth = drawW
                ogShaderHeight = drawH
                ogBoundVignette = 0f
                ogUniformsDirty = false
            }
            val morphedTime = ogNoiseClock * fluidMorph
            shader.setFloatUniform("timeScaled", ogNoiseClock)
            RenderStyle.setFramePrecomputedUniforms(shader, currentStyle, morphedTime)
            val borderVal = ogBorderEased * 0.35f
            if (borderVal != ogBoundBorder) {
                shader.setFloatUniform("border", borderVal)
                ogBoundBorder = borderVal
            }
            val vigVal = if (isCenterArtEnabled) 0f else computeEffectiveVignetteNorm()
            if (vigVal != ogBoundVignette) {
                shader.setFloatUniform("vignette", vigVal)
                ogBoundVignette = vigVal
            }
            if (fluidSwirl != 0f) {
                val angle = fluidSwirl * sin(morphedTime * 0.3f)
                shader.setFloatUniform("rotation", cos(angle), sin(angle))
            }
            if (fluidFlow != 0f) {
                shader.setFloatUniform("travel", fluidTravelX * ogNoiseClock * fluidFlow, fluidTravelY * ogNoiseClock * fluidFlow)
            }
            shader.setFloatUniform("clockCos", cos(morphedTime))

            if (useScaledLayer) {
                // Scale the field separately so text, Center Art and Ink Trails stay at native resolution.
                val node = shaderRenderNode ?: android.graphics.RenderNode("DiffuseShaderLayer").also {
                    it.setUseCompositingLayer(true, shaderUpscalePaint)
                    shaderRenderNode = it
                }
                if (shaderLayerW != targetW || shaderLayerH != targetH) {
                    node.setPosition(0, 0, targetW, targetH)
                    shaderLayerW = targetW
                    shaderLayerH = targetH
                }
                val rc = node.beginRecording(targetW, targetH)
                ogFieldPaint.shader = shader
                ogFieldPaint.colorFilter = null
                rc.drawRect(0f, 0f, drawW, drawH, ogFieldPaint)
                ogFieldPaint.shader = null
                node.endRecording()

                canvas.save()
                canvas.scale(w / drawW, h / drawH)
                canvas.drawRenderNode(node)
                canvas.restore()
            } else {
                ogFieldPaint.shader = shader
                ogFieldPaint.colorFilter = null
                canvas.drawRect(0f, 0f, w, h, ogFieldPaint)
                ogFieldPaint.shader = null
            }
        }

        /** Reuse the shader wrappers bound to RuntimeShader children instead of allocating two per frame. */
        private fun cachedFieldShader(bitmap: Bitmap, previous: Boolean): BitmapShader {
            val cachedBitmap = if (previous) ogOldFieldShaderBitmap else ogFieldShaderBitmap
            val cachedShader = if (previous) ogOldFieldShader else ogFieldShader
            if (cachedBitmap === bitmap && cachedShader != null && !bitmap.isRecycled) return cachedShader

            val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            // RuntimeShader child bitmaps otherwise use point sampling and expose the field's texels.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
            }
            if (previous) {
                ogOldFieldShaderBitmap = bitmap
                ogOldFieldShader = shader
            } else {
                ogFieldShaderBitmap = bitmap
                ogFieldShader = shader
            }
            return shader
        }

        /**
         * Builds the colour-tuning filter (saturation / brightness / hue) that is applied to the OG
         * field as it is drawn. The retired blob renderers applied these per-blob in software via
         * [applyTuning]; the OG field is a single shader draw, so the equivalent is one ColorMatrix on
         * [ogFieldPaint]. Returns null when all three controls sit at neutral so the common case pays
         * nothing.
         */
        private fun buildOgTuneFilter() {
            val effectiveBright = if (isOledShieldActive()) (userBright * 0.56f).coerceAtLeast(0.22f) else userBright
            ogColorMatrix3x3 = DiffuseFieldBuilder.buildColorMatrix3x3(userSat, effectiveBright, userHue)
            ogTuneFilter = DiffuseFieldBuilder.buildColorTuneFilter(userSat, effectiveBright, userHue)
            ogUniformsDirty = true
        }

        private fun drawOgFieldFallback(canvas: Canvas, w: Float, h: Float, field: Bitmap) {
            // No RuntimeShader: upscale the blurred field to fill, with a slow drift + beat zoom so it
            // still breathes like the original liquid wash.
            val drift = time * 0.06f
            val zoom = 1.18f + ogBorderEased * 0.10f
            val fw = ogFieldPx.toFloat()
            val fh = ogFieldPx.toFloat()
            ogFieldMatrix.reset()
            // Scale field to cover the screen at `zoom`, keeping it centred.
            val sx = (w / fw) * zoom
            val sy = (h / fh) * zoom
            ogFieldMatrix.postScale(sx, sy)
            val extraX = fw * sx - w
            val extraY = fh * sy - h
            ogFieldMatrix.postTranslate(
                -extraX * (0.5f + 0.5f * sin(drift)),
                -extraY * (0.5f + 0.5f * cos(drift * 0.8f))
            )
            val shader = cachedFieldShader(field, previous = false)
            shader.setLocalMatrix(ogFieldMatrix)
            ogFieldPaint.shader = shader
            ogFieldPaint.colorFilter = ogTuneFilter
            canvas.drawRect(0f, 0f, w, h, ogFieldPaint)
            ogFieldPaint.shader = null
            ogFieldPaint.colorFilter = null
            shader.setLocalMatrix(null)
            currentStyle.drawCanvasFallbackAccent(
                canvas = canvas,
                w = w,
                h = h,
                clock = ogNoiseClock * fluidMorph,
                pulse = ogBorderEased,
                colors = targetColors,
                paint = ogOverlayPaint,
                path = glassPath
            )
        }

        /**
         * Field-wide film grain batched into a single drawPoints GPU call (instead of 36 drawCircle
         * calls per frame) to keep Skia command submission lean while preserving the exact look.
         */
        private fun drawOgGrain(canvas: Canvas, w: Float, h: Float) {
            val grainAlpha = userGrainAlpha
            if (grainAlpha <= 0 || w <= 0f || h <= 0f) return
            grainPaint.alpha = grainAlpha
            val tx = time * 17f
            val ty = time * 11f
            val invW = 1f / w
            val invH = 1f / h
            for (i in 0 until 36) {
                val rx = i * 97f + tx
                val ry = i * 181f + ty
                grainPoints[i * 2] = rx - kotlin.math.floor(rx * invW) * w
                grainPoints[i * 2 + 1] = ry - kotlin.math.floor(ry * invH) * h
            }
            canvas.drawPoints(grainPoints, grainPaint)
        }

        private var surfaceDiagonal = 0f

        private fun drawChargePulse(canvas: Canvas, w: Float, h: Float) {
            if (chargePulseProgress <= 0.005f || w <= 0f || h <= 0f) return
            val t = (1f - chargePulseProgress).coerceIn(0f, 1f)
            val inv = 1f - t
            val eased = 1f - inv * inv * inv
            val fade = (inv * inv * (if (t < 0.14f) t / 0.14f else 1f)).coerceIn(0f, 1f)
            if (fade <= 0.005f) return

            val diag = if (w == screenW.toFloat() && h == screenH.toFloat()) surfaceDiagonal
                else hypot(w.toDouble(), h.toDouble()).toFloat()
            val radius = (diag * (0.12f + eased * 1.18f)).coerceAtLeast(16f)
            val cx = w * 0.5f
            val cy = h * 0.96f
            if (pulsePalette !== targetColors) {
                pulsePalette = targetColors
                pulseAccent = DiffuseFieldBuilder.accentHighlightColor(targetColors)
            }
            val ringPeak = withAlpha(Color.WHITE, (fade * 155f).toInt())
            val ringTint = withAlpha(pulseAccent, (fade * 125f).toInt())
            val innerGlow = withAlpha(pulseAccent, (fade * 52f).toInt())

            chargePulseColors[0] = Color.TRANSPARENT
            chargePulseColors[1] = innerGlow
            chargePulseColors[2] = ringTint
            chargePulseColors[3] = ringPeak
            chargePulseColors[4] = Color.TRANSPARENT
            chargePulsePaint.shader = RadialGradient(
                cx,
                cy,
                radius,
                chargePulseColors,
                chargePulseStops,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, chargePulsePaint)
            chargePulsePaint.shader = null
        }

        private fun computeEffectiveRenderScale(): Float {
            val base = currentStyle.renderScale
            if (isOledShieldActive() || thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
                return if (base <= 0.55f) 0.42f else 0.50f
            }
            if (isPowerSaver || systemPowerSave || keyguardLocked || thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) {
                return min(base, 0.62f)
            }
            return base
        }

        private fun computeEffectiveVignetteNorm(): Float {
            val shieldFloor = if (isOledShieldActive()) 148f else 0f
            val base = maxOf(userVignette, shieldFloor)
            if (base <= 0f) return 0f
            return ((base + bassEnergy * 100f).coerceIn(0f, 255f)) / 255f
        }

        private fun drawVignetteLayer(canvas: Canvas) {
            val shieldFloor = if (isOledShieldActive()) 148f else 0f
            val effectiveBaseVignette = maxOf(userVignette, shieldFloor)
            if (effectiveBaseVignette <= 0f) return
            val w = canvas.width
            val h = canvas.height
            if (w <= 0 || h <= 0) return
            val shader = if (vignetteShader != null && vignetteShaderW == w && vignetteShaderH == h) {
                vignetteShader!!
            } else {
                val radius = hypot(w.toDouble(), h.toDouble()).toFloat() / 1.2f
                RadialGradient(
                    w / 2f,
                    h / 2f,
                    radius,
                    intArrayOf(Color.TRANSPARENT, Color.BLACK),
                    floatArrayOf(0.4f, 1.0f),
                    Shader.TileMode.CLAMP
                ).also {
                    vignetteShader = it
                    vignetteShaderW = w
                    vignetteShaderH = h
                }
            }
            val beatDarkness = bassEnergy * 100f
            val finalVigAlpha = (effectiveBaseVignette + beatDarkness).coerceIn(0f, 255f).toInt()
            vignettePaint.shader = shader
            vignettePaint.alpha = finalVigAlpha
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), vignettePaint)
            vignettePaint.shader = null
        }

        private fun cancelCenterArtRequest() {
            centerArtGeneration++
            lastProcessedArt = null
            centerArtPending = false
        }

        private fun clearCenterArt() {
            if (lastProcessedArt != null) cancelCenterArtRequest()
            centerArtBitmap = null
        }

        private fun prepareCenterArt() {
            val source = MusicListenerService.currentAlbumArt
            if (source == null || source.isRecycled) {
                clearCenterArt()
                return
            }
            if (source === lastProcessedArt) return
            val generation = ++centerArtGeneration
            lastProcessedArt = source
            val blur = centerArtBlur
            centerArtPending = blur >= 0.05f
            if (!centerArtPending) {
                centerArtBitmap = source
                return
            }

            // Keep displaying the last completed cover during a change. Skipped work and stale
            // completions can occur on fast track skips or while dragging the blur slider.
            ogFieldExecutor.execute {
                if (engineDestroyed || generation != centerArtGeneration) return@execute
                val result = try {
                    CenterArtwork.prepare(source, blur)
                } catch (e: RuntimeException) {
                    android.util.Log.w("DiffuseWallpaper", "Could not prepare center artwork", e)
                    source
                }
                ogFieldHandler.post {
                    if (engineDestroyed || generation != centerArtGeneration) return@post
                    centerArtPending = false
                    if (source !== MusicListenerService.currentAlbumArt || result.isRecycled) {
                        lastProcessedArt = null
                    } else {
                        centerArtBitmap = result
                    }
                    wakeRenderer()
                }
            }
        }

        private fun draw(): Boolean {
            if (isCenterArtEnabled && centerArtOpacity > 0) prepareCenterArt()
            val holder = surfaceHolder
            var canvas: Canvas? = null
            var rendered = false
            try {
                canvas = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    holder.lockHardwareCanvas()
                } else {
                    holder.lockCanvas()
                }
                if (canvas == null) return false

                if (isDebug) {
                    frames++
                    val nowNs = System.nanoTime()
                    val elapsedMs = (nowNs - debugLastTimeNs) / 1_000_000L
                    if (elapsedMs >= 1000) {
                        fps = (frames * 1000 / elapsedMs).toInt()
                        frames = 0
                        debugLastTimeNs = nowNs
                    }
                }

                // --- COLOR TRANSITION ---
                val newColorsFromListener = PaletteHistoryStore.pinnedSnapshot?.colors
                    ?: MusicListenerService.currentColors
                if (newColorsFromListener !== targetColors && newColorsFromListener != targetColors) {
                    oldColors = targetColors
                    targetColors = newColorsFromListener
                    fadeProgress = 0.0f
                }
                if (fadeProgress < 1.0f) {
                    fadeProgress += ogLastDtSec / ogFadeSeconds
                    if (fadeProgress > 1.0f) fadeProgress = 1.0f
                }

                val w = canvas.width.toFloat()
                val h = canvas.height.toFloat()
                val cx = w / 2f
                val cy = h / 2f

                // The style shader draws the field; overlays stay at native surface resolution.
                drawOgDiffuseReal(canvas, w, h)
                if (chargePulseProgress > 0.005f) drawChargePulse(canvas, w, h)
                if (hasInkTrails) hasInkTrails = inkTrails.draw(canvas, min(w, h))

                run {
                    val cover = centerArtBitmap
                    if (isCenterArtEnabled && centerArtOpacity > 0 && cover != null && !cover.isRecycled) {
                        val halfSize = 400f * centerArtScale
                        centerArtPaint.alpha = centerArtOpacity
                        destRect.set(cx - halfSize, cy - halfSize, cx + halfSize, cy + halfSize)
                        canvas.drawBitmap(cover, null, destRect, centerArtPaint)
                    }

                    // On API 33+ AGSL shaders, organic film grain & vignette are both folded into
                    // the single fragment pass (1 single GPU draw call per frame, even under OLED
                    // Shield!). Only draw separate Canvas overlays on API < 33 or over Center Art.
                    if (!lastFrameUsedAgsl) {
                        drawOgGrain(canvas, w, h)
                        drawVignetteLayer(canvas)
                    } else if (isCenterArtEnabled) {
                        drawVignetteLayer(canvas)
                    }

                    marqueeActive = false
                    if (isWidgetEnabled) {
                        val widgetX = (w * userPosX); val widgetY = (h * userPosY)
                        val targetArt = MusicListenerService.currentAlbumArt
                        if (targetArt != activeArt) {
                            oldArt = activeArt
                            activeArt = targetArt
                            artFadeProgress = 0f
                        }
                        if (artFadeProgress < 1.0f) {
                            artFadeProgress = (artFadeProgress + (ogLastDtSec / ogFadeSeconds.coerceAtLeast(0.25f))).coerceAtMost(1.0f)
                        } else {
                            oldArt = null
                        }

                        val artSize = 300f * userWidgetScale
                        val artLeft = widgetX - (artSize/2); val artTop = widgetY - (artSize/2)

                        canvas.save()
                        val textBoxHeight = 150f * userWidgetScale
                        val padding = 20f
                        canvas.clipRect(artLeft - padding, artTop - padding, artLeft + artSize + padding, artTop + artSize + textBoxHeight + padding)

                        destRect.set(artLeft, artTop, artLeft+artSize, artTop+artSize)

                        if (oldArt != null && artFadeProgress < 1.0f) {
                            artPaint.alpha = 255
                            canvas.drawBitmap(oldArt!!, null, destRect, artPaint)
                        }
                        if (activeArt != null) {
                            val smoothAlpha = if (oldArt != null) artFadeProgress * artFadeProgress * (3 - 2 * artFadeProgress) else 1.0f
                            artFadePaint.alpha = (smoothAlpha * 255).toInt()
                            canvas.drawBitmap(activeArt!!, null, destRect, artFadePaint)
                        }

                        if (activeArt != null || oldArt != null) {
                            val title = MusicListenerService.currentTitle
                            val artist = MusicListenerService.currentArtist
                            val textY = artTop + artSize + (70f * userWidgetScale)
                            val maxTextW = w * 0.8f
                            drawMarquee(canvas, title, widgetX, textY, titlePaint, maxTextW)
                            drawMarquee(canvas, artist, widgetX, textY + (50f * userWidgetScale), artistPaint, maxTextW)
                        }
                        canvas.restore()
                    }
                } // end liquid vs classic branch

                if (isDebug) {
                    canvas.drawText("FPS: $fps", 100f, 200f, debugPaint)
                }
                rendered = true
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                if (canvas != null) {
                    try {
                        holder.unlockCanvasAndPost(canvas)
                    } catch (e: Exception) {
                        rendered = false
                        e.printStackTrace()
                    }
                }
            }
            return rendered
        }
    }
}
