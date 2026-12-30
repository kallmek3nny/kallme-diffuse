package com.gushypushy.diffusereborn

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Catalog of GPU AGSL shader renderer styles for Diffuse Reborn.
 *
 * Every style declares the exact same uniform contract so switching styles live in Settings or
 * restoring a preset simply recompiles the [android.graphics.RuntimeShader] and reuses the shared
 * RGBA_F16 blurred album-art field, track crossfade, audio pulse, and color-tuning pipeline.
 */
enum class RenderStyle(
    val prefValue: String,
    val pillLabel: String,
    val subtitle: String,
    val description: String,
    val swatchStart: Int,
    val swatchEnd: Int,
    val usesAnimUniforms: Boolean,
    val renderScale: Float,
    private val shaderSource: String
) {
    OG_DIFFUSE(
        prefValue = "OG Diffuse",
        pillLabel = "OG DIFFUSE",
        subtitle = "Original FBM wash",
        description = "Faithful blurred album wash gently reshaped by animated FBM noise.",
        swatchStart = 0xFF6B8EF7.toInt(),
        swatchEnd = 0xFF9C6BF5.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.50f,
        shaderSource = OG_DIFFUSE_AGSL
    ),
    MESH_AURA(
        prefValue = "Mesh Aura",
        pillLabel = "MESH AURA",
        subtitle = "Luminous color mesh",
        description = "Orbiting chromatic light pools that melt together like backlit silk.",
        swatchStart = 0xFFFF6EA8.toInt(),
        swatchEnd = 0xFF56C6FF.toInt(),
        usesAnimUniforms = true,
        renderScale = 0.50f,
        shaderSource = SHARED_HEADER + MESH_AURA_MAIN
    ),
    LIQUID_GLASS(
        prefValue = "Liquid Glass",
        pillLabel = "LIQUID GLASS",
        subtitle = "Refractive optics",
        description = "Sculpted molten glass swells with subtle chromatic dispersion and sheen.",
        swatchStart = 0xFF7BE8FF.toInt(),
        swatchEnd = 0xFF7B8BFF.toInt(),
        usesAnimUniforms = true,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + LIQUID_GLASS_MAIN
    ),
    AURORA_SILK(
        prefValue = "Aurora Silk",
        pillLabel = "AURORA SILK",
        subtitle = "Northern curtains",
        description = "Flowing satin aurora ribbons drifting across deep OLED velvet folds.",
        swatchStart = 0xFF39E6B8.toInt(),
        swatchEnd = 0xFF7D5CFF.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.50f,
        shaderSource = SHARED_HEADER + AURORA_SILK_MAIN
    ),
    FLUTED_GLASS(
        prefValue = "Fluted Glass",
        pillLabel = "FLUTED GLASS",
        subtitle = "Reeded glass ribs",
        description = "Architectural vertical glass flutes refracting drifting album light.",
        swatchStart = 0xFFB8D4FF.toInt(),
        swatchEnd = 0xFF4F6FA8.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + FLUTED_GLASS_MAIN
    ),
    MOLTEN_MARBLE(
        prefValue = "Molten Marble",
        pillLabel = "MOLTEN MARBLE",
        subtitle = "Marbled ink folds",
        description = "Suminagashi fluid-acrylic swirls traced with luminous mineral veins.",
        swatchStart = 0xFFF2A65A.toInt(),
        swatchEnd = 0xFF9C4A7A.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + MOLTEN_MARBLE_MAIN
    ),
    PRISM_RIPPLES(
        prefValue = "Prism Ripples",
        pillLabel = "PRISM RIPPLES",
        subtitle = "Resonant waves",
        description = "Interfering concentric liquid waves glistening with prismatic crests.",
        swatchStart = 0xFF4BE2FF.toInt(),
        swatchEnd = 0xFFFF7BD5.toInt(),
        usesAnimUniforms = true,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + PRISM_RIPPLES_MAIN
    ),
    CAUSTICS(
        prefValue = "Caustics",
        pillLabel = "CAUSTICS",
        subtitle = "Sunlit water webs",
        description = "Dual-layer Voronoi underwater light webs dancing over crystal pools.",
        swatchStart = 0xFF4EF0E0.toInt(),
        swatchEnd = 0xFF3A82F6.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + CAUSTICS_MAIN
    ),
    SOLAR_ECLIPSE(
        prefValue = "Solar Eclipse",
        pillLabel = "SOLAR ECLIPSE",
        subtitle = "OLED dark corona",
        description = "Glowing album-colored corona ring and flares around a dark velvet core.",
        swatchStart = 0xFFFF8F52.toInt(),
        swatchEnd = 0xFF282040.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + SOLAR_ECLIPSE_MAIN
    ),
    SILK_CONTOURS(
        prefValue = "Silk Contours",
        pillLabel = "SILK CONTOURS",
        subtitle = "Topographic relief",
        description = "Layered elevation terraces traced by silky luminous contour filaments.",
        swatchStart = 0xFFA68BFF.toInt(),
        swatchEnd = 0xFF43C6AC.toInt(),
        usesAnimUniforms = false,
        renderScale = 0.78f,
        shaderSource = SHARED_HEADER + SILK_CONTOURS_MAIN
    );

    /**
     * Produces the final AGSL source with compile-time FBM loop bounds and noise constants baked in.
     * Always formats floats with [Locale.US] so European locales never inject decimal commas.
     */
    fun buildAgsl(noiseLayers: Int, persistence: Float, frequency: Float): String {
        val layers = noiseLayers.coerceIn(1, 5)
        val persistStr = String.format(Locale.US, "%.4f", persistence.coerceIn(0.05f, 0.95f))
        val freqStr = String.format(Locale.US, "%.4f", frequency.coerceIn(0.5f, 4.0f))
        return shaderSource
            .replace("NOISE_LAYERS_LAST", (layers - 1).toString())
            .replace("NOISE_LAYERS", layers.toString())
            .replace("NOISE_PERSISTENCE", persistStr)
            .replace("NOISE_FREQUENCY", freqStr)
    }

    /**
     * Lightweight Canvas stylization drawn over the blurred field on API < 33 devices (or if
     * hardware RuntimeShader is unavailable), so every style still has a distinct visual identity.
     */
    fun drawCanvasFallbackAccent(
        canvas: Canvas,
        w: Float,
        h: Float,
        clock: Float,
        pulse: Float,
        colors: List<Int>,
        paint: Paint,
        path: Path
    ) {
        if (this == OG_DIFFUSE) return
        val resolved = DiffuseFieldBuilder.resolveDisplayColors(colors)
        val c0 = resolved.getOrElse(0) { Color.rgb(90, 140, 240) }
        val c1 = resolved.getOrElse(1) { c0 }
        val c2 = resolved.getOrElse(2) { c1 }
        val minDim = min(w, h)
        val diag = hypot(w.toDouble(), h.toDouble()).toFloat()

        paint.reset()
        paint.isAntiAlias = true
        paint.isDither = true

        when (this) {
            MESH_AURA -> {
                val glowR = diag * (0.48f + pulse * 0.08f)
                val gx = w * (0.5f + sin(clock * 0.45f) * 0.22f)
                val gy = h * (0.42f + cos(clock * 0.35f) * 0.20f)
                paint.shader = RadialGradient(
                    gx, gy, glowR,
                    intArrayOf(withAlpha(c1, 130), withAlpha(c2, 55), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
            }
            LIQUID_GLASS -> {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = (minDim * 0.016f).coerceIn(4f, 18f)
                paint.shader = LinearGradient(
                    0f, 0f, w, h,
                    intArrayOf(Color.TRANSPARENT, Color.argb(115, 255, 255, 255), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
                for (i in 0 until 2) {
                    val y = h * (0.28f + i * 0.42f) + sin(clock * 0.5f + i) * h * 0.05f
                    path.reset()
                    path.moveTo(-w * 0.1f, y)
                    path.cubicTo(w * 0.25f, y - h * 0.10f, w * 0.72f, y + h * 0.11f, w * 1.1f, y - h * 0.03f)
                    canvas.drawPath(path, paint)
                }
            }
            AURORA_SILK -> {
                paint.color = Color.argb(95, 6, 8, 16)
                canvas.drawRect(0f, 0f, w, h, paint)
                for (i in 0 until 3) {
                    val x = w * (0.22f + i * 0.28f) + sin(clock * 0.6f + i * 1.6f) * w * 0.08f
                    val col = if (i % 2 == 0) c1 else c2
                    paint.shader = LinearGradient(
                        x - w * 0.18f, 0f, x + w * 0.18f, h * 0.3f,
                        intArrayOf(Color.TRANSPARENT, withAlpha(col, 110), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(0f, 0f, w, h, paint)
                }
            }
            FLUTED_GLASS -> {
                val ribs = 16
                val ribW = w / ribs
                for (i in 0 until ribs) {
                    val left = i * ribW
                    paint.shader = LinearGradient(
                        left, 0f, left + ribW, 0f,
                        intArrayOf(
                            Color.argb(54, 0, 0, 0),
                            Color.argb(46, 255, 255, 255),
                            Color.TRANSPARENT,
                            Color.argb(44, 0, 0, 0)
                        ),
                        floatArrayOf(0f, 0.28f, 0.68f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(left, 0f, left + ribW, h, paint)
                }
            }
            MOLTEN_MARBLE -> {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = (minDim * 0.008f).coerceIn(2f, 10f)
                paint.color = withAlpha(Color.WHITE, 64)
                for (i in 0 until 5) {
                    val y = h * (0.14f + i * 0.18f)
                    path.reset()
                    path.moveTo(-w * 0.1f, y)
                    path.cubicTo(
                        w * 0.30f, y + sin(clock * 0.6f + i) * h * 0.12f,
                        w * 0.70f, y - cos(clock * 0.5f + i) * h * 0.12f,
                        w * 1.1f, y
                    )
                    canvas.drawPath(path, paint)
                }
            }
            PRISM_RIPPLES -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (minDim * 0.007f).coerceIn(2f, 8f)
                val cx = w * (0.5f + sin(clock * 0.35f) * 0.14f)
                val cy = h * (0.5f + cos(clock * 0.28f) * 0.14f)
                for (i in 0 until 6) {
                    val r = ((i * 0.16f + (clock * 0.12f) % 0.16f) * diag).coerceAtLeast(8f)
                    paint.color = withAlpha(if (i % 2 == 0) c1 else Color.WHITE, (72 - i * 9).coerceAtLeast(16))
                    canvas.drawCircle(cx, cy, r, paint)
                }
            }
            CAUSTICS -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (minDim * 0.005f).coerceIn(1.5f, 6f)
                paint.color = withAlpha(Color.WHITE, 58)
                for (i in 0 until 7) {
                    val cx = w * ((i * 0.29f + sin(clock * 0.3f + i) * 0.08f) % 1f)
                    val cy = h * ((i * 0.19f + cos(clock * 0.25f + i) * 0.07f) % 1f)
                    canvas.drawCircle(cx, cy, minDim * (0.14f + (i % 3) * 0.05f), paint)
                }
            }
            SOLAR_ECLIPSE -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                val r = minDim * (0.28f + pulse * 0.04f)
                paint.color = Color.argb(175, 4, 4, 10)
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = RadialGradient(
                    cx, cy, r * 2.1f,
                    intArrayOf(
                        Color.argb(235, 4, 4, 10),
                        Color.argb(235, 4, 4, 10),
                        withAlpha(c1, 225),
                        withAlpha(c0, 95),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.44f, 0.50f, 0.68f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(cx, cy, r * 2.1f, paint)
            }
            SILK_CONTOURS -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = (minDim * 0.0045f).coerceIn(1.5f, 5f)
                paint.color = withAlpha(Color.WHITE, 66)
                val cx = w * 0.5f
                val cy = h * 0.5f
                for (i in 1..6) {
                    val rx = minDim * (0.10f * i)
                    val ry = rx * (1.25f + sin(clock * 0.4f + i) * 0.15f)
                    canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint)
                }
            }
            OG_DIFFUSE -> Unit
        }
        paint.shader = null
    }

    companion object {
        const val PREF_KEY = "render_mode_name"

        fun fromPreference(value: String?): RenderStyle {
            if (value.isNullOrBlank()) return OG_DIFFUSE
            val normalized = value.trim()
            if (normalized.equals("Classic (OG Diffuse)", ignoreCase = true)) {
                return OG_DIFFUSE
            }
            return entries.firstOrNull {
                it.prefValue.equals(normalized, ignoreCase = true) ||
                    it.name.equals(normalized, ignoreCase = true)
            } ?: OG_DIFFUSE
        }

        fun next(current: RenderStyle): RenderStyle {
            val all = entries
            return all[(current.ordinal + 1) % all.size]
        }

        fun previous(current: RenderStyle): RenderStyle {
            val all = entries
            return all[(current.ordinal - 1 + all.size) % all.size]
        }

        @androidx.annotation.RequiresApi(33)
        fun setStaticPrecomputedUniforms(
            shader: android.graphics.RuntimeShader,
            w: Float,
            h: Float,
            stretch: Float,
            colorMatrix3x3: FloatArray?,
            transitionStyle: TransitionStyle = TransitionStyle.CROSSFADE,
            grainStrength: Float = 0.22f
        ) {
            val minDim = min(w, h).coerceAtLeast(1f)
            val s = stretch.coerceAtLeast(0.05f)
            val vigRadius = (hypot(w.toDouble(), h.toDouble()).toFloat() / 1.2f).coerceAtLeast(1f)
            shader.setFloatUniform("halfRes", w * 0.5f, h * 0.5f)
            shader.setFloatUniform("uvScale", s / minDim, 1f / (s * minDim))
            shader.setFloatUniform("uvBias", 0.5f - 0.5f * s, 0.5f - 0.5f / s)
            shader.setFloatUniform("animA", 0f, 1f, 0f, 1f)
            shader.setFloatUniform("animB", 0f, 1f, 0f, 1f)
            shader.setFloatUniform("animC", 0f, 1f, 0f, 1f)
            shader.setFloatUniform("transitionMode", transitionStyle.shaderMode)
            shader.setFloatUniform("grain", grainStrength.coerceIn(0f, 1f))
            shader.setFloatUniform("invVigRadius", 1f / vigRadius)
            shader.setFloatUniform("vignette", 0f)
            if (colorMatrix3x3 != null && colorMatrix3x3.size >= 9) {
                shader.setFloatUniform("hasColorTune", 1f)
                shader.setFloatUniform("colorRow0", colorMatrix3x3[0], colorMatrix3x3[1], colorMatrix3x3[2])
                shader.setFloatUniform("colorRow1", colorMatrix3x3[3], colorMatrix3x3[4], colorMatrix3x3[5])
                shader.setFloatUniform("colorRow2", colorMatrix3x3[6], colorMatrix3x3[7], colorMatrix3x3[8])
            } else {
                shader.setFloatUniform("hasColorTune", 0f)
                shader.setFloatUniform("colorRow0", 1f, 0f, 0f)
                shader.setFloatUniform("colorRow1", 0f, 1f, 0f)
                shader.setFloatUniform("colorRow2", 0f, 0f, 1f)
            }
        }

        @androidx.annotation.RequiresApi(33)
        fun setFramePrecomputedUniforms(shader: android.graphics.RuntimeShader, style: RenderStyle, t: Float) {
            if (!style.usesAnimUniforms) return
            if (style == LIQUID_GLASS) {
                // Precompute normalized Blinn-Phong half-vectors H1 & H2 on CPU once per frame,
                // eliminating 4 per-pixel normalize() (18M inversesqrt/frame at 1440p) in Liquid Glass.
                val l1x = -0.42f + sin(t * 0.28f) * 0.26f
                val l1y = -0.52f + cos(t * 0.22f) * 0.22f
                val l1z = 0.74f
                val invL1 = 1f / sqrt(l1x * l1x + l1y * l1y + l1z * l1z)
                val h1x = l1x * invL1
                val h1y = l1y * invL1
                val h1z = l1z * invL1 + 1f
                val invH1 = 1f / sqrt(h1x * h1x + h1y * h1y + h1z * h1z)

                val l2x = 0.50f + cos(t * 0.19f) * 0.18f
                val l2y = 0.44f + sin(t * 0.24f) * 0.18f
                val l2z = 0.68f
                val invL2 = 1f / sqrt(l2x * l2x + l2y * l2y + l2z * l2z)
                val h2x = l2x * invL2
                val h2y = l2y * invL2
                val h2z = l2z * invL2 + 1f
                val invH2 = 1f / sqrt(h2x * h2x + h2y * h2y + h2z * h2z)

                shader.setFloatUniform("animA", h1x * invH1, h1y * invH1, h1z * invH1, 0f)
                shader.setFloatUniform("animB", h2x * invH2, h2y * invH2, h2z * invH2, 0f)
                shader.setFloatUniform("animC", sin(t * 0.18f + 1.2f), cos(t * 0.22f + 0.7f), 0f, 0f)
                return
            }
            shader.setFloatUniform("animA", sin(t * 0.31f), cos(t * 0.23f), sin(t * 0.29f), cos(t * 0.27f))
            shader.setFloatUniform("animB", sin(t * 0.25f), cos(t * 0.21f), sin(t * 0.24f), cos(t * 0.19f))
            shader.setFloatUniform("animC", sin(t * 0.18f + 1.2f), cos(t * 0.22f + 0.7f), sin(t * 0.28f), cos(t * 0.22f))
        }

        private fun withAlpha(color: Int, alpha: Int): Int {
            return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
        }
    }
}

// --- EXACT ORIGINAL OG DIFFUSE SHADER (preserved verbatim) ---
private const val OG_DIFFUSE_AGSL = """
    uniform shader field;
    uniform shader fieldOld;
    uniform float fieldMix;
    uniform float2 resolution;
    uniform float2 fieldRes;
    uniform float timeScaled;
    uniform float scale;
    uniform float border;
    uniform float turbulence;
    const float persistence = NOISE_PERSISTENCE;
    const float frequency = NOISE_FREQUENCY;
    uniform float2 rotation;
    uniform float stretch;
    uniform float2 travel;
    uniform float morph;
    uniform float clockCos;
    uniform float offsetX;
    uniform float offsetY;
    uniform float contrast;
    uniform float2 halfRes;
    uniform float2 uvScale;
    uniform float2 uvBias;
    uniform float4 animA;
    uniform float4 animB;
    uniform float4 animC;
    uniform float hasColorTune;
    uniform float3 colorRow0;
    uniform float3 colorRow1;
    uniform float3 colorRow2;
    uniform float transitionMode;
    uniform float grain;
    uniform float vignette;
    uniform float invVigRadius;

    // Exact-integer 4-corner SIMD polynomial hash + C2 quintic interpolation:
    // Adjacent cells evaluate the exact same bitwise integer coordinates for shared corners,
    // guaranteeing zero hard lattice seams or curvature creases at any timeScaled value.
    float noise(float2 st) {
        float2 i = floor(st);
        float2 f = fract(st);
        float2 ix = float2(i.x, i.x + 1.0);
        float2 iy = float2(i.y, i.y + 1.0);
        float2 px = fract(ix * 0.1031);
        float2 py = fract(iy * 0.1618034);
        float4 p = float4(px.x, px.y, px.x, px.y) + float4(py.x, py.x, py.y, py.y);
        float2 qx = ix * 0.0973;
        float2 qy = iy * 0.1319;
        float4 q = fract(float4(qx.x, qx.y, qx.x, qx.y) + float4(qy.x, qy.x, qy.y, qy.y));
        float4 r = p * (q + 33.33) + q * 19.19;
        float4 h = fract(r * (p + q + 0.5));
        half2 f16 = half2(f);
        half2 u = f16 * f16 * f16 * (f16 * (f16 * half(6.0) - half(15.0)) + half(10.0));
        half2 m = mix(half2(h.x, h.z), half2(h.y, h.w), u.x);
        return float(mix(m.x, m.y, u.y));
    }

    // Smooth C1 mirrored reflection prevents hard clamp smears at high Field Scale values.
    float2 foldFieldUv(float2 uv) {
        half2 m = half2(abs(fract(uv * 0.5 + 0.5) * 2.0 - 1.0));
        return float2(m * m * (half(3.0) - half(2.0) * m));
    }

    const float2x2 FBM_ROT_FREQ = float2x2(0.87758256, 0.47942554, -0.47942554, 0.87758256) * frequency;

    float fbm(float2 st) {
        float v = 0.0;
        float a = 0.5;
        float2 shift = st * 0.5;
        for (int i = 0; i < NOISE_LAYERS; ++i) {
            v += a * noise(st);
            if (i < NOISE_LAYERS_LAST) {
                st = FBM_ROT_FREQ * st + shift;
                a *= persistence;
            }
        }
        return v;
    }

    float computeTransitionWeight(float2 fragCoord) {
        if (transitionMode < 0.5) {
            return fieldMix;
        }
        float2 suv = fragCoord / max(resolution, float2(1.0, 1.0));
        if (transitionMode < 1.5) {
            float m = clamp(fbm(suv * 2.6 + float2(timeScaled * 0.08, -timeScaled * 0.06)) * 1.15, 0.0, 1.0);
            float edge = 0.24;
            float thresh = mix(-edge, 1.0 + edge, fieldMix);
            return smoothstep(m - edge, m + edge, thresh);
        }
        if (transitionMode < 2.5) {
            float aspect = resolution.y / max(resolution.x, 1.0);
            float2 d = (suv - float2(0.5, 0.5)) * float2(1.0, aspect);
            float maxR = length(float2(0.5, 0.5 * aspect));
            float nr = clamp(
                length(d) / max(maxR, 0.5) + (noise(suv * 4.5 + float2(timeScaled * 0.1, 0.0)) - 0.5) * 0.12,
                0.0,
                1.0
            );
            float edge = 0.18;
            float front = mix(-edge, 1.0 + edge, fieldMix);
            return 1.0 - smoothstep(front - edge, front + edge, nr);
        }
        float sweep = clamp(suv.y * 0.82 + suv.x * 0.18 + 0.08 * sin(suv.x * 6.2831853 + timeScaled * 0.6), 0.0, 1.0);
        float edge = 0.22;
        float front = mix(-edge, 1.0 + edge, fieldMix);
        return 1.0 - smoothstep(front - edge, front + edge, sweep);
    }

    half4 main(float2 fragCoord) {
        // Algebraically identical to aspect-normalized uv + stretch + travel with 0 per-pixel divisions/branches.
        float2 uv = fragCoord * uvScale + uvBias + travel;
        float t = timeScaled * morph;
        float t01 = t * 0.1;
        float2 q = float2(fbm(uv + float2(t01, clockCos)),
                          fbm(uv + float2(t01, t)));
        float2 rBase = 0.5 * uv + (2.0 * turbulence) * q;
        float2 r = float2(fbm(rBase + float2(t * 0.05, 0.0)),
                          fbm(rBase + float2(t01, 0.0)));
        r -= 0.5;
        float2 rs = rotation * (scale + border);
        float2 warped = float2(rs.x * r.x - rs.y * r.y, rs.y * r.x + rs.x * r.y) + float2(0.5 + offsetX, 0.5 + offsetY);
        float2 tc = foldFieldUv(warped) * (fieldRes - float2(1.0, 1.0)) + float2(0.5, 0.5);
        half4 col = field.eval(tc);

        if (fieldMix < 0.999) {
            half4 prev = fieldOld.eval(tc);
            col = mix(prev, col, half(computeTransitionWeight(fragCoord)));
        }

        float n = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715)) + fract(timeScaled * 7.13) * (grain * 0.618034)));
        half d = half((n - 0.5) * (1.0 / 255.0 + grain * 0.032));
        half3 outRgb = clamp((col.rgb - half(0.5)) * half(contrast) + half(0.5), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0));
        if (hasColorTune > 0.5) {
            outRgb = half3(
                dot(outRgb, half3(colorRow0)),
                dot(outRgb, half3(colorRow1)),
                dot(outRgb, half3(colorRow2))
            );
        }
        if (vignette > 0.001) {
            float2 vd = (fragCoord - halfRes) * invVigRadius;
            float vr = sqrt(max(dot(vd, vd), 0.0));
            half vigMask = half(clamp((vr - 0.4) * 1.6666667, 0.0, 1.0) * vignette);
            outRgb *= (half(1.0) - vigMask);
        }
        return half4(clamp(outRgb + half3(d, d, d), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0)), half(1.0));
    }
"""

// --- SHARED AGSL HEADER FOR ALL NEW STYLES ---
private const val SHARED_HEADER = """
    uniform shader field;
    uniform shader fieldOld;
    uniform float fieldMix;
    uniform float2 resolution;
    uniform float2 fieldRes;
    uniform float timeScaled;
    uniform float scale;
    uniform float border;
    uniform float turbulence;
    const float persistence = NOISE_PERSISTENCE;
    const float frequency = NOISE_FREQUENCY;
    uniform float2 rotation;
    uniform float stretch;
    uniform float2 travel;
    uniform float morph;
    uniform float clockCos;
    uniform float offsetX;
    uniform float offsetY;
    uniform float contrast;
    uniform float2 halfRes;
    uniform float2 uvScale;
    uniform float2 uvBias;
    uniform float4 animA;
    uniform float4 animB;
    uniform float4 animC;
    uniform float hasColorTune;
    uniform float3 colorRow0;
    uniform float3 colorRow1;
    uniform float3 colorRow2;
    uniform float transitionMode;
    uniform float grain;
    uniform float vignette;
    uniform float invVigRadius;

    // Trig-free FMA polynomial hash avoids SFU sin() stalls on mobile GPUs while keeping
    // identical smooth FBM value-noise distribution across all 9 new styles.
    float random(float2 st) {
        float3 p3 = fract(float3(st.x, st.y, st.x) * 0.1031);
        p3 += dot(p3, float3(p3.y, p3.z, p3.x) + 33.33);
        return fract((p3.x + p3.y) * p3.z);
    }

    float pow2(float x) { return x * x; }
    float pow3(float x) { return x * x * x; }
    float pow16(float x) {
        float x2 = x * x;
        float x4 = x2 * x2;
        float x8 = x4 * x4;
        return x8 * x8;
    }

    // Vectorized 4-corner SIMD polynomial hash eliminates per-corner sin() SFU stalls and runs
    // all 4 lattice corners in parallel float4 ALU lanes across all 9 new styles.
    float noise(float2 st) {
        float2 i = floor(st);
        float2 f = fract(st);
        float2 ix = float2(i.x, i.x + 1.0);
        float2 iy = float2(i.y, i.y + 1.0);
        float2 px = fract(ix * 0.1031);
        float2 py = fract(iy * 0.1618034);
        float4 p = float4(px.x, px.y, px.x, px.y) + float4(py.x, py.x, py.y, py.y);
        float2 qx = ix * 0.0973;
        float2 qy = iy * 0.1319;
        float4 q = fract(float4(qx.x, qx.y, qx.x, qx.y) + float4(qy.x, qy.x, qy.y, qy.y));
        float4 r = p * (q + 33.33) + q * 19.19;
        float4 h = fract(r * (p + q + 0.5));
        half2 f16 = half2(f);
        half2 u = f16 * f16 * f16 * (f16 * (f16 * half(6.0) - half(15.0)) + half(10.0));
        half2 m = mix(half2(h.x, h.z), half2(h.y, h.w), u.x);
        return float(mix(m.x, m.y, u.y));
    }

    float2 foldFieldUv(float2 uv) {
        half2 m = half2(abs(fract(uv * 0.5 + 0.5) * 2.0 - 1.0));
        return float2(m * m * (half(3.0) - half(2.0) * m));
    }

    const float2x2 FBM_ROT_FREQ = float2x2(0.87758256, 0.47942554, -0.47942554, 0.87758256) * frequency;

    float fbm(float2 st) {
        float v = 0.0;
        float a = 0.5;
        float2 shift = st * 0.5;
        for (int i = 0; i < NOISE_LAYERS; ++i) {
            v += a * noise(st);
            if (i < NOISE_LAYERS_LAST) {
                st = FBM_ROT_FREQ * st + shift;
                a *= persistence;
            }
        }
        return v;
    }

    float2 rotVec(float2 v) {
        if (rotation.y == 0.0) {
            return v;
        }
        return float2(rotation.x * v.x - rotation.y * v.y,
                      rotation.y * v.x + rotation.x * v.y);
    }

    float2 centeredUv(float2 fragCoord) {
        float2 p = (fragCoord - halfRes) * uvScale;
        return rotVec(p);
    }

    float computeTransitionWeight(float2 fragCoord) {
        if (transitionMode < 0.5) {
            return fieldMix;
        }
        float2 suv = fragCoord / max(resolution, float2(1.0, 1.0));
        if (transitionMode < 1.5) {
            float m = clamp(fbm(suv * 2.6 + float2(timeScaled * 0.08, -timeScaled * 0.06)) * 1.15, 0.0, 1.0);
            float edge = 0.24;
            float thresh = mix(-edge, 1.0 + edge, fieldMix);
            return smoothstep(m - edge, m + edge, thresh);
        }
        if (transitionMode < 2.5) {
            float aspect = resolution.y / max(resolution.x, 1.0);
            float2 d = (suv - float2(0.5, 0.5)) * float2(1.0, aspect);
            float maxR = length(float2(0.5, 0.5 * aspect));
            float nr = clamp(
                length(d) / max(maxR, 0.5) + (noise(suv * 4.5 + float2(timeScaled * 0.1, 0.0)) - 0.5) * 0.12,
                0.0,
                1.0
            );
            float edge = 0.18;
            float front = mix(-edge, 1.0 + edge, fieldMix);
            return 1.0 - smoothstep(front - edge, front + edge, nr);
        }
        float sweep = clamp(suv.y * 0.82 + suv.x * 0.18 + 0.08 * sin(suv.x * 6.2831853 + timeScaled * 0.6), 0.0, 1.0);
        float edge = 0.22;
        float front = mix(-edge, 1.0 + edge, fieldMix);
        return 1.0 - smoothstep(front - edge, front + edge, sweep);
    }

    half transitionWeight(float2 fragCoord) {
        if (fieldMix >= 0.999) {
            return half(1.0);
        }
        return half(computeTransitionWeight(fragCoord));
    }

    // Native FP16 (half3) color pipeline halves GPU color register pressure & doubles ALU
    // throughput on mobile Adreno/Mali/Xclipse GPUs while remaining visually identical to FP32.
    half3 sampleField(float2 uv, half txMix) {
        float2 tc = foldFieldUv(uv + float2(offsetX, offsetY)) * (fieldRes - float2(1.0, 1.0)) + float2(0.5, 0.5);
        half4 col = field.eval(tc);
        if (fieldMix < 0.999) {
            half4 prev = fieldOld.eval(tc);
            col = mix(prev, col, txMix);
        }
        return col.rgb;
    }

    half3 boostSat(half3 c, half amount) {
        half luma = dot(c, half3(0.2126, 0.7152, 0.0722));
        return clamp(mix(half3(luma, luma, luma), c, amount), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0));
    }

    half3 screenBlend(half3 base, half3 light) {
        half3 zero = half3(0.0, 0.0, 0.0);
        half3 one = half3(1.0, 1.0, 1.0);
        half3 b = clamp(base, zero, one);
        half3 l = clamp(light, zero, one);
        return one - (one - b) * (one - l);
    }

    half4 finishColor(half3 rgb, float2 fragCoord) {
        float n = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715)) + fract(timeScaled * 7.13) * (grain * 0.618034)));
        half d = half((n - 0.5) * (1.0 / 255.0 + grain * 0.032));
        half3 outRgb = clamp((rgb - half(0.5)) * half(contrast) + half(0.5), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0));
        if (hasColorTune > 0.5) {
            outRgb = half3(
                dot(outRgb, half3(colorRow0)),
                dot(outRgb, half3(colorRow1)),
                dot(outRgb, half3(colorRow2))
            );
        }
        if (vignette > 0.001) {
            float2 vd = (fragCoord - halfRes) * invVigRadius;
            float vr = sqrt(max(dot(vd, vd), 0.0));
            half vigMask = half(clamp((vr - 0.4) * 1.6666667, 0.0, 1.0) * vignette);
            outRgb *= (half(1.0) - vigMask);
        }
        return half4(clamp(outRgb + half3(d, d, d), half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0)), half(1.0));
    }
"""

// --- 2. MESH AURA: luminous orbital chromatic mesh gradient ---
private const val MESH_AURA_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 q = float2(
            fbm(p * 1.15 + travel + float2(t * 0.14, clockCos * 0.35)),
            fbm(p * 1.15 + travel + float2(-t * 0.11, t * 0.16) + float2(3.7, 1.9))
        );
        float2 wp = p + (q - 0.5) * (0.28 * turb);

        float2 a0 = float2(-0.34 + animA.x * 0.24, -0.58 + animA.y * 0.28);
        float2 a1 = float2( 0.36 + animA.w * 0.22, -0.34 + animA.z * 0.30);
        float2 a2 = float2(-0.30 + animB.y * 0.26,  0.48 + animB.x * 0.30);
        float2 a3 = float2( 0.34 + animB.z * 0.24,  0.60 + animB.w * 0.26);
        float2 a4 = float2(animC.x * 0.26, animC.y * 0.32);

        float2 qOff = (q - 0.5) * 0.12;
        half3 c0 = sampleField(float2(0.18, 0.20) + qOff, txMix);
        half3 c1 = sampleField(float2(0.82, 0.22) + qOff, txMix);
        half3 c2 = sampleField(float2(0.20, 0.80) + qOff, txMix);
        half3 c3 = sampleField(float2(0.80, 0.78) + qOff, txMix);
        half3 c4 = sampleField(float2(0.50, 0.50) + qOff * 1.3, txMix);

        float spread = clamp(1.45 + scale * 1.15 - border * 0.35, 0.9, 4.0);
        float2 d0v = wp - a0;
        float2 d1v = wp - a1;
        float2 d2v = wp - a2;
        float2 d3v = wp - a3;
        float2 d4v = wp - a4;
        float4 w0123 = exp(-float4(dot(d0v, d0v), dot(d1v, d1v), dot(d2v, d2v), dot(d3v, d3v)) * spread);
        float d4 = dot(d4v, d4v);
        float w4 = exp(-d4 * (spread * 0.88)) * (1.15 + border * 0.55);

        float invSum = 1.0 / max(w0123.x + w0123.y + w0123.z + w0123.w + w4, 0.0001);
        half3 meshCol = boostSat(
            c0 * half(w0123.x * invSum) + c1 * half(w0123.y * invSum) +
            c2 * half(w0123.z * invSum) + c3 * half(w0123.w * invSum) + c4 * half(w4 * invSum),
            half(1.25)
        );
        half3 c4Boost = boostSat(c4, half(1.30));

        half3 baseCol = boostSat(
            sampleField(p * (0.42 * (scale + border * 0.2)) + float2(0.5, 0.5) + (q - 0.5) * 0.35, txMix),
            half(1.12)
        );
        half3 col = mix(meshCol, baseCol, half(0.24));

        half aura = half(exp(-d4 * 2.2) * (0.14 + border * 0.18));
        half falloff = half(0.86 + 0.14 / (1.0 + dot(p, p) * 0.45));
        col = screenBlend(col * falloff, c4Boost * aura);
        return finishColor(col, fragCoord);
    }
"""

// --- 3. LIQUID GLASS: refractive molten glass with chromatic dispersion & sheen ---
private const val LIQUID_GLASS_MAIN = """
    float glassHeight(float2 p, float2 tOff, float t55, float t44, float turb32, float turb26) {
        float n = fbm(p * 1.35 + tOff);
        float wave = sin(p.x * 3.1 + t55 + n * turb32) *
                     cos(p.y * 2.7 - t44 + n * turb26);
        return n * 0.65 + (0.5 + 0.5 * wave) * 0.35;
    }

    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 gp = p * (0.95 + scale * 0.45) + travel;
        float2 tOff = float2(t * 0.14, clockCos * 0.30);
        float t55 = t * 0.55;
        float t44 = t * 0.44;
        float turb32 = 3.2 * turb;
        float turb26 = 2.6 * turb;
        float eps = 0.022;
        float hC = glassHeight(gp, tOff, t55, t44, turb32, turb26);
        float hR = glassHeight(gp + float2(eps, 0.0), tOff, t55, t44, turb32, turb26);
        float hU = glassHeight(gp + float2(0.0, eps), tOff, t55, t44, turb32, turb26);

        float2 grad = float2(hR - hC, hU - hC) * 45.454545;
        float3 N = normalize(float3(-grad.x * 0.38, -grad.y * 0.38, 1.0));

        float2 baseUv = p * (0.46 * (scale + border * 0.35)) + float2(0.5, 0.5) +
                        float2(animC.x, animC.y) * 0.06;
        float refractAmt = 0.22 + 0.12 * turb + border * 0.12;
        half rCh = sampleField(baseUv + N.xy * (refractAmt * 1.18), txMix).r;
        half gCh = sampleField(baseUv + N.xy * refractAmt, txMix).g;
        half bCh = sampleField(baseUv + N.xy * (refractAmt * 0.82), txMix).b;
        half3 refracted = boostSat(half3(rCh, gCh, bCh), half(1.14));

        // Normalized Blinn-Phong half-vectors precomputed once per frame on CPU (0 per-pixel normalize).
        float3 H1 = animA.xyz;
        float3 H2 = animB.xyz;

        float nh1 = max(dot(N, H1), 0.0);
        float nh1_2 = nh1 * nh1;
        float nh1_4 = nh1_2 * nh1_2;
        float nh1_8 = nh1_4 * nh1_4;
        float spec1 = (nh1_8 * nh1_8) * nh1_4 * nh1_2;
        float sheen = nh1_4 * sqrt(max(nh1, 0.0));

        float nh2 = max(dot(N, H2), 0.0);
        float nh2_2 = nh2 * nh2;
        float nh2_4 = nh2_2 * nh2_2;
        float spec2 = (nh2_4 * nh2_4) * nh2_4 * nh2_2;
        float fresnel = pow2(max(1.0 - max(N.z, 0.0), 0.0));

        half depthShade = half(clamp(0.78 + 0.26 * hC, 0.65, 1.14));
        half3 col = refracted * depthShade;
        half3 tintHi = mix(boostSat(refracted, half(1.30)), half3(1.0, 0.99, 0.98), half(0.55));
        half lightGain = half(
            spec1 * (0.48 + border * 0.32) +
            sheen * 0.10 +
            spec2 * 0.22 +
            fresnel * (0.28 + border * 0.22)
        );
        col = screenBlend(col, tintHi * lightGain);
        return finishColor(col, fragCoord);
    }
"""

// --- 4. AURORA SILK: luminous flowing satin curtains over deep velvet ---
private const val AURORA_SILK_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 ap = p * (0.90 + scale * 0.35) + travel;
        float n1 = fbm(ap * float2(1.45, 0.55) + float2(t * 0.14, -t * 0.09));
        float n2 = fbm(ap * float2(2.15, 0.85) + float2(-t * 0.10, t * 0.15) +
                       float2(n1 * 1.35 * turb, clockCos * 0.35));

        float freq = 3.2 + (1.6 - clamp(scale, 0.4, 1.6)) * 2.0;
        float w1 = sin(ap.x * freq + n1 * 4.4 * turb + t * 0.46 + ap.y * 0.85);
        float w2 = sin(ap.x * (freq * 1.55) - n2 * 3.8 * turb - t * 0.34 + ap.y * 1.35 + 1.8);
        float w3 = sin(ap.x * (freq * 0.72) + (n1 + n2) * 2.5 * turb + t * 0.26 - ap.y * 0.65 + 3.4);

        float u1 = max(0.5 + 0.5 * w1, 0.0);
        float u2 = max(0.5 + 0.5 * w2, 0.0);
        float r1 = u1 * u1 * sqrt(max(u1, 0.0));
        float r2 = u2 * u2 * u2 * (0.91 + 0.09 * u2);
        float r3 = pow2(0.5 + 0.5 * w3);
        float veil = 0.68 + 0.32 * cos(p.y * 1.35 - 0.15 + n1 * 0.8);

        half3 cBase = sampleField(float2(n1, n2) * (0.65 + border * 0.15) + float2(0.18, 0.18), txMix);
        half3 cA = boostSat(sampleField(float2(0.5 + ap.x * 0.38 + (n1 - 0.5) * 0.45, 0.32 + r1 * 0.35), txMix), half(1.28));
        half3 cB = boostSat(sampleField(float2(0.5 - ap.x * 0.34 + (n2 - 0.5) * 0.45, 0.68 - r2 * 0.35), txMix), half(1.28));

        float pulse = 1.0 + border * 0.48;
        half3 col = cBase * half(0.36);
        col = screenBlend(col, cA * half(r1 * 0.62 * veil * pulse));
        col = screenBlend(col, cB * half(r2 * 0.54 * veil * pulse));
        col = screenBlend(col, mix(cA, cB, half(0.5)) * half(r3 * 0.32 * veil));

        float rc = max(r1 * r3, 0.0);
        float crest = rc * mix(sqrt(max(rc, 0.0)), rc, 0.20) * veil;
        col = screenBlend(col, mix(cA, half3(1.0, 0.99, 0.97), half(0.35)) * half(crest * (0.34 + border * 0.25)));
        return finishColor(col, fragCoord);
    }
"""

// --- 5. FLUTED GLASS: architectural cylindrical glass ribs over drifting color ---
private const val FLUTED_GLASS_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float ribs = clamp(12.0 + (1.6 - scale) * 14.0, 9.0, 26.0);
        float phase = fract(p.x * ribs + travel.x * 0.65);
        float s = phase * 2.0 - 1.0;
        // Pure-ALU sin(pi * s) on s in [-1, 1] accurate to +/-0.001 (0 SFU sin calls).
        float s0 = s * (4.0 - 4.0 * abs(s));
        float lensSlope = s0 * (0.775 + 0.225 * abs(s0));
        float lensZ = sqrt(max(1.0 - s * s * 0.72, 0.08));

        float2 bgPos = p * (0.72 + scale * 0.25) + travel;
        float2 q = float2(
            fbm(bgPos + float2(t * 0.14, clockCos * 0.35)),
            fbm(bgPos + float2(-t * 0.11, t * 0.15) + float2(2.4, 5.1))
        );
        float2 baseUv = float2(0.5 + p.x * 0.44, 0.5 + p.y * 0.34) + (q - 0.5) * (0.48 * turb + 0.16);

        float bend = (0.068 + 0.036 * turb + border * 0.045) * lensSlope;
        float vWave = (lensZ - 0.72) * 0.045;
        half rCh = sampleField(baseUv + float2(bend * 1.16, vWave), txMix).r;
        half gCh = sampleField(baseUv + float2(bend, vWave), txMix).g;
        half bCh = sampleField(baseUv + float2(bend * 0.84, vWave), txMix).b;
        half3 refracted = boostSat(half3(rCh, gCh, bCh), half(1.12));

        float bevel = 1.0 - 0.28 * smoothstep(0.76, 0.99, abs(s));
        float sm = max(1.0 - abs(s + 0.34) * 2.35, 0.0);
        float specMask = sm * sm * sm * mix(1.0, sqrt(max(sm, 0.0)), 0.42);
        float rimMask = pow3(max(1.0 - abs(s - 0.62) * 3.20, 0.0));
        float lightMod = 0.55 + 0.45 * sin(p.y * 2.2 + q.x * 4.0 + t * 0.35);

        half3 col = refracted * half(bevel * (0.86 + 0.18 * lensZ));
        half3 hiTint = mix(refracted, half3(1.0, 0.99, 0.98), half(0.62));
        col = screenBlend(col, hiTint * half(specMask * lightMod * (0.24 + border * 0.18) + rimMask * 0.11));
        return finishColor(col, fragCoord);
    }
"""

// --- 6. MOLTEN MARBLE: suminagashi marbled ink folds with luminous veins ---
private const val MOLTEN_MARBLE_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.05);

        float2 uv = p * (0.85 + scale * 0.45) + travel;
        float2 q = float2(
            fbm(uv * 1.10 + float2(t * 0.09, clockCos * 0.42)),
            fbm(uv * 1.10 + float2(-t * 0.07, t * 0.11) + float2(4.2, 1.8))
        );
        float2 r = float2(
            fbm(uv * 0.92 + 2.25 * q * turb + float2(1.7, 9.2) + float2(t * 0.06, -t * 0.05)),
            fbm(uv * 0.92 + 2.25 * q * turb + float2(8.3, 2.8) + float2(-t * 0.05, t * 0.08))
        );
        float f = fbm(uv * 0.80 + 2.0 * r * turb + float2(t * 0.04, t * 0.04));

        float strataPhase = (f * 4.2 + (r.x - r.y) * 1.5 + border * 0.25) * 3.14159265;
        float wave = sin(strataPhase);
        float fold = 0.5 + 0.5 * wave;
        float ridge = max(1.0 - abs(wave), 0.0);
        float rg2 = ridge * ridge;
        float vein = (rg2 * rg2) * rg2 * sqrt(max(ridge, 0.0));

        float2 tc1 = (r - 0.5) * (scale + border * 0.25) + float2(0.5, 0.5);
        float2 tc2 = (q - 0.5) * (scale * 0.85) + float2(0.64, 0.38);
        half3 colA = boostSat(sampleField(tc1, txMix), half(1.12));
        half3 colB = boostSat(sampleField(tc2, txMix), half(1.18));

        half3 base = mix(colA * half(0.78), colB * half(1.06), half(fold));
        half3 veinCol = mix(boostSat(colB, half(1.35)), half3(1.0, 0.97, 0.90), half(0.45));
        half3 col = screenBlend(base, veinCol * half(vein * (0.30 + border * 0.28)));
        return finishColor(col, fragCoord);
    }
"""

// --- 7. PRISM RIPPLES: interfering concentric acoustic waves & chromatic crests ---
private const val PRISM_RIPPLES_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 q = float2(
            fbm(p * 1.2 + travel + float2(t * 0.11, clockCos * 0.30)),
            fbm(p * 1.2 + travel + float2(-t * 0.09, t * 0.13) + float2(3.1, 6.4))
        );
        float2 wp = p + (q - 0.5) * (0.14 * turb);

        float2 e1 = float2(animA.x * 0.28, animA.y * 0.44);
        float2 e2 = float2(animA.w * 0.32, animA.z * 0.42);
        float2 e3 = float2(animC.x * 0.26, animC.y * 0.36);

        float k = clamp(12.5 + (1.6 - scale) * 11.0, 9.0, 26.0);

        float2 d1 = wp - e1;
        float d1Sq = dot(d1, d1);
        float invR1 = inversesqrt(max(d1Sq, 1e-8));
        float r1 = d1Sq * invR1;
        float a1 = 1.0 / (1.0 + r1 * 1.65);
        float ph1 = r1 * k - t * 2.15;
        float w1 = sin(ph1) * a1;
        float2 g1 = (d1 * invR1) * (cos(ph1) * a1);

        float2 d2 = wp - e2;
        float d2Sq = dot(d2, d2);
        float invR2 = inversesqrt(max(d2Sq, 1e-8));
        float r2 = d2Sq * invR2;
        float a2 = 1.0 / (1.0 + r2 * 1.65);
        float ph2 = r2 * (k * 0.92) - t * 1.85 + 1.2;
        float w2 = sin(ph2) * a2;
        float2 g2 = (d2 * invR2) * (cos(ph2) * a2);

        float2 d3 = wp - e3;
        float d3Sq = dot(d3, d3);
        float invR3 = inversesqrt(max(d3Sq, 1e-8));
        float r3 = d3Sq * invR3;
        float a3 = 1.0 / (1.0 + r3 * 1.75);
        float ph3 = r3 * (k * 1.08) - t * 2.40 + 2.5;
        float w3 = sin(ph3) * a3;
        float2 g3 = (d3 * invR3) * (cos(ph3) * a3);

        float wave = clamp((w1 + w2 + w3) * 0.48, -1.0, 1.0);
        float2 grad = (g1 + g2 + g3) * (0.065 + 0.045 * turb + border * 0.055);
        float2 baseUv = float2(0.5 + p.x * 0.45, 0.5 + p.y * 0.36) + (q - 0.5) * 0.25;

        half rCh = sampleField(baseUv + grad * 1.25, txMix).r;
        half gCh = sampleField(baseUv + grad, txMix).g;
        half bCh = sampleField(baseUv + grad * 0.75, txMix).b;
        half3 refracted = boostSat(half3(rCh, gCh, bCh), half(1.18));

        float3 N = normalize(float3(-grad.x * 6.5, -grad.y * 6.5, 1.0));
        float3 L = float3(-0.3498, -0.5497, 0.7596);
        float spec = pow16(max(dot(N, L), 0.0));
        float wc = max(0.5 + 0.5 * wave, 0.0);
        float crest = wc * wc * wc * mix(sqrt(max(wc, 0.0)), wc, 0.20);

        half3 col = refracted * half(0.74 + 0.30 * (0.5 + 0.5 * wave));
        half3 glowTint = mix(boostSat(refracted, half(1.35)), half3(1.0, 0.99, 0.98), half(0.46));
        col = screenBlend(col, glowTint * half(crest * (0.28 + border * 0.32) + spec * (0.34 + border * 0.26)));
        return finishColor(col, fragCoord);
    }
"""

// --- 8. CAUSTICS: dual-layer Voronoi sunlit underwater webs ---
private const val CAUSTICS_MAIN = """
    float2 hash22(float2 p) {
        float3 p3 = fract(float3(p.x, p.y, p.x) * float3(0.1031, 0.1030, 0.0973));
        p3 += dot(p3, float3(p3.y, p3.z, p3.x) + 33.33);
        return fract((float2(p3.x, p3.x) + float2(p3.y, p3.z)) * float2(p3.z, p3.y));
    }

    // Pure-ALU sin(2*pi*phase) accurate to +/-0.001, removing 36 SFU sin() calls/pixel from Caustics.
    float2 fastSin01(float2 phase) {
        float2 u = 1.0 - fract(phase) * 2.0;
        float2 s = u * (4.0 - 4.0 * abs(u));
        return s * (0.775 + 0.225 * abs(s));
    }

    float2 voronoiCell(float2 x, float t) {
        float2 n = floor(x);
        float2 f = fract(x);
        float tCycles = t * 0.1352817;
        float md1 = 8.0;
        float md2 = 8.0;
        for (int j = 0; j < 3; ++j) {
            float fj = float(j) - 1.0;
            for (int i = 0; i < 3; ++i) {
                float fi = float(i) - 1.0;
                float2 g = float2(fi, fj);
                float2 cell = n + g;
                float2 h = hash22(cell);
                float2 o = 0.5 + 0.42 * fastSin01(h + tCycles);
                float2 r = g + o - f;
                float d = dot(r, r);
                if (d < md1) {
                    md2 = md1;
                    md1 = d;
                } else if (d < md2) {
                    md2 = d;
                }
            }
        }
        float d1 = sqrt(max(md1, 0.0));
        float d2 = sqrt(max(md2, 0.0));
        return float2(d1, d2 - d1);
    }

    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float cellScale = clamp(3.2 + (1.6 - scale) * 3.0, 2.2, 6.8);
        float2 warp = float2(
            fbm(p * 1.4 + travel + float2(t * 0.12, clockCos * 0.28)) - 0.5,
            fbm(p * 1.4 + travel + float2(4.7, -2.3) - float2(t * 0.10, t * 0.09)) - 0.5
        ) * (0.45 * turb);

        float2 v1 = voronoiCell(p * cellScale + warp + travel, t);
        float2 v2 = voronoiCell(p * (cellScale * 1.52) - warp * 0.7 + float2(2.3, -1.7) + travel * 0.7, t * 1.15);

        float e1 = max(1.0 - smoothstep(0.0, 0.44, v1.y), 0.0);
        float e2 = max(1.0 - smoothstep(0.0, 0.48, v2.y), 0.0);
        float web1 = e1 * e1 * mix(1.0, sqrt(max(e1, 0.0)), 0.62);
        float web2 = e2 * e2 * mix(sqrt(max(e2, 0.0)), e2, 0.42);
        float caustic = clamp(web1 * 0.68 + web2 * 0.52 + web1 * web2 * 0.65, 0.0, 1.4);

        float2 baseUv = float2(0.5 + p.x * 0.42, 0.5 + p.y * 0.34) +
                        float2(v1.x - 0.5, v2.x - 0.5) * (0.28 + 0.14 * turb) +
                        warp * 0.35;
        half3 poolCol = boostSat(sampleField(baseUv, txMix), half(1.16));
        half depth = half(0.68 + 0.28 * (1.0 - clamp(v1.x, 0.0, 1.0)));
        half3 lightTint = mix(boostSat(poolCol, half(1.35)), half3(1.0, 0.99, 0.96), half(0.38));
        half3 col = screenBlend(poolCol * depth, lightTint * half(caustic * (0.42 + border * 0.38)));
        return finishColor(col, fragCoord);
    }
