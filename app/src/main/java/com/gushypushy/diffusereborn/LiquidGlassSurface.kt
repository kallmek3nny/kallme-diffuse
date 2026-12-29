package com.gushypushy.diffusereborn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.min

/**
 * Shared GPU AGSL optical Liquid Glass painter for UI containers and floating capsules.
 *
 * On Android 13+ (API 33+) draws a signed-distance-field curved glass silhouette with directional
 * specular meniscus, album-refracted edge bevels, bottom caustic bounce, and interactive touch
 * specular highlights. Falls back cleanly to multi-layer Canvas glass on Android 11–12.
 * Redraws only on layout, accent update, or active touch — zero idle battery cost.
 */
internal class LiquidGlassPainter(
    private val host: View,
    private val cornerRadiusDp: Float,
    private val glassDarkness: Float = 0.36f,
    private val rimStrength: Float = 1.0f,
    private val isPill: Boolean = false
) {
    private val density = host.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val rect = RectF()
    private var shader: android.graphics.RuntimeShader? = null
    private var shaderFailed = false
    private var touchX = 0f
    private var touchY = 0f
    private var downX = 0f
    private var downY = 0f
    private var touchScrolling = false
    private val touchSlop = android.view.ViewConfiguration.get(host.context).scaledTouchSlop.toFloat()
    private var touchAlpha = 0f
    private var touchAnimator: ValueAnimator? = null
    private var accentColor: Int = Color.rgb(175, 212, 255)
    private var lastW = 0f
    private var lastH = 0f
    private var lastBoundAccent = 0
    private var staticUniformsBound = false

    fun setAccentColor(color: Int) {
        if (accentColor == color) return
        accentColor = color
        host.invalidate()
    }

    fun onTouch(event: MotionEvent?) {
        if (event == null) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                touchX = event.x
                touchY = event.y
                touchScrolling = false
                animateTouch(1f, 120L)
            }
            MotionEvent.ACTION_MOVE -> {
                if (touchScrolling) return
                val dy = kotlin.math.abs(event.y - downY)
                if (dy > touchSlop) {
                    // Yield immediately when the user starts scrolling so giant glass cards never
                    // invalidate full-screen AGSL shaders mid-scroll.
                    touchScrolling = true
                    if (touchAlpha > 0.01f) animateTouch(0f, 160L)
                    return
                }
                touchX = event.x
                touchY = event.y
                if (touchAlpha > 0.01f) host.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchScrolling = false
                if (touchAlpha > 0.001f) animateTouch(0f, 260L)
            }
        }
    }

    fun detach() {
        touchAnimator?.cancel()
        touchAnimator = null
        shader = null
    }

    private fun animateTouch(target: Float, durationMs: Long) {
        touchAnimator?.cancel()
        touchAnimator = ValueAnimator.ofFloat(touchAlpha, target).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(2f)
            addUpdateListener {
                touchAlpha = it.animatedValue as Float
                host.invalidate()
            }
            start()
        }
    }

    fun draw(canvas: Canvas, width: Int, height: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radiusPx = if (isPill) min(w, h) * 0.5f else cornerRadiusDp * density

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canvas.isHardwareAccelerated && !shaderFailed) {
            try {
                val rs = shader ?: android.graphics.RuntimeShader(LIQUID_GLASS_SURFACE_AGSL).also {
                    shader = it
                    staticUniformsBound = false
                    lastW = 0f
                    lastH = 0f
                    lastBoundAccent = 0
                }
                if (w != lastW || h != lastH) {
                    rs.setFloatUniform("resolution", w, h)
                    rs.setFloatUniform("radius", radiusPx)
                    lastW = w
                    lastH = h
                }
                if (!staticUniformsBound) {
                    rs.setFloatUniform("glassDarkness", glassDarkness)
                    rs.setFloatUniform("rimStrength", rimStrength)
                    staticUniformsBound = true
                }
                if (accentColor != lastBoundAccent) {
                    rs.setFloatUniform(
                        "accentColor",
                        Color.red(accentColor) / 255f,
                        Color.green(accentColor) / 255f,
                        Color.blue(accentColor) / 255f,
                        1f
                    )
                    lastBoundAccent = accentColor
                }
                rs.setFloatUniform("touchAlpha", touchAlpha)
                if (touchAlpha > 0.001f) {
                    rs.setFloatUniform("touchPos", touchX, touchY)
                }

                paint.shader = rs
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
                return
            } catch (_: RuntimeException) {
                shaderFailed = true
                shader = null
                paint.shader = null
            }
        }

        drawCanvasFallback(canvas, w, h, radiusPx)
    }

    private fun drawCanvasFallback(canvas: Canvas, w: Float, h: Float, radiusPx: Float) {
        val inset = 0.75f * density
        rect.set(inset, inset, w - inset, h - inset)

        val alphaFill = (glassDarkness * 255f).toInt().coerceIn(30, 190)
        paint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.argb((alphaFill + 16).coerceAtMost(220), 22, 28, 42),
            Color.argb(alphaFill, 12, 16, 26),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        // Upper liquid meniscus sheen
        paint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.35f,
            Color.argb((54 * rimStrength).toInt().coerceIn(0, 140), 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)

        if (touchAlpha > 0.01f) {
            val glowR = min(w, h) * 0.65f
            paint.shader = RadialGradient(
                touchX, touchY, glowR.coerceAtLeast(1f),
                Color.argb((touchAlpha * 52f).toInt().coerceIn(0, 100), 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        }
        paint.shader = null

        fallbackBorderPaint.strokeWidth = 1f * density
        fallbackBorderPaint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.argb((122 * rimStrength).toInt().coerceIn(0, 220), 255, 255, 255),
            Color.argb((42 * rimStrength).toInt().coerceIn(0, 140), Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, radiusPx, radiusPx, fallbackBorderPaint)
        fallbackBorderPaint.shader = null
    }

    companion object {
        internal const val LIQUID_GLASS_SURFACE_AGSL = """
            uniform float2 resolution;
            uniform float radius;
            uniform float2 touchPos;
            uniform float touchAlpha;
            uniform float4 accentColor;
            uniform float glassDarkness;
            uniform float rimStrength;

            float sdRoundedBox(float2 p, float2 b, float r) {
                float2 q = abs(p) - b + float2(r, r);
                return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 main(float2 fragCoord) {
                float2 halfSize = resolution * 0.5;
                float2 p = fragCoord - halfSize;
                float r = min(radius, min(halfSize.x, halfSize.y));
                float d = sdRoundedBox(p, halfSize - float2(0.75, 0.75), max(r - 0.75, 1.0));

                float mask = 1.0 - smoothstep(-0.75, 0.75, d);
                if (mask <= 0.001) {
                    return half4(0.0, 0.0, 0.0, 0.0);
                }

                float2 invRes = 1.0 / max(resolution, float2(1.0, 1.0));
                float2 uv = fragCoord * invRes;

                half3 tint = half3(0.06, 0.08, 0.13);
                half baseAlpha = half(glassDarkness + 0.06 * (1.0 - uv.y));

                // Smooth curved upper meniscus light catch (fast rational curve, 0 SFU exp calls)
                float mY = 1.0 / (1.0 + uv.y * 6.5);
                float meniscus = (mY * mY) * (0.22 + 0.08 * (1.0 - abs(uv.x - 0.5) * 2.0));

                // Curved optical edge bevel + crisp specular rim with subtle prismatic split
                float edgeDist = max(-d, 0.0);
                float bevel = 1.0 / (1.0 + edgeDist * 0.52);
                float fineRim = 1.0 - smoothstep(0.0, 2.2, edgeDist);

                float2 nDir = p * inversesqrt(max(dot(p, p), 1.0));
                float topLeftLight = clamp(dot(-nDir, float2(0.55, 0.83)) * 0.5 + 0.5, 0.0, 1.0);
                float bottomBounce = clamp(dot(nDir, float2(0.45, 0.89)) * 0.5 + 0.5, 0.0, 1.0);

                half3 accent = half3(accentColor.rgb);
                half3 coolRim = mix(half3(0.86, 0.95, 1.0), accent, half(0.32));
                half3 warmBounce = mix(half3(1.0, 0.95, 0.91), accent, half(0.48));

                float rimFactor = fineRim * (0.36 + 0.64 * topLeftLight) * rimStrength;
                float bevelFactor = (bevel * bevel) * (0.16 * topLeftLight + 0.11 * bottomBounce) * rimStrength;

                // Touch-reactive radial liquid specular highlight (skipped completely when idle)
                float touchGlow = 0.0;
                if (touchAlpha > 0.001) {
                    float2 td = (fragCoord - touchPos) / max(min(resolution.x, resolution.y), 1.0);
                    float invT = 1.0 / (1.0 + dot(td, td) * 4.5);
                    touchGlow = (invT * invT) * touchAlpha * 0.30;
                }

                half3 lightColor = half3(1.0, 1.0, 1.0) * half(meniscus + touchGlow) +
                                   coolRim * half(rimFactor * 0.76 + bevelFactor * 0.60) +
                                   warmBounce * half(fineRim * bottomBounce * 0.34 * rimStrength);

                half outAlpha = clamp(
                    baseAlpha + half(meniscus * 0.45 + rimFactor * 0.58 + bevelFactor * 0.25 + touchGlow * 0.5),
                    half(0.0),
                    half(0.96)
                ) * half(mask);
                half3 outRgb = clamp(tint * baseAlpha + lightColor, half3(0.0, 0.0, 0.0), half3(1.0, 1.0, 1.0)) * half(mask);
                outRgb = min(outRgb, half3(outAlpha, outAlpha, outAlpha));
                return half4(outRgb, outAlpha);
            }
        """
    }
}

/** Floating optical Liquid Glass LinearLayout card. */
class LiquidGlassLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    internal val glassPainter = LiquidGlassPainter(
        host = this,
        cornerRadiusDp = 26f,
        glassDarkness = 0.36f,
        rimStrength = 1.05f,
        isPill = false
    )

    init {
        setWillNotDraw(false)
    }

    fun setGlassAccent(color: Int) = glassPainter.setAccentColor(color)

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        glassPainter.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDraw(canvas: Canvas) {
        glassPainter.draw(canvas, width, height)
        super.onDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        glassPainter.detach()
        super.onDetachedFromWindow()
    }
}

/** Floating optical Liquid Glass full-pill container (tab bar & peek capsule). */
class LiquidGlassCapsule @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    internal val glassPainter = LiquidGlassPainter(
        host = this,
        cornerRadiusDp = 999f,
        glassDarkness = 0.38f,
        rimStrength = 1.15f,
        isPill = true
    )

    init {
        setWillNotDraw(false)
    }

    fun setGlassAccent(color: Int) = glassPainter.setAccentColor(color)

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        glassPainter.onTouch(ev)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDraw(canvas: Canvas) {
        glassPainter.draw(canvas, width, height)
        super.onDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        glassPainter.detach()
        super.onDetachedFromWindow()
    }
}

/** Illuminated convex optical Liquid Glass pill droplet (active tab indicator). */
class LiquidGlassPillIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    internal val glassPainter = LiquidGlassPainter(
        host = this,
        cornerRadiusDp = 999f,
        glassDarkness = 0.14f,
        rimStrength = 1.45f,
        isPill = true
    )

    fun setGlassAccent(color: Int) = glassPainter.setAccentColor(color)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        glassPainter.draw(canvas, width, height)
    }

    override fun onDetachedFromWindow() {
        glassPainter.detach()
        super.onDetachedFromWindow()
    }
}
