package com.gushypushy.diffusereborn

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.View
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Live in-app preview of the active [RenderStyle].
 *
 * On Android 13+ (API 33+) this runs the exact same AGSL [android.graphics.RuntimeShader] and
 * RGBA_F16 blurred album-art field used by [DiffuseWallpaperService], so picking a style or
 * dragging any fluid/colour slider updates the preview in real time. Older Android versions use
 * the blurred field drift paired with each style's Canvas accent fallback.
 */
class DiffusePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs),
    Choreographer.FrameCallback,
    SharedPreferences.OnSharedPreferenceChangeListener {

    internal companion object {
        private const val PREVIEW_FIELD_PX = 256
        private const val OG_SPEED_PLAYING = 0.22f
        private const val OG_TIME_WRAP = 10000f
        private val SHARED_KEYS = setOf(
            "og_speed", "og_strength", "og_transition", "beat", "sat", "bright", "hue_shift"
        )
        private val SHADER_KEYS = setOf(
            RenderStyle.PREF_KEY, TransitionStyle.PREF_KEY, "og_scale", "fluid_turbulence",
            "fluid_detail", "fluid_persistence", "fluid_frequency", "fluid_swirl", "fluid_stretch",
            "fluid_direction", "fluid_flow", "fluid_morph", "fluid_offset_x", "fluid_offset_y",
            "fluid_contrast", "grain", "vignette"
        )

        // Reuse the process-wide LITTLE-core worker & shared RGBA_F16 Kawase field cache in
        // DiffuseFieldBuilder so previews/Desk Stand never duplicate wallpaper blur builds or threads.
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var cachedFieldKey: Any? = null
        @Volatile private var buildingFieldKey: Any? = null
        @Volatile private var cachedArtField: Bitmap? = null
        @Volatile private var prevArtField: Bitmap? = null
        @Volatile private var fieldReadyUptimeMs: Long = 0L
        @Volatile private var buildGeneration: Long = 0L

        private var cachedIdleColors: List<Int> = emptyList()
        private var cachedIdleField: Bitmap? = null

        private fun requestField(art: Bitmap?, fallbackColors: List<Int>, pinned: Boolean) {
            val key: Any = art ?: fallbackColors
            if (buildingFieldKey != null && buildingFieldKey != key) {
                buildGeneration++
                buildingFieldKey = null
            }
            if (!pinned && art == null && cachedArtField == null) return
            if (cachedFieldKey == key && cachedArtField?.isRecycled == false) return
            if (buildingFieldKey == key) return

            buildingFieldKey = key
            val gen = ++buildGeneration
            DiffuseFieldBuilder.fieldExecutor.execute {
                if (gen != buildGeneration) return@execute
                val built = DiffuseFieldBuilder.getOrBuildSharedField(key, art, fallbackColors, PREVIEW_FIELD_PX)
                mainHandler.post {
                    if (gen != buildGeneration) return@post
                    buildingFieldKey = null
                    if (built == null || art?.isRecycled == true) return@post
                    prevArtField = cachedArtField ?: cachedIdleField
                    cachedArtField = built
                    cachedFieldKey = key
                    fieldReadyUptimeMs = android.os.SystemClock.uptimeMillis()
                }
            }
        }

        fun getIdleField(colors: List<Int>): Bitmap? {
            val current = cachedIdleField
            if (current != null && !current.isRecycled && cachedIdleColors === colors) return current
            val built = DiffuseFieldBuilder.getOrBuildSharedField(colors, null, colors, PREVIEW_FIELD_PX)
            cachedIdleField = built
            cachedIdleColors = colors
            return built
        }

        fun trimTransientCaches() {
            prevArtField = null
            cachedIdleField = null
            cachedIdleColors = emptyList()
        }
    }

    private val choreographer = Choreographer.getInstance()
    private val prefs: SharedPreferences = context.getSharedPreferences("diffuse_prefs", Context.MODE_PRIVATE)

    private var isVisible = false
    private var coveredByDialog = false
    private var animating = false
    private var listenerRegistered = false
    private var screenW = 0f
    private var screenH = 0f
    private var lastFrameTimeNs = 0L
    private var lastDrawTimeNs = 0L
    // Small UI indicators can share a frame that is already being drawn.
    internal var frameObserver: Choreographer.FrameCallback? = null
    var maxFps: Float = 60f
        set(value) {
            field = value.coerceIn(10f, 60f)
            frameIntervalNs = (1_000_000_000L / field).toLong()
        }
    /**
     * When true, renders the Kawase-blurred RGBA_F16 album field directly with slow orbital zoom
     * and smooth crossfades instead of stacking a full-screen GPU AGSL shader + 24px RenderEffect
     * blur pyramid (saves ~50 MB scratch GPU VRAM & cuts backdrop GPU cost ~40x).
     */
    var backdropSoftMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                releaseShaderLayer()
            } else {
                // The soft backdrop applies a local matrix to these same BitmapShaders.
                boundField = null
                boundOldField = null
            }
            uniformsDirty = true
            invalidate()
        }
    private var frameIntervalNs: Long = (1_000_000_000L / 60f).toLong()

    // Animation state
    private var noiseClock = 0f
    private var syntheticPulse = 0f

    // Shared rendering settings (mirrored from DiffuseWallpaperService)
    private var currentStyle: RenderStyle = RenderStyle.OG_DIFFUSE
    private var compiledStyle: RenderStyle? = null
    private var currentTransitionStyle: TransitionStyle = TransitionStyle.CROSSFADE
    private var demoTransitionProgress: Float = 1f
    private var demoTransitionFromField: Bitmap? = null
    private var ogUserScale = 1.0f
    private var ogUserSpeed = 1.0f
    private var ogUserStrength = 1.0f
    private var ogFadeSeconds = 1.6f
    private var userBeatPulse = 1.0f
    private var userSat = 1.25f
    private var userBright = 1.0f
    private var userHue = 0f
    private var tuneInitialized = false
    private var tuneFilter: ColorMatrixColorFilter? = null
    private var colorMatrix3x3: FloatArray? = null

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
    private var userGrainOpacity = 0.22f
    private var userVignetteNorm = 0f
    private var fluidTravelX = 1f
    private var fluidTravelY = 0f

    // AGSL RuntimeShader state (API 33+)
    private var runtimeShader: android.graphics.RuntimeShader? = null
    private val shaderCache = java.util.EnumMap<RenderStyle, Any>(RenderStyle::class.java)
    private var uniformsDirty = true
    private var shaderSettingsDirty = true
    private var sharedSettingsDirty = true
    private var shaderFailed = false
    private var shaderWidth = 0f
    private var shaderHeight = 0f
    private var shaderRenderNode: android.graphics.RenderNode? = null
    private var shaderLayerW = 0
    private var shaderLayerH = 0
    private val shaderUpscalePaint = Paint().apply {
        isFilterBitmap = true
        isDither = true
        isAntiAlias = false
    }
    private var boundField: BitmapShader? = null
    private var boundOldField: BitmapShader? = null
    private var boundMix = Float.NaN
    private var boundBorder = Float.NaN
    private var boundVignette = Float.NaN
    private var fieldShaderBitmap: Bitmap? = null
    private var fieldShader: BitmapShader? = null
    private var oldFieldShaderBitmap: Bitmap? = null
    private var oldFieldShader: BitmapShader? = null

    // Paints & Canvas fallback helpers
    private val fieldPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = true
        isDither = true
    }
    private val shaderLayerPaint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = true
        isDither = true
        // Offscreen RenderNode layer is 100% opaque; BlendMode.SRC skips reading old tile memory.
        blendMode = android.graphics.BlendMode.SRC
    }
    private val fallbackPaint = Paint().apply {
        isAntiAlias = true
        isDither = true
    }
    private val fallbackPath = Path()
    private val fallbackMatrix = Matrix()

    init {
        PaletteHistoryStore.ensureLoaded(context)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!listenerRegistered) {
            prefs.registerOnSharedPreferenceChangeListener(this)
            listenerRegistered = true
        }
        shaderSettingsDirty = true
        sharedSettingsDirty = true
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        animating = false
        choreographer.removeFrameCallback(this)
        if (listenerRegistered) {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            listenerRegistered = false
        }
        runtimeShader = null
        shaderCache.clear()
        compiledStyle = null
        boundField = null
        boundOldField = null
        fieldShader = null
        oldFieldShader = null
        fieldShaderBitmap = null
        oldFieldShaderBitmap = null
        releaseShaderLayer()
        super.onDetachedFromWindow()
    }

    private fun releaseShaderLayer() {
        shaderRenderNode?.discardDisplayList()
        shaderRenderNode = null
        shaderLayerW = 0
        shaderLayerH = 0
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        // Audio capture, widget placement, battery and app filters don't affect a preview.
        when (key) {
            null -> {
                shaderSettingsDirty = true
                sharedSettingsDirty = true
            }
            in SHARED_KEYS -> sharedSettingsDirty = true
            in SHADER_KEYS -> shaderSettingsDirty = true
            else -> return
        }
        if (animating && (!backdropSoftMode || sharedSettingsDirty)) invalidate()
    }

    /** Fires a smooth decaying beat pulse so users can preview audio reactivity with a tap. */
    fun triggerPulse(strength: Float = 1.0f) {
        syntheticPulse = strength.coerceIn(0.2f, 1.4f)
        invalidate()
    }

    /** Plays a live preview of the currently selected track-change transition animation. */
    fun triggerTransitionDemo() {
        if (demoTransitionFromField == null || demoTransitionFromField?.isRecycled == true) {
            demoTransitionFromField = DiffuseFieldBuilder.buildIdleField(
                listOf(
                    Color.rgb(228, 92, 134),
                    Color.rgb(246, 174, 78),
                    Color.rgb(122, 68, 204),
                    Color.rgb(42, 198, 214)
                ),
                PREVIEW_FIELD_PX
            )
        }
        demoTransitionProgress = 0f
        invalidate()
    }

    private fun updateSharedSettings() {
        sharedSettingsDirty = false
        ogUserSpeed = (prefs.getIntCompat("og_speed", 50).toFloat() / 50f)
        ogUserStrength = (prefs.getIntCompat("og_strength", 50).toFloat() / 50f)
        ogFadeSeconds = (prefs.getIntCompat("og_transition", 16).toFloat() / 10f).coerceIn(0.1f, 6.0f)
        userBeatPulse = (prefs.getIntCompat("beat", 50).toFloat() / 50f) * 2.0f
        val sat = prefs.getIntCompat("sat", 50) / 50f * 1.25f
        val bright = prefs.getIntCompat("bright", 50) / 50f
        val hue = prefs.getIntCompat("hue_shift", 0).toFloat()
        if (!tuneInitialized || sat != userSat || bright != userBright || hue != userHue) {
            userSat = sat
            userBright = bright
            userHue = hue
            colorMatrix3x3 = DiffuseFieldBuilder.buildColorMatrix3x3(userSat, userBright, userHue)
            tuneFilter = DiffuseFieldBuilder.buildColorTuneFilter(userSat, userBright, userHue)
            tuneInitialized = true
            uniformsDirty = true
        }
    }

    private fun updateShaderSettings() {
        shaderSettingsDirty = false
        val nextStyle = RenderStyle.fromPreference(
            prefs.getString(RenderStyle.PREF_KEY, RenderStyle.OG_DIFFUSE.prefValue)
        )
        if (nextStyle != currentStyle) {
            currentStyle = nextStyle
            runtimeShader = null
            compiledStyle = null
            shaderFailed = false
        }
        currentTransitionStyle = TransitionStyle.fromPreference(
            prefs.getString(TransitionStyle.PREF_KEY, TransitionStyle.CROSSFADE.prefValue)
        )
        ogUserScale = (prefs.getIntCompat("og_scale", 50).toFloat() / 100f) * 1.2f + 0.4f
        fluidTurbulence = prefs.getIntCompat("fluid_turbulence", 50) / 50f
        val detail = prefs.getIntCompat("fluid_detail", 3).coerceIn(1, 5).toFloat()
        val persistence = 0.2f + prefs.getIntCompat("fluid_persistence", 50) / 100f * 0.6f
        val frequency = 1f + prefs.getIntCompat("fluid_frequency", 15) / 100f * 2f
        if (detail != fluidComplexity || persistence != fluidPersistence || frequency != fluidFrequency) {
            runtimeShader = null
            shaderCache.clear()
            compiledStyle = null
            shaderFailed = false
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
        userGrainOpacity = prefs.getIntCompat("grain", 22).toFloat() / 100f
        userVignetteNorm = ((prefs.getIntCompat("vignette", 0).toFloat() / 100f) * 200f / 255f).coerceIn(0f, 1f)
        fluidTravelX = cos(fluidDirection)
        fluidTravelY = sin(fluidDirection)
        uniformsDirty = true
    }

    fun onResume() {
        if (isVisible) return
        isVisible = true
        syncAnimation()
    }

    fun onPause() {
        isVisible = false
        syncAnimation()
        releaseShaderLayer()
    }

    /** Preserve the last composited preview while the user works in a modal dialog. */
    internal fun setCoveredByDialog(covered: Boolean) {
        coveredByDialog = covered
        syncAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimation()
        if (visibility != VISIBLE) releaseShaderLayer()
    }

    private fun syncAnimation() {
        val run = isVisible && !coveredByDialog && isAttachedToWindow && windowVisibility == VISIBLE
        if (animating == run) return
        animating = run
        if (run) {
            lastFrameTimeNs = 0L
            lastDrawTimeNs = 0L
            choreographer.postFrameCallback(this)
        } else choreographer.removeFrameCallback(this)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        screenW = w.toFloat()
        screenH = h.toFloat()
        uniformsDirty = true
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!animating) return

        if (lastFrameTimeNs == 0L) lastFrameTimeNs = frameTimeNanos
        val dtNs = frameTimeNanos - lastFrameTimeNs
        lastFrameTimeNs = frameTimeNanos

        val dtSec = (dtNs.toFloat() / 1_000_000_000f).coerceIn(0f, 0.08f)
        // Always animate at a pleasant live rate in the settings preview even when music is paused.
        val speed = OG_SPEED_PLAYING * ogUserSpeed.coerceAtLeast(0.18f)
        noiseClock += dtSec * speed
        if (noiseClock > OG_TIME_WRAP) noiseClock -= OG_TIME_WRAP

        if (syntheticPulse > 0.005f) {
            syntheticPulse *= exp(-3.4f * dtSec)
        } else {
            syntheticPulse = 0f
        }
        if (demoTransitionProgress < 1f) {
            val demoDuration = ogFadeSeconds.coerceIn(0.9f, 2.2f)
            demoTransitionProgress = (demoTransitionProgress + dtSec / demoDuration).coerceAtMost(1f)
        }

        if (lastDrawTimeNs == 0L || frameTimeNanos - lastDrawTimeNs >= frameIntervalNs - 3_500_000L) {
            frameObserver?.doFrame(frameTimeNanos)
            invalidate()
            lastDrawTimeNs = frameTimeNanos
        }
        val nextDelayMs = ((lastDrawTimeNs + frameIntervalNs - System.nanoTime()) / 1_000_000L - 2L).coerceAtLeast(0L)
        choreographer.postFrameCallbackDelayed(this, nextDelayMs)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = screenW
        val h = screenH
        if (w <= 0f || h <= 0f) return
        // Read once per drawn frame, even if an entire preset just changed. Defer shader-only
        // keys on the soft backdrop until the user actually opens the full-screen preview.
        if (sharedSettingsDirty) updateSharedSettings()
        if (!backdropSoftMode && shaderSettingsDirty) updateShaderSettings()

        val pinned = PaletteHistoryStore.pinnedSnapshot
        val effectiveColors = pinned?.colors ?: MusicListenerService.currentColors
        val art = (if (pinned != null) PaletteHistoryStore.pinnedArtwork else MusicListenerService.currentAlbumArt)
            ?.takeUnless { it.isRecycled }
        requestField(art, effectiveColors, pinned != null)

        val albumField = cachedArtField?.takeUnless { it.isRecycled }
        val field = albumField ?: getIdleField(effectiveColors)
        if (field == null || field.isRecycled) {
            canvas.drawColor(Color.rgb(18, 24, 38))
            return
        }

        val elapsedSec = ((android.os.SystemClock.uptimeMillis() - fieldReadyUptimeMs).coerceAtLeast(0L)) / 1000f
        val rawMix = if (albumField == null) 1f else (elapsedSec / ogFadeSeconds).coerceIn(0f, 1f)
        val trackMix = rawMix * rawMix * (3f - 2f * rawMix)
        val demoActive = demoTransitionProgress < 0.999f && demoTransitionFromField?.isRecycled == false
        val easedMix = if (demoActive) {
            val d = demoTransitionProgress
            d * d * (3f - 2f * d)
        } else {
            trackMix
        }
        val prevField = if (demoActive) {
            demoTransitionFromField
        } else {
            prevArtField?.takeIf { albumField != null && easedMix < 0.999f && !it.isRecycled }
        }

        // Combine subtle organic breathing + user tap pulse for beat preview.
        val breathPulse = (0.14f + 0.14f * sin(noiseClock * 2.2f)) * (ogUserStrength.coerceIn(0f, 1.5f) * 0.35f)
        val totalBorder = ((breathPulse + syntheticPulse * (0.75f + 0.35f * userBeatPulse)) * 0.35f).coerceIn(0f, 0.65f)

        if (backdropSoftMode) {
            drawSoftBackdrop(canvas, w, h, field, prevField, easedMix, totalBorder)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !shaderFailed) {
            try {
                drawRuntimeShader(canvas, w, h, field, prevField, easedMix, totalBorder)
                return
            } catch (e: RuntimeException) {
                shaderFailed = true
                runtimeShader = null
                compiledStyle = null
                boundField = null
                boundOldField = null
                fieldPaint.shader = null
                fieldPaint.colorFilter = null
                Log.w("DiffusePreview", "Falling back to Canvas preview for ${currentStyle.prefValue}", e)
            }
        }

        drawCanvasFallback(canvas, w, h, field, totalBorder)
    }

    private fun drawRuntimeShader(
        canvas: Canvas,
        w: Float,
        h: Float,
        field: Bitmap,
        oldField: Bitmap?,
        fieldMix: Float,
        borderValue: Float
    ) {
        val shader = runtimeShader?.takeIf { compiledStyle == currentStyle }
            ?: ((shaderCache[currentStyle] as? android.graphics.RuntimeShader)
                ?: android.graphics.RuntimeShader(
                    currentStyle.buildAgsl(
                        noiseLayers = fluidComplexity.toInt(),
                        persistence = fluidPersistence,
                        frequency = fluidFrequency
                    )
                ).also { shaderCache[currentStyle] = it }).also {
                runtimeShader = it
                compiledStyle = currentStyle
                boundField = null
                boundOldField = null
                boundMix = Float.NaN
                boundBorder = Float.NaN
                boundVignette = Float.NaN
                uniformsDirty = true
            }

        val fieldSh = cachedFieldShader(field, previous = false)
        if (fieldSh !== boundField) {
            fieldSh.setLocalMatrix(null)
            shader.setInputShader("field", fieldSh)
            boundField = fieldSh
        }
        val prevSh = if (oldField == null) fieldSh else cachedFieldShader(oldField, previous = true)
        if (prevSh !== boundOldField) {
            prevSh.setLocalMatrix(null)
            shader.setInputShader("fieldOld", prevSh)
            boundOldField = prevSh
        }
        val mix = if (oldField == null) 1f else fieldMix
        if (mix != boundMix) {
            shader.setFloatUniform("fieldMix", mix)
            boundMix = mix
        }

        val renderScale = currentStyle.renderScale
        val useScaledLayer = renderScale < 0.99f && maxOf(w, h) >= 480f && minOf(w, h) >= 240f
        val targetW = if (useScaledLayer) ((w * renderScale).toInt() and 1.inv()).coerceAtLeast(220) else w.toInt()
        val targetH = if (useScaledLayer) ((h * renderScale).toInt() and 1.inv()).coerceAtLeast(180) else h.toInt()
        val drawW = targetW.toFloat()
        val drawH = targetH.toFloat()

        if (uniformsDirty || drawW != shaderWidth || drawH != shaderHeight) {
            shader.setFloatUniform("resolution", drawW, drawH)
            shader.setFloatUniform("fieldRes", field.width.toFloat(), field.height.toFloat())
            shader.setFloatUniform("scale", ogUserScale)
            shader.setFloatUniform("turbulence", fluidTurbulence)
            shader.setFloatUniform("stretch", fluidStretch)
            shader.setFloatUniform("morph", fluidMorph)
            shader.setFloatUniform("offsetX", fluidOffsetX)
            shader.setFloatUniform("offsetY", fluidOffsetY)
            shader.setFloatUniform("contrast", fluidContrast)
            RenderStyle.setStaticPrecomputedUniforms(
                shader, drawW, drawH, fluidStretch, colorMatrix3x3, currentTransitionStyle, userGrainOpacity
            )
            if (fluidSwirl == 0f) shader.setFloatUniform("rotation", 1f, 0f)
            if (fluidFlow == 0f) shader.setFloatUniform("travel", 0f, 0f)
            shaderWidth = drawW
            shaderHeight = drawH
            boundVignette = 0f
            uniformsDirty = false
        }

        val morphedTime = noiseClock * fluidMorph
        shader.setFloatUniform("timeScaled", noiseClock)
        RenderStyle.setFramePrecomputedUniforms(shader, currentStyle, morphedTime)
        if (borderValue != boundBorder) {
            shader.setFloatUniform("border", borderValue)
            boundBorder = borderValue
        }
        if (userVignetteNorm != boundVignette) {
            shader.setFloatUniform("vignette", userVignetteNorm)
            boundVignette = userVignetteNorm
        }
        if (fluidSwirl != 0f) {
            val angle = fluidSwirl * sin(morphedTime * 0.3f)
            shader.setFloatUniform("rotation", cos(angle), sin(angle))
        }
        if (fluidFlow != 0f) {
            shader.setFloatUniform(
                "travel",
                fluidTravelX * noiseClock * fluidFlow,
                fluidTravelY * noiseClock * fluidFlow
            )
        }
        shader.setFloatUniform("clockCos", cos(morphedTime))

        if (useScaledLayer) {
            val node = shaderRenderNode ?: android.graphics.RenderNode("DiffusePreviewShaderLayer").also {
                it.setUseCompositingLayer(true, shaderUpscalePaint)
                shaderRenderNode = it
            }
            if (shaderLayerW != targetW || shaderLayerH != targetH) {
                node.setPosition(0, 0, targetW, targetH)
                shaderLayerW = targetW
                shaderLayerH = targetH
            }
            val rc = node.beginRecording(targetW, targetH)
            shaderLayerPaint.shader = shader
            rc.drawRect(0f, 0f, drawW, drawH, shaderLayerPaint)
            shaderLayerPaint.shader = null
            node.endRecording()

            canvas.save()
            canvas.scale(w / drawW, h / drawH)
            canvas.drawRenderNode(node)
            canvas.restore()
        } else {
            fieldPaint.shader = shader
            fieldPaint.colorFilter = null
            canvas.drawRect(0f, 0f, w, h, fieldPaint)
            fieldPaint.shader = null
        }
    }

    private fun drawSoftBackdrop(
        canvas: Canvas,
        w: Float,
        h: Float,
        field: Bitmap,
        oldField: Bitmap?,
        fieldMix: Float,
        borderValue: Float
    ) {
        val drift = noiseClock * 0.42f
        val zoom = 1.24f + borderValue * 0.32f
        val fw = field.width.toFloat().coerceAtLeast(1f)
        val fh = field.height.toFloat().coerceAtLeast(1f)
        fallbackMatrix.reset()
        val sx = (w / fw) * zoom
        val sy = (h / fh) * zoom
        fallbackMatrix.postScale(sx, sy)
        val extraX = fw * sx - w
        val extraY = fh * sy - h
        fallbackMatrix.postTranslate(
            -extraX * (0.5f + 0.45f * sin(drift)),
            -extraY * (0.5f + 0.45f * cos(drift * 0.78f))
        )

        fieldPaint.colorFilter = tuneFilter
        if (oldField != null && fieldMix < 0.999f) {
            val prevSh = cachedFieldShader(oldField, previous = true)
            prevSh.setLocalMatrix(fallbackMatrix)
            fieldPaint.shader = prevSh
            fieldPaint.alpha = 255
            canvas.drawRect(0f, 0f, w, h, fieldPaint)

            val newSh = cachedFieldShader(field, previous = false)
            newSh.setLocalMatrix(fallbackMatrix)
            fieldPaint.shader = newSh
            fieldPaint.alpha = (fieldMix * 255f).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, fieldPaint)
        } else {
            val newSh = cachedFieldShader(field, previous = false)
            newSh.setLocalMatrix(fallbackMatrix)
            fieldPaint.shader = newSh
            fieldPaint.alpha = 255
            canvas.drawRect(0f, 0f, w, h, fieldPaint)
        }
        fieldPaint.alpha = 255
        fieldPaint.shader = null
        fieldPaint.colorFilter = null
    }

    private fun drawCanvasFallback(canvas: Canvas, w: Float, h: Float, field: Bitmap, borderValue: Float) {
        val drift = noiseClock * 0.45f
        val zoom = 1.18f + borderValue * 0.25f
        val fw = field.width.toFloat().coerceAtLeast(1f)
        val fh = field.height.toFloat().coerceAtLeast(1f)
        fallbackMatrix.reset()
        val sx = (w / fw) * zoom
        val sy = (h / fh) * zoom
        fallbackMatrix.postScale(sx, sy)
        val extraX = fw * sx - w
        val extraY = fh * sy - h
        fallbackMatrix.postTranslate(
            -extraX * (0.5f + 0.5f * sin(drift)),
            -extraY * (0.5f + 0.5f * cos(drift * 0.8f))
        )
        val sh = cachedFieldShader(field, previous = false)
        sh.setLocalMatrix(fallbackMatrix)
        fieldPaint.shader = sh
        fieldPaint.colorFilter = tuneFilter
        canvas.drawRect(0f, 0f, w, h, fieldPaint)
        fieldPaint.shader = null
        fieldPaint.colorFilter = null
        sh.setLocalMatrix(null)

        currentStyle.drawCanvasFallbackAccent(
            canvas = canvas,
            w = w,
            h = h,
            clock = noiseClock * fluidMorph,
            pulse = borderValue * 2.5f,
            colors = PaletteHistoryStore.pinnedSnapshot?.colors ?: MusicListenerService.currentColors,
            paint = fallbackPaint,
            path = fallbackPath
        )
    }

    private fun cachedFieldShader(bitmap: Bitmap, previous: Boolean): BitmapShader {
        val cachedBmp = if (previous) oldFieldShaderBitmap else fieldShaderBitmap
        val cachedSh = if (previous) oldFieldShader else fieldShader
        if (cachedBmp === bitmap && cachedSh != null && !bitmap.isRecycled) return cachedSh

        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
        if (previous) {
            oldFieldShaderBitmap = bitmap
            oldFieldShader = shader
        } else {
            fieldShaderBitmap = bitmap
            fieldShader = shader
        }
        return shader
    }
}
