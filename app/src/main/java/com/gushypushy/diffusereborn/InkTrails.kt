package com.gushypushy.diffusereborn

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import kotlin.math.sin
import kotlin.math.sqrt

internal class InkTrails {
    private companion object {
        const val CAPACITY = 96
        const val LIFETIME_MS = 1550L
        const val VERTICES_PER_POINT = 5
        const val INDICES_PER_SEGMENT = (VERTICES_PER_POINT - 1) * 6
    }

    private class Point {
        var x = 0f
        var y = 0f
        var normalX = 0f
        var normalY = 0f
        var time = 0L
        var stroke = 0
        var phase = 0f
        var color = 0
    }

    private val points = Array(CAPACITY) { Point() }
    private val positions = FloatArray(CAPACITY * VERTICES_PER_POINT * 2)
    private val colors = IntArray(CAPACITY * VERTICES_PER_POINT)
    private val indices = ShortArray((CAPACITY - 1) * INDICES_PER_SEGMENT)
    private val paint = Paint()
    private var head = 0
    private var size = 0
    private var stroke = 0
    private var strokeColor = 0
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var spacing = 0f
    private var remaining = 0f
    private var phase = 0f
    private var started = false

    fun begin(x: Float, y: Float, shortSide: Int, color: Int) {
        stroke++
        strokeColor = color and 0x00ffffff
        startX = x
        startY = y
        lastX = x
        lastY = y
        spacing = (shortSide * 0.012f).coerceIn(6f, 24f)
        remaining = spacing
        phase = 0f
        started = false
    }

    fun move(x: Float, y: Float, eventTime: Long) {
        val dx = x - lastX
        val dy = y - lastY
        val length = sqrt(dx * dx + dy * dy)
        if (length > 0f) {
            val ux = dx / length
            val uy = dy / length
            var distance = remaining
            if (distance <= length && !started) {
                addPoint(startX, startY, -uy, ux, eventTime)
                started = true
            }
            while (distance <= length) {
                addPoint(lastX + ux * distance, lastY + uy * distance, -uy, ux, eventTime)
                distance += spacing
            }
            remaining = distance - length
        }
        lastX = x
        lastY = y
    }

    private fun addPoint(x: Float, y: Float, nx: Float, ny: Float, time: Long) {
        val point = points[head]
        point.x = x
        point.y = y
        point.normalX = nx
        point.normalY = ny
        point.time = time
        point.stroke = stroke
        point.phase = phase
        point.color = strokeColor
        phase = (phase + 0.24f) % (2f * Math.PI.toFloat())
        head = (head + 1) % CAPACITY
        size = (size + 1).coerceAtMost(CAPACITY)
    }

    fun clear() {
        size = 0
    }

    fun draw(canvas: Canvas, shortSide: Float): Boolean {
        if (size == 0) return false
        val now = SystemClock.uptimeMillis()
        var first = (head - size + CAPACITY) % CAPACITY
        while (size > 0 && now - points[first].time >= LIFETIME_MS) {
            first = (first + 1) % CAPACITY
            size--
        }
        if (size < 2) return size > 0

        var indexCount = 0
        for (row in 0 until size) {
            val point = points[(first + row) % CAPACITY]
            val connectsBack = row > 0 && points[(first + row - 1) % CAPACITY].stroke == point.stroke
            val connectsAhead = row + 1 < size && points[(first + row + 1) % CAPACITY].stroke == point.stroke
            val age = ((now - point.time).toFloat() / LIFETIME_MS).coerceIn(0f, 1f)
            val fade = 1f - age
            val curl = shortSide * age * (0.019f * sin(point.phase + age * 4f) + 0.01f)
            val x = point.x + point.normalX * curl
            val y = point.y + point.normalY * curl - shortSide * age * 0.028f
            val width = shortSide * (0.018f + age * 0.026f)
            val alpha = (122f * fade * fade * if (connectsBack && connectsAhead) 1f else 0.28f).toInt()
            val base = row * VERTICES_PER_POINT
            for (column in 0 until VERTICES_PER_POINT) {
                val offset = (column - 2) * width * 0.5f
                val vertex = base + column
                positions[vertex * 2] = x + point.normalX * offset
                positions[vertex * 2 + 1] = y + point.normalY * offset
                val vertexAlpha = when (column) {
                    2 -> alpha
                    1, 3 -> alpha * 3 / 5
                    else -> 0
                }
                colors[vertex] = point.color or (vertexAlpha shl 24)
            }
            if (connectsBack) {
                for (column in 0 until VERTICES_PER_POINT - 1) {
                    val lower = base + column
                    val upper = lower - VERTICES_PER_POINT
                    indices[indexCount++] = upper.toShort()
                    indices[indexCount++] = (upper + 1).toShort()
                    indices[indexCount++] = lower.toShort()
                    indices[indexCount++] = (upper + 1).toShort()
                    indices[indexCount++] = (lower + 1).toShort()
                    indices[indexCount++] = lower.toShort()
                }
            }
        }
        if (indexCount > 0) {
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, size * VERTICES_PER_POINT * 2,
                positions, 0, null, 0, colors, 0, indices, 0, indexCount, paint
            )
        }
        return true
    }
}
