package com.gushypushy.diffusereborn

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/** A fixed-width strip. The selected capsule can move without measuring the settings page. */
class StyleIndicatorView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val dot = 4f * density
    private val gap = 5f * density
    private val extension = 14f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val weights = FloatArray(RenderStyle.entries.size)
    private val startWeights = FloatArray(weights.size)
    private var selectedIndex = -1
    private var accent = 0
    private val morph = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 200L
        interpolator = DecelerateInterpolator(2.2f)
        addUpdateListener {
            val t = it.animatedFraction
            for (i in weights.indices) {
                val target = if (i == selectedIndex) 1f else 0f
                weights[i] = startWeights[i] + (target - startWeights[i]) * t
            }
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val strip = weights.size * dot + weights.lastIndex * gap + extension
        setMeasuredDimension(resolveSize(kotlin.math.ceil(strip).toInt(), widthMeasureSpec),
            resolveSize(kotlin.math.ceil(dot).toInt(), heightMeasureSpec))
    }

    fun select(style: RenderStyle, color: Int, animate: Boolean) {
        if (style.ordinal == selectedIndex && accent == color) return
        accent = color
        if (selectedIndex != style.ordinal) {
            val canAnimate = animate && selectedIndex >= 0 && isLaidOut && isShown
            morph.cancel()
            selectedIndex = style.ordinal
            if (canAnimate) {
                weights.copyInto(startWeights)
                morph.start()
            } else snapToSelection()
        }
        invalidate()
    }

    fun snapToSelection() {
        morph.cancel()
        weights.fill(0f)
        if (selectedIndex >= 0) weights[selectedIndex] = 1f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val radius = dot * 0.5f
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var x = 0f
        for (i in weights.indices) {
            val length = dot + extension * weights[i]
            val left = if (rtl) width - x - length else x
            paint.color = if (i == selectedIndex) accent else 0x52FFFFFF
            canvas.drawRoundRect(left, 0f, left + length, dot, radius, radius, paint)
            x += length + gap
        }
    }

    override fun onDetachedFromWindow() {
        snapToSelection()
        super.onDetachedFromWindow()
    }
}