"""

// --- 9. SOLAR ECLIPSE: moody OLED glowing corona ring & radial flares ---
private const val SOLAR_ECLIPSE_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 ep = p - float2(offsetX * 0.35, offsetY * 0.35);
        float rSq = dot(ep, ep);
        float invR = inversesqrt(max(rSq, 1e-8));
        float r = rSq * invR;
        float2 dir = ep * invR;

        float2 cCoord = dir * (1.75 + 0.75 * turb) + travel * 0.45;
        float n1 = clamp(fbm(cCoord + float2(t * 0.24, clockCos * 0.45)), 0.0, 1.2);
        float n2 = clamp(fbm(cCoord * 1.9 - float2(t * 0.18, -t * 0.21) + float2(n1 * 1.35 * turb, n1 * 0.9 * turb)), 0.0, 1.2);

        float baseR = clamp(0.24 + (1.2 - scale * 0.42) * 0.16, 0.16, 0.42) + border * 0.048;
        float warpedR = max(baseR + (n1 - 0.5) * 0.085 * turb + (n2 - 0.5) * 0.050 * turb, 0.09);
        float dr = r - warpedR;

        float drSq = dr * dr;
        float ring = (drSq < 0.032) ? exp(-drSq * 310.0) * (0.78 + 0.52 * n2) : 0.0;
        float outerDist = max(dr, 0.0);
        float flare = exp(-outerDist * max(4.4 - 1.35 * n1, 1.8)) * (0.42 + 0.72 * n2) * smoothstep(-0.045, 0.02, dr);
        float insideMask = 1.0 - smoothstep(-0.05, 0.015, dr);

        float2 radialUv = float2(0.5, 0.5) + dir * clamp(r * 0.72, 0.0, 0.46) + float2(n1 - 0.5, n2 - 0.5) * 0.22;
        half3 coronaCol = boostSat(sampleField(radialUv, txMix), half(1.34));
        half3 nebulaCol = sampleField(float2(0.5 + p.x * 0.35, 0.5 + p.y * 0.30) + float2(n1 - 0.5, n2 - 0.5) * 0.35, txMix);

        half3 col = nebulaCol * half(0.20 + 0.14 * exp(-r * 1.6));
        col = screenBlend(col, coronaCol * half(flare * (0.78 + border * 0.55)));
        half3 rimTint = mix(coronaCol, half3(1.0, 0.98, 0.95), half(0.44));
        col = screenBlend(col, rimTint * half(ring * (0.92 + border * 0.65)));

        if (insideMask > 0.005) {
            half innerGlow = half(exp(-max(-dr, 0.0) * 18.0) * 0.22);
            half3 umbraCol = nebulaCol * half(0.07) + coronaCol * innerGlow;
            col = mix(col, umbraCol, half(insideMask * 0.90));
        }
        return finishColor(col, fragCoord);
    }
"""

