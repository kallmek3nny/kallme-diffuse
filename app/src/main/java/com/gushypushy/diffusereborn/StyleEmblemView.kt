package com.gushypushy.diffusereborn

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/**
 * Lightweight, display-list-cached optical micro-emblem representing each [RenderStyle] inside
 * the Liquid Glass style selector grid. Static drawing keeps GPU cost effectively zero.
 */
internal class StyleEmblemView(
    context: Context,
    private val style: RenderStyle
) : View(context) {

    private val rect = RectF()
    private val path = Path()
    private val clipPath = Path()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val motifPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var selectedState = false
    private var cachedW = 0f
    private var cachedH = 0f
    private var motifShaders: Array<Shader>? = null

    fun setActive(active: Boolean) {
        if (selectedState == active) return
        selectedState = active
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedW = w.toFloat()
        cachedH = h.toFloat()
        if (cachedW <= 0f || cachedH <= 0f) return
        val corner = cachedW * 0.30f
        rect.set(0f, 0f, cachedW, cachedH)
        clipPath.reset()
        clipPath.addRoundRect(rect, corner, corner, Path.Direction.CW)
        bgPaint.shader = LinearGradient(
            0f, 0f, cachedW, cachedH,
            withAlpha(style.swatchStart, 72),
            withAlpha(style.swatchEnd, 46),
            Shader.TileMode.CLAMP
        )
        val cx = cachedW * 0.5f
        val cy = cachedH * 0.5f
        motifShaders = when (style) {
            RenderStyle.OG_DIFFUSE -> arrayOf(
                RadialGradient(
                    cachedW * 0.34f, cachedH * 0.36f, cachedW * 0.46f,
                    withAlpha(style.swatchStart, 235), Color.TRANSPARENT, Shader.TileMode.CLAMP
                ),
                RadialGradient(
                    cachedW * 0.68f, cachedH * 0.66f, cachedW * 0.46f,
                    withAlpha(style.swatchEnd, 225), Color.TRANSPARENT, Shader.TileMode.CLAMP
                )
            )
            RenderStyle.MESH_AURA -> arrayOf(
                RadialGradient(cachedW * 0.24f, cachedH * 0.28f, cachedW * 0.44f, withAlpha(style.swatchStart, 210), Color.TRANSPARENT, Shader.TileMode.CLAMP),
                RadialGradient(cachedW * 0.76f, cachedH * 0.30f, cachedW * 0.44f, withAlpha(style.swatchEnd, 210), Color.TRANSPARENT, Shader.TileMode.CLAMP),
                RadialGradient(cachedW * 0.32f, cachedH * 0.78f, cachedW * 0.44f, withAlpha(0xFFFFD07B.toInt(), 210), Color.TRANSPARENT, Shader.TileMode.CLAMP),
                RadialGradient(cachedW * 0.74f, cachedH * 0.74f, cachedW * 0.44f, withAlpha(0xFFA28CFF.toInt(), 210), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            )
            RenderStyle.LIQUID_GLASS -> arrayOf(
                RadialGradient(
                    cx, cy, cachedW * 0.38f,
                    intArrayOf(withAlpha(Color.WHITE, 90), withAlpha(style.swatchStart, 180), withAlpha(style.swatchEnd, 40)),
                    floatArrayOf(0f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
            RenderStyle.SOLAR_ECLIPSE -> arrayOf(
                RadialGradient(
                    cx, cy, cachedW * 0.44f,
                    intArrayOf(0xFF070910.toInt(), 0xFF070910.toInt(), withAlpha(style.swatchStart, 250), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.52f, 0.66f, 1f),
                    Shader.TileMode.CLAMP
                )
            )
            else -> null
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = cachedW
        val h = cachedH
        if (w <= 0f || h <= 0f) return
        val corner = w * 0.30f

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawColor(0x660B0F1A)
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w * 0.5f
        val cy = h * 0.5f

        when (style) {
            RenderStyle.OG_DIFFUSE -> {
                val shaders = motifShaders
                if (shaders != null && shaders.size >= 2) {
                    motifPaint.style = Paint.Style.FILL
                    motifPaint.shader = shaders[0]
                    canvas.drawCircle(w * 0.34f, h * 0.36f, w * 0.46f, motifPaint)
                    motifPaint.shader = shaders[1]
                    canvas.drawCircle(w * 0.68f, h * 0.66f, w * 0.46f, motifPaint)
                    motifPaint.shader = null
                }
            }
            RenderStyle.MESH_AURA -> {
                val shaders = motifShaders
                if (shaders != null && shaders.size >= 4) {
                    motifPaint.style = Paint.Style.FILL
                    motifPaint.shader = shaders[0]
                    canvas.drawCircle(w * 0.24f, h * 0.28f, w * 0.44f, motifPaint)
                    motifPaint.shader = shaders[1]
                    canvas.drawCircle(w * 0.76f, h * 0.30f, w * 0.44f, motifPaint)
                    motifPaint.shader = shaders[2]
                    canvas.drawCircle(w * 0.32f, h * 0.78f, w * 0.44f, motifPaint)
                    motifPaint.shader = shaders[3]
                    canvas.drawCircle(w * 0.74f, h * 0.74f, w * 0.44f, motifPaint)
                    motifPaint.shader = null
                }
            }
            RenderStyle.LIQUID_GLASS -> {
                val shaders = motifShaders
                if (shaders != null && shaders.isNotEmpty()) {
                    motifPaint.style = Paint.Style.FILL
                    motifPaint.shader = shaders[0]
                    canvas.drawCircle(cx, cy, w * 0.36f, motifPaint)
                    motifPaint.shader = null
                }

                accentPaint.style = Paint.Style.STROKE
                accentPaint.strokeWidth = w * 0.08f
                accentPaint.color = 0xE6FFFFFF.toInt()
                rect.set(cx - w * 0.24f, cy - h * 0.24f, cx + w * 0.24f, cy + h * 0.24f)
                canvas.drawArc(rect, 200f, 76f, false, accentPaint)
            }
            RenderStyle.AURORA_SILK -> {
                motifPaint.style = Paint.Style.STROKE
                motifPaint.strokeWidth = w * 0.11f
                for (i in 0 until 3) {
                    val x = w * (0.26f + i * 0.24f)
                    motifPaint.color = withAlpha(if (i == 1) style.swatchStart else style.swatchEnd, if (i == 1) 235 else 175)
                    path.reset()
                    path.moveTo(x - w * 0.06f, h * 0.12f)
                    path.cubicTo(x + w * 0.12f, h * 0.38f, x - w * 0.12f, h * 0.64f, x + w * 0.05f, h * 0.88f)
                    canvas.drawPath(path, motifPaint)
                }
            }
            RenderStyle.FLUTED_GLASS -> {
                motifPaint.style = Paint.Style.STROKE
                val count = 5
                motifPaint.strokeWidth = w * 0.065f
                for (i in 0 until count) {
                    val x = w * (0.18f + i * 0.16f)
                    motifPaint.color = if (i % 2 == 0) 0xCCFFFFFF.toInt() else withAlpha(style.swatchStart, 195)
                    canvas.drawLine(x, h * 0.14f, x, h * 0.86f, motifPaint)
                }
            }
            RenderStyle.MOLTEN_MARBLE -> {
                motifPaint.style = Paint.Style.STROKE
                motifPaint.strokeWidth = w * 0.10f
                motifPaint.color = withAlpha(style.swatchStart, 225)
                path.reset()
                path.moveTo(w * 0.12f, h * 0.32f)
                path.cubicTo(w * 0.38f, h * 0.10f, w * 0.62f, h * 0.62f, w * 0.88f, h * 0.38f)
                canvas.drawPath(path, motifPaint)

                accentPaint.style = Paint.Style.STROKE
                accentPaint.strokeWidth = w * 0.07f
                accentPaint.color = 0xD8FFF3DC.toInt()
                path.reset()
                path.moveTo(w * 0.10f, h * 0.68f)
                path.cubicTo(w * 0.38f, h * 0.44f, w * 0.62f, h * 0.90f, w * 0.90f, h * 0.64f)
                canvas.drawPath(path, accentPaint)
            }
            RenderStyle.PRISM_RIPPLES -> {
                motifPaint.style = Paint.Style.STROKE
                motifPaint.strokeWidth = w * 0.06f
                motifPaint.color = withAlpha(style.swatchStart, 220)
                canvas.drawCircle(cx, cy, w * 0.34f, motifPaint)
                motifPaint.color = withAlpha(style.swatchEnd, 220)
                canvas.drawCircle(cx, cy, w * 0.21f, motifPaint)
                accentPaint.style = Paint.Style.FILL
                accentPaint.color = 0xE6FFFFFF.toInt()
                canvas.drawCircle(cx, cy, w * 0.075f, accentPaint)
            }
            RenderStyle.CAUSTICS -> {
                motifPaint.style = Paint.Style.STROKE
                motifPaint.strokeWidth = w * 0.06f
                motifPaint.color = withAlpha(style.swatchStart, 225)
                canvas.drawCircle(w * 0.38f, h * 0.38f, w * 0.25f, motifPaint)
                motifPaint.color = 0xC8FFFFFF.toInt()
                canvas.drawCircle(w * 0.64f, h * 0.58f, w * 0.24f, motifPaint)
                motifPaint.color = withAlpha(style.swatchEnd, 210)
                canvas.drawCircle(w * 0.36f, h * 0.68f, w * 0.18f, motifPaint)
            }
            RenderStyle.SOLAR_ECLIPSE -> {
                val shaders = motifShaders
                if (shaders != null && shaders.isNotEmpty()) {
                    motifPaint.style = Paint.Style.FILL
                    motifPaint.shader = shaders[0]
                    canvas.drawCircle(cx, cy, w * 0.44f, motifPaint)
                    motifPaint.shader = null
                }
            }
            RenderStyle.SILK_CONTOURS -> {
                motifPaint.style = Paint.Style.STROKE
                motifPaint.strokeWidth = w * 0.055f
                val scales = floatArrayOf(0.36f, 0.25f, 0.14f)
                for (i in scales.indices) {
                    val rx = w * scales[i]
                    val ry = rx * 0.72f
                    motifPaint.color = if (i == 0) withAlpha(style.swatchStart, 210) else if (i == 1) withAlpha(style.swatchEnd, 220) else 0xDCFFFFFF.toInt()
                    canvas.save()
                    canvas.rotate(-22f, cx, cy)
                    rect.set(cx - rx, cy - ry, cx + rx, cy + ry)
                    canvas.drawOval(rect, motifPaint)
                    canvas.restore()
                }
            }
        }

        canvas.restore()

        val inset = w * 0.03f
        rect.set(inset, inset, w - inset, h - inset)
        borderPaint.strokeWidth = (w * 0.045f).coerceAtLeast(1.2f)
        borderPaint.color = if (selectedState) 0xCCFFFFFF.toInt() else 0x45FFFFFF
        canvas.drawRoundRect(rect, corner, corner, borderPaint)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
