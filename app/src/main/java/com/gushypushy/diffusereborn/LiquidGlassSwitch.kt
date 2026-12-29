package com.gushypushy.diffusereborn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.widget.Checkable
import android.widget.Switch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Custom optical Liquid Glass toggle switch with spring physics, mid-slide liquid droplet
 * elongation, touch-drag scrubbing, backlit album-tinted glass glow, and specular crescent sheen.
 */
class LiquidGlassSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Checkable {

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var checkedState = false
    private var thumbProgress = 0f       // 0f = OFF, 1f = ON
    private var pressAmount = 0f         // 0f = idle, 1f = pressed/dragging
    private var accentColor = Color.rgb(138, 224, 198)
    private var animator: ValueAnimator? = null
    private var pressAnimator: ValueAnimator? = null
    private var listener: ((LiquidGlassSwitch, Boolean) -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var dragStartProgress = 0f

    private val trackRect = RectF()
    private val trackClipPath = Path()
    private val sheenRect = RectF()
    private val thumbRect = RectF()
    private val shadowRect = RectF()
    private val arcRect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x42000000
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val specularArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbColors = IntArray(3)
    private val thumbStops = floatArrayOf(0f, 0.65f, 1f)
    private var cachedW = 0f
    private var cachedH = 0f
    private var cachedT = Float.NaN
    private var cachedPress = Float.NaN
    private var cachedAccent = 0
    private var cachedTrackFillShader: Shader? = null
    private var cachedSheenShader: Shader? = null
    private var cachedGlowShader: Shader? = null
    private var cachedTrackRimShader: Shader? = null
    private var cachedThumbShader: Shader? = null

    init {
        isClickable = true
        isFocusable = true
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        setChecked(checked, animate = isLaidOut)
    }

    fun setChecked(checked: Boolean, animate: Boolean, notifyListener: Boolean = true) {
        val changed = checkedState != checked
        checkedState = checked
        val target = if (checked) 1f else 0f
        if (animate && isAttachedToWindow) {
            animateThumbTo(target)
        } else {
            animator?.cancel()
            thumbProgress = target
            invalidate()
        }
        if (changed && notifyListener) {
            listener?.invoke(this, checked)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
        }
    }

    override fun toggle() {
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        setChecked(!checkedState, animate = true)
    }

    fun setOnCheckedChangeListener(onChange: ((LiquidGlassSwitch, Boolean) -> Unit)?) {
        listener = onChange
    }

    fun setAccentColor(color: Int) {
        if (accentColor == color) return
        accentColor = color
        if (thumbProgress > 0.01f) invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredW = (56f * density + 0.5f).toInt()
        val desiredH = (32f * density + 0.5f).toInt()
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
                dragStartProgress = thumbProgress
                animatePress(1f, 110L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (!dragging && abs(dx) > touchSlop * 0.6f && abs(dx) > abs(dy)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    animator?.cancel()
                }
                if (dragging) {
                    val travel = (width - height).coerceAtLeast(1).toFloat()
                    thumbProgress = (dragStartProgress + dx / travel).coerceIn(0f, 1f)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                animatePress(0f, 180L)
                if (dragging) {
                    val targetChecked = thumbProgress >= 0.5f
                    if (targetChecked != checkedState) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        setChecked(targetChecked, animate = true)
                    } else {
                        animateThumbTo(if (checkedState) 1f else 0f)
                    }
                    dragging = false
                } else {
                    toggle()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                animatePress(0f, 180L)
                if (dragging) {
                    dragging = false
                    animateThumbTo(if (checkedState) 1f else 0f)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun animateThumbTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(thumbProgress, target).apply {
            duration = 260L
            interpolator = OvershootInterpolator(1.25f)
            addUpdateListener {
                thumbProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun animatePress(target: Float, durationMs: Long) {
        pressAnimator?.cancel()
        pressAnimator = ValueAnimator.ofFloat(pressAmount, target).apply {
            duration = durationMs
            addUpdateListener {
                pressAmount = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val t = thumbProgress.coerceIn(0f, 1f)
        val pad = 1f * density
        trackRect.set(pad, pad, w - pad, h - pad)
        val trackR = (h - pad * 2f) * 0.5f

        val baseThumbSize = h - 7f * density
        val motionStretch = sin(t * PI).toFloat().coerceIn(0f, 1f)
        val stretchFactor = (motionStretch * 0.36f + pressAmount * 0.18f).coerceAtMost(0.42f)
        val thumbW = baseThumbSize * (1f + stretchFactor)
        val thumbH = baseThumbSize * (1f - stretchFactor * 0.06f)
        val margin = (h - baseThumbSize) * 0.5f
        val minCenterX = margin + thumbW * 0.5f
        val maxCenterX = w - margin - thumbW * 0.5f
        val thumbCx = minCenterX + (maxCenterX - minCenterX) * thumbProgress.coerceIn(-0.04f, 1.04f)
        val thumbCy = h * 0.5f
        val thumbR = thumbH * 0.5f

        sheenRect.set(trackRect.left + density, trackRect.top + density, trackRect.right - density, trackRect.top + h * 0.48f)

        val shadersDirty = w != cachedW || h != cachedH || t != cachedT || pressAmount != cachedPress || accentColor != cachedAccent
        if (shadersDirty) {
            cachedW = w
            cachedH = h
            cachedT = t
            cachedPress = pressAmount
            cachedAccent = accentColor

            val offTop = Color.argb(48, 255, 255, 255)
            val offBot = Color.argb(24, 255, 255, 255)
            val onTop = blendColor(Color.argb(165, 255, 255, 255), withAlpha(accentColor, 185), 0.52f)
            val onBot = blendColor(Color.argb(108, 230, 242, 255), withAlpha(accentColor, 145), 0.62f)
            cachedTrackFillShader = LinearGradient(
                0f, trackRect.top, 0f, trackRect.bottom,
                blendColor(offTop, onTop, t),
                blendColor(offBot, onBot, t),
                Shader.TileMode.CLAMP
            )
            cachedSheenShader = LinearGradient(
                0f, sheenRect.top, 0f, sheenRect.bottom,
                Color.argb((42 + t * 38f).toInt(), 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            cachedGlowShader = if (t > 0.02f) {
                RadialGradient(
                    thumbCx, thumbCy, h * 0.72f,
                    Color.argb((t * 105f).toInt().coerceIn(0, 120), 255, 255, 255),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            } else {
                null
            }
            cachedTrackRimShader = LinearGradient(
                0f, trackRect.top, 0f, trackRect.bottom,
                Color.argb((84 + t * 126f).toInt().coerceIn(0, 220), 255, 255, 255),
                Color.argb((30 + t * 65f).toInt().coerceIn(0, 110), 255, 255, 255),
                Shader.TileMode.CLAMP
            )
            val glassClarity = (motionStretch * 0.35f + pressAmount * 0.16f).coerceIn(0f, 0.42f)
            val coreAlpha = ((220 + t * 35f) * (1f - glassClarity * 0.55f)).toInt().coerceIn(135, 255)
            thumbColors[0] = Color.argb(coreAlpha, 255, 255, 255)
            thumbColors[1] = Color.argb((coreAlpha * 0.94f).toInt(), 236, 243, 252)
            thumbColors[2] = Color.argb((coreAlpha * 0.86f).toInt(), 210, 224, 240)
            cachedThumbShader = RadialGradient(
                thumbCx - thumbW * 0.18f,
                thumbCy - thumbH * 0.22f,
                thumbW * 0.78f,
                thumbColors,
                thumbStops,
                Shader.TileMode.CLAMP
            )
            trackClipPath.reset()
            trackClipPath.addRoundRect(trackRect, trackR, trackR, Path.Direction.CW)
        }

        // 1. Track fill: smoked translucent glass (OFF) -> backlit luminous album-tinted glass (ON)
        trackPaint.shader = cachedTrackFillShader
        canvas.drawRoundRect(trackRect, trackR, trackR, trackPaint)

        // 2. Upper curved optical meniscus reflection inside track
        trackPaint.shader = cachedSheenShader
        canvas.drawRoundRect(sheenRect, trackR, trackR, trackPaint)
        trackPaint.shader = null

        // 4. Soft backlit radial caustic pool clipped cleanly inside the rounded glass pill
        if (cachedGlowShader != null) {
            glowPaint.shader = cachedGlowShader
            canvas.save()
            canvas.clipPath(trackClipPath)
            canvas.drawCircle(thumbCx, thumbCy, h * 0.72f, glowPaint)
            canvas.restore()
            glowPaint.shader = null
        }

        // 5. Crisp directional optical track rim
        trackStrokePaint.strokeWidth = 1f * density
        trackStrokePaint.shader = cachedTrackRimShader
        canvas.drawRoundRect(trackRect, trackR, trackR, trackStrokePaint)
        trackStrokePaint.shader = null

        // 6. Soft floating contact shadow under the glass droplet
        shadowRect.set(
            thumbCx - thumbW * 0.5f,
            thumbCy - thumbH * 0.5f + 1.4f * density,
            thumbCx + thumbW * 0.5f,
            thumbCy + thumbH * 0.5f + 1.6f * density
        )
        canvas.drawRoundRect(shadowRect, thumbR, thumbR, shadowPaint)

        // 7. Optical Liquid Glass droplet body (becomes slightly more refractive/translucent mid-stretch)
        thumbRect.set(
            thumbCx - thumbW * 0.5f,
            thumbCy - thumbH * 0.5f,
            thumbCx + thumbW * 0.5f,
            thumbCy + thumbH * 0.5f
        )
        thumbPaint.shader = cachedThumbShader
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, thumbPaint)
        thumbPaint.shader = null

        // 8. Specular glass rim + top-left crescent reflection
        thumbRimPaint.strokeWidth = 1f * density
        thumbRimPaint.color = Color.argb(235, 255, 255, 255)
        canvas.drawRoundRect(thumbRect, thumbR, thumbR, thumbRimPaint)

        val inset = 3.2f * density
        arcRect.set(
            thumbRect.left + inset,
            thumbRect.top + inset,
            thumbRect.left + thumbH - inset,
            thumbRect.bottom - inset
        )
        specularArcPaint.strokeWidth = 1.5f * density
        specularArcPaint.color = Color.argb(210, 255, 255, 255)
        canvas.drawArc(arcRect, 200f, 68f, false, specularArcPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        pressAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Switch::class.java.name
        info.isCheckable = true
        info.isChecked = checkedState
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun blendColor(c1: Int, c2: Int, p: Float): Int {
        val inv = 1f - p
        val a = (Color.alpha(c1) * inv + Color.alpha(c2) * p).toInt().coerceIn(0, 255)
        val r = (Color.red(c1) * inv + Color.red(c2) * p).toInt().coerceIn(0, 255)
        val g = (Color.green(c1) * inv + Color.green(c2) * p).toInt().coerceIn(0, 255)
        val b = (Color.blue(c1) * inv + Color.blue(c2) * p).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }
}
