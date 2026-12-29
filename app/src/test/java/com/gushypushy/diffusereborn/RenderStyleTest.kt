package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RenderStyleTest {

    private val requiredUniforms = listOf(
        "uniform shader field;",
        "uniform shader fieldOld;",
        "uniform float fieldMix;",
        "uniform float2 resolution;",
        "uniform float2 fieldRes;",
        "uniform float timeScaled;",
        "uniform float scale;",
        "uniform float border;",
        "uniform float turbulence;",
        "uniform float2 rotation;",
        "uniform float stretch;",
        "uniform float2 travel;",
        "uniform float morph;",
        "uniform float clockCos;",
        "uniform float offsetX;",
        "uniform float offsetY;",
        "uniform float contrast;",
        "uniform float2 halfRes;",
        "uniform float2 uvScale;",
        "uniform float2 uvBias;",
        "uniform float4 animA;",
        "uniform float4 animB;",
        "uniform float4 animC;",
        "uniform float hasColorTune;",
        "uniform float3 colorRow0;",
        "uniform float3 colorRow1;",
        "uniform float3 colorRow2;",
        "uniform float transitionMode;",
        "uniform float grain;",
        "uniform float vignette;",
        "uniform float invVigRadius;"
    )

    private val forbiddenTokens = listOf(
        Regex("\\bvec[234]\\b"),
        Regex("\\bmat[234]\\b"),
        Regex("\\bsampler2D\\b"),
        Regex("\\btexture2D\\b"),
        Regex("\\btexture\\s*\\("),
        Regex("\\bdFd[xy]\\b"),
        Regex("\\bfwidth\\b"),
        Regex("\\bgl_FragCoord\\b"),
        Regex("\\btanh\\b"),
        Regex("\\bsinh\\b"),
        Regex("\\bcosh\\b"),
        Regex("\\bround\\s*\\("),
        Regex("\\bdiscard\\b")
    )

    @Test
    fun catalogMetadataIsUniqueAndComplete() {
        val styles = RenderStyle.entries
        assertEquals(10, styles.size)
        assertEquals(styles.size, styles.map { it.prefValue }.toSet().size)
        assertEquals(styles.size, styles.map { it.pillLabel }.toSet().size)
        for (style in styles) {
            assertTrue("${style.name} subtitle blank", style.subtitle.isNotBlank())
            assertTrue("${style.name} description blank", style.description.isNotBlank())
            assertEquals(style, RenderStyle.fromPreference(style.prefValue))
            assertEquals(style, RenderStyle.fromPreference(style.prefValue.lowercase(Locale.US)))
        }
    }

    @Test
    fun preferenceResolutionHandlesLegacyAndUnknownValues() {
        assertEquals(RenderStyle.OG_DIFFUSE, RenderStyle.fromPreference(null))
        assertEquals(RenderStyle.OG_DIFFUSE, RenderStyle.fromPreference(""))
        assertEquals(RenderStyle.OG_DIFFUSE, RenderStyle.fromPreference("Classic (OG Diffuse)"))
        assertEquals(RenderStyle.OG_DIFFUSE, RenderStyle.fromPreference("Liquid (Reborn)"))
        assertEquals(RenderStyle.OG_DIFFUSE, RenderStyle.fromPreference("Nonexistent Mode"))

        var cur = RenderStyle.entries.first()
        repeat(RenderStyle.entries.size) {
            cur = RenderStyle.next(cur)
        }
        assertEquals(RenderStyle.entries.first(), cur)
        repeat(RenderStyle.entries.size) {
            cur = RenderStyle.previous(cur)
        }
        assertEquals(RenderStyle.entries.first(), cur)
    }

    @Test
    fun everyShaderPassesAgslContractAndSyntaxChecks() {
        val originalLocale = Locale.getDefault()
        try {
            // Ensure float formatting never leaks decimal commas under European locales.
            Locale.setDefault(Locale.FRANCE)
            for (style in RenderStyle.entries) {
                for (layers in 1..5) {
                    val src = style.buildAgsl(layers, 0.5f, 1.3f)
                    assertFalse("${style.name} left NOISE_LAYERS_LAST", src.contains("NOISE_LAYERS_LAST"))
                    assertFalse("${style.name} left NOISE_LAYERS", src.contains("NOISE_LAYERS"))
                    assertFalse("${style.name} left NOISE_PERSISTENCE", src.contains("NOISE_PERSISTENCE"))
                    assertFalse("${style.name} left NOISE_FREQUENCY", src.contains("NOISE_FREQUENCY"))
                    assertFalse("${style.name} should avoid SFU pow() calls", Regex("\\bpow\\s*\\(").containsMatchIn(src))
                    assertTrue("${style.name} missing persistence decimal dot", src.contains("const float persistence = 0.5000;"))
                    assertTrue("${style.name} missing frequency decimal dot", src.contains("const float frequency = 1.3000;"))
                    assertTrue("${style.name} missing main entry", src.contains("half4 main(float2 fragCoord)"))

                    for (uniformDecl in requiredUniforms) {
                        assertTrue("${style.name} missing $uniformDecl", src.contains(uniformDecl))
                    }
                    for (forbidden in forbiddenTokens) {
                        assertFalse(
                            "${style.name} contains forbidden token ${forbidden.pattern}",
                            forbidden.containsMatchIn(src)
                        )
                    }
                    assertBalancedDelimiters(style.name, src)
                    assertConstantForLoops(style.name, src)
                    assertGuardedPowAndSqrt(style.name, src)
                }
            }
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun liquidGlassSurfaceShaderPassesAgslChecks() {
        val src = LiquidGlassPainter.LIQUID_GLASS_SURFACE_AGSL
        val expectedUniforms = listOf(
            "uniform float2 resolution;",
            "uniform float radius;",
            "uniform float2 touchPos;",
            "uniform float touchAlpha;",
            "uniform float4 accentColor;",
            "uniform float glassDarkness;",
            "uniform float rimStrength;"
        )
        assertTrue("Liquid glass shader missing main", src.contains("half4 main(float2 fragCoord)"))
        for (u in expectedUniforms) {
            assertTrue("Liquid glass shader missing $u", src.contains(u))
        }
        for (forbidden in forbiddenTokens) {
            assertFalse(
                "Liquid glass shader contains forbidden token ${forbidden.pattern}",
                forbidden.containsMatchIn(src)
            )
        }
        assertBalancedDelimiters("LIQUID_GLASS_SURFACE", src)
        assertGuardedPowAndSqrt("LIQUID_GLASS_SURFACE", src)
    }

    @Test
    fun transitionStyleResolutionCoversAllModes() {
        assertEquals(4, TransitionStyle.entries.size)
        for (style in TransitionStyle.entries) {
            assertEquals(style, TransitionStyle.fromPreference(style.prefValue))
            assertEquals(style, TransitionStyle.fromPreference(style.shortLabel))
        }
        assertEquals(TransitionStyle.CROSSFADE, TransitionStyle.fromPreference(null))
        assertEquals(TransitionStyle.CROSSFADE, TransitionStyle.fromPreference("unknown"))
    }

    @Test
    fun noiseAndFoldUvAreContinuousAcrossCellAndEdgeBoundaries() {
        fun fract(v: Float): Float = v - kotlin.math.floor(v)
        fun evalNoise(sx: Float, sy: Float): Float {
            val ix = kotlin.math.floor(sx)
            val iy = kotlin.math.floor(sy)
            val fx = sx - ix
            val fy = sy - iy
            fun hashCorner(x: Float, y: Float): Float {
                val p = fract(x * 0.1031f) + fract(y * 0.1618034f)
                val q = fract(x * 0.0973f + y * 0.1319f)
                val r = p * (q + 33.33f) + q * 19.19f
                return fract(r * (p + q + 0.5f))
            }
            val a = hashCorner(ix, iy)
            val b = hashCorner(ix + 1f, iy)
            val c = hashCorner(ix, iy + 1f)
            val d = hashCorner(ix + 1f, iy + 1f)
            val ux = fx * fx * fx * (fx * (fx * 6f - 15f) + 10f)
            val uy = fy * fy * fy * (fy * (fy * 6f - 15f) + 10f)
            val m0 = a + (b - a) * ux
            val m1 = c + (d - c) * ux
            return m0 + (m1 - m0) * uy
        }
        fun foldUv(v: Float): Float {
            val m = kotlin.math.abs(fract(v * 0.5f + 0.5f) * 2f - 1f)
            return m * m * (3f - 2f * m)
        }

        val eps = 0.0005f
        for (k in intArrayOf(-500, -17, -1, 0, 1, 13, 128, 2500, 9999)) {
            val left = evalNoise(k - eps, 7.37f)
            val right = evalNoise(k + eps, 7.37f)
            assertTrue("X seam jump at $k: |$left - $right|", kotlin.math.abs(left - right) < 0.002f)

            val below = evalNoise(3.61f, k - eps)
            val above = evalNoise(3.61f, k + eps)
            assertTrue("Y seam jump at $k: |$below - $above|", kotlin.math.abs(below - above) < 0.002f)
        }
        for (edge in floatArrayOf(-1f, 0f, 1f, 2f)) {
            val a = foldUv(edge - eps)
            val b = foldUv(edge + eps)
            assertTrue("Fold UV seam at $edge: |$a - $b|", kotlin.math.abs(a - b) < 0.001f)
            assertTrue("Fold UV out of [0,1]", a in 0f..1f && b in 0f..1f)
        }
    }

    @Test
    fun zeroPowAndFastSinShaderApproximationsMatchExactCurves() {
        fun fract(v: Double): Double = v - kotlin.math.floor(v)
        fun fastSin01(phase: Double): Double {
            val u = 1.0 - fract(phase) * 2.0
            val s = u * (4.0 - 4.0 * kotlin.math.abs(u))
            return s * (0.775 + 0.225 * kotlin.math.abs(s))
        }
        for (k in 0..360) {
            val phase = k / 360.0
            val exact = kotlin.math.sin(2.0 * Math.PI * phase)
            val approx = fastSin01(phase)
            assertTrue(
                "fastSin01 drift at $phase: exact=$exact approx=$approx",
                kotlin.math.abs(exact - approx) < 0.0015
            )
        }
        for (k in 0..100) {
            val x = k / 100.0
            val sx = kotlin.math.sqrt(x)
            val x2 = x * x
            val x3 = x2 * x
            assertTrue("x^2.3 drift at $x", kotlin.math.abs(Math.pow(x, 2.3) - x2 * (1.0 + (sx - 1.0) * 0.62)) < 0.004)
            assertTrue("x^2.7 drift at $x", kotlin.math.abs(Math.pow(x, 2.7) - x2 * (sx + (x - sx) * 0.42)) < 0.004)
            assertTrue("x^3.1 drift at $x", kotlin.math.abs(Math.pow(x, 3.1) - x3 * (0.91 + 0.09 * x)) < 0.004)
            assertTrue("x^3.2 drift at $x", kotlin.math.abs(Math.pow(x, 3.2) - x3 * (1.0 + (sx - 1.0) * 0.42)) < 0.004)
            assertTrue("x^3.6 drift at $x", kotlin.math.abs(Math.pow(x, 3.6) - x3 * (sx + (x - sx) * 0.20)) < 0.004)
            assertTrue("x^1.6 drift at $x", kotlin.math.abs(Math.pow(x, 1.6) - x * (sx + (x - sx) * 0.20)) < 0.005)
            // Verify Silk Contours zero-cos peak matches pow16(0.5 + 0.5*cos(2*pi*x)) within <0.003.
            val dE = 1.0 - kotlin.math.abs(x * 2.0 - 1.0)
            val dE2 = dE * dE
            val approxWave = (1.0 - dE2 * (2.4674 - dE2 * (2.0294 - 0.5620 * dE2))).coerceIn(0.0, 1.0)
            val exactContour = Math.pow(0.5 + 0.5 * kotlin.math.cos(2.0 * Math.PI * x), 16.0)
            val approxContour = Math.pow(approxWave, 16.0)
            assertTrue(
                "Silk Contours peak drift at $x: exact=$exactContour approx=$approxContour",
                kotlin.math.abs(exactContour - approxContour) < 0.001
            )
        }
    }

    private fun assertBalancedDelimiters(name: String, src: String) {
        var braces = 0
        var parens = 0
        var brackets = 0
        for (ch in src) {
            when (ch) {
                '{' -> braces++
                '}' -> braces--
                '(' -> parens++
                ')' -> parens--
                '[' -> brackets++
                ']' -> brackets--
            }
            assertTrue("$name unbalanced closing brace", braces >= 0)
            assertTrue("$name unbalanced closing paren", parens >= 0)
            assertTrue("$name unbalanced closing bracket", brackets >= 0)
        }
        assertEquals("$name brace count mismatch", 0, braces)
        assertEquals("$name paren count mismatch", 0, parens)
        assertEquals("$name bracket count mismatch", 0, brackets)
    }

    private fun assertConstantForLoops(name: String, src: String) {
        val loopRegex = Regex("for\\s*\\(([^)]*)\\)")
        val validLoop = Regex("^int\\s+[a-zA-Z_]\\w*\\s*=\\s*0;\\s*[a-zA-Z_]\\w*\\s*<\\s*\\d+;\\s*\\+\\+[a-zA-Z_]\\w*$")
        val matches = loopRegex.findAll(src).toList()
        assertTrue("$name expected at least one FBM loop", matches.isNotEmpty())
        for (m in matches) {
            val header = m.groupValues[1].trim()
            assertTrue("$name non-constant or unexpected for-loop header: $header", validLoop.matches(header))
        }
    }

    private fun assertGuardedPowAndSqrt(name: String, src: String) {
        val powRegex = Regex("\\bpow\\s*\\(\\s*([^,]+),")
        for (m in powRegex.findAll(src)) {
            val base = m.groupValues[1].trim()
            assertTrue("$name pow() base should be guarded with max(): $base", base.startsWith("max("))
        }
        val sqrtRegex = Regex("\\bsqrt\\s*\\(\\s*([^)]+)\\)")
        for (m in sqrtRegex.findAll(src)) {
            val arg = m.groupValues[1].trim()
            assertTrue("$name sqrt() argument should be guarded with max(): $arg", arg.startsWith("max("))
        }
    }
}
