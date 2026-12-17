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
        "uniform float transitionMode;"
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
                    assertFalse("${style.name} left NOISE_LAYERS", src.contains("NOISE_LAYERS"))
                    assertFalse("${style.name} left NOISE_PERSISTENCE", src.contains("NOISE_PERSISTENCE"))
                    assertFalse("${style.name} left NOISE_FREQUENCY", src.contains("NOISE_FREQUENCY"))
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