// --- 10. SILK CONTOURS: layered topographic elevation relief & glowing filaments ---
private const val SILK_CONTOURS_MAIN = """
    half4 main(float2 fragCoord) {
        half txMix = transitionWeight(fragCoord);
        float2 p = centeredUv(fragCoord);
        float t = timeScaled * morph;
        float turb = max(turbulence, 0.0);

        float2 uv = p * (0.85 + scale * 0.40) + travel;
        float2 q = float2(
            fbm(uv * 1.15 + float2(t * 0.10, clockCos * 0.35)),
            fbm(uv * 1.15 + float2(-t * 0.08, t * 0.12) + float2(5.2, 2.7))
        );
        float elev = fbm(uv * 0.95 + (q - 0.5) * (1.85 * turb) + float2(t * 0.06, -t * 0.05));

        float levels = clamp(6.0 + (1.6 - scale) * 4.5, 4.5, 11.0);
        float scaledE = elev * levels + border * 0.35;
        float fracE = fract(scaledE);
        float terrace = (floor(scaledE) + smoothstep(0.28, 0.72, fracE)) / levels;
        // Pure-ALU contour peak matching pow16(0.5 + 0.5*cos(2*pi*fracE)) to <0.002 (0 SFU cos calls).
        float dE = 1.0 - abs(fracE * 2.0 - 1.0);
        float dE2 = dE * dE;
        float contourLine = pow16(clamp(1.0 - dE2 * (2.4674 - dE2 * (2.0294 - 0.5620 * dE2)), 0.0, 1.0));
        float stepShade = 0.84 + 0.16 * smoothstep(0.0, 0.32, fracE);

        float2 tc = float2(0.5, 0.5) +
                    (q - 0.5) * (0.65 * (scale + border * 0.2)) +
                    float2(terrace - 0.5, 0.5 - terrace) * 0.35;
        half3 baseCol = boostSat(sampleField(tc, txMix), half(1.16));
        half elevLight = half((0.62 + 0.48 * clamp(terrace, 0.0, 1.0)) * stepShade);
        half3 col = baseCol * elevLight;

        half3 lineTint = mix(boostSat(baseCol, half(1.36)), half3(1.0, 0.99, 0.97), half(0.42));
        col = screenBlend(col, lineTint * half(contourLine * (0.34 + border * 0.32)));
        return finishColor(col, fragCoord);
    }
"""
