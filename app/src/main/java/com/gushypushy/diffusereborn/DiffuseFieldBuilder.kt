package com.gushypushy.diffusereborn

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shared thread-safe builders for the soft RGBA_F16 color field and color-tuning filter used by
 * both [DiffuseWallpaperService] and [DiffusePreviewView].
 */
internal object DiffuseFieldBuilder {

    // Single process-wide LITTLE-core daemon executor shared across Wallpaper, Settings Preview,
    // and Desk Stand so album-art Kawase blur passes never wake performance cores or duplicate work.
    val fieldExecutor: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runnable.run()
            }, "diffuse-field-worker").apply { isDaemon = true }
        }

    private val sharedCacheLock = Any()
    private var sharedKeyA: Any? = null
    private var sharedPxA: Int = 0
    private var sharedBmpA: Bitmap? = null
    private var sharedKeyB: Any? = null
    private var sharedPxB: Int = 0
    private var sharedBmpB: Bitmap? = null

    // These five bitmaps never leave the software blur pass. Keep at most one set (234 KiB)
    // between covers; the published field always owns a separate buffer for crossfades.
    private class BlurScratch {
        val input = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val levels = Array(4) { i ->
            val size = 16 shl i
            Bitmap.createBitmap(size, size, Bitmap.Config.RGBA_F16)
        }
        val matrix = Matrix()
        val bounds = RectF()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    }

    private var spareScratch: BlurScratch? = null
    private var trimGeneration = 0

    /**
     * Returns an immutable cached RGBA_F16 Kawase field for `(key, fieldPx)` if already built by
     * another consumer (e.g. wallpaper + preview + Desk Stand), otherwise builds and caches it.
     * Callers MUST NOT call `recycle()` on the returned shared bitmap; bounded 2-slot eviction +
     * Android's NativeAllocationRegistry reclaim superseded 512 KB fields automatically.
     */
    fun getOrBuildSharedField(
        key: Any,
        art: Bitmap?,
        fallbackColors: List<Int>,
        fieldPx: Int
    ): Bitmap? {
        synchronized(sharedCacheLock) {
            if (sharedKeyA == key && sharedPxA == fieldPx && sharedBmpA?.isRecycled == false) {
                return sharedBmpA
            }
            if (sharedKeyB == key && sharedPxB == fieldPx && sharedBmpB?.isRecycled == false) {
                return sharedBmpB
            }
        }
        val built = if (art != null && !art.isRecycled) {
            buildField(art, fieldPx)
        } else {
            buildIdleField(fallbackColors, fieldPx)
        } ?: return null
        synchronized(sharedCacheLock) {
            sharedKeyB = sharedKeyA
            sharedPxB = sharedPxA
            sharedBmpB = sharedBmpA
            sharedKeyA = key
            sharedPxA = fieldPx
            sharedBmpA = built
        }
        return built
    }

    /** Let Android reclaim scratch storage and the previous field. Other views may still draw it. */
    fun trimCache() {
        synchronized(sharedCacheLock) {
            trimGeneration++
            spareScratch = null
            sharedKeyB = null
            sharedPxB = 0
            sharedBmpB = null
        }
    }

    // Used only before any real album palette has been extracted (when MusicListenerService still
    // holds its initial all-LTGRAY placeholder), so browsing styles before playing music looks rich.
    private val DEFAULT_AMBIENT_PALETTE = listOf(
        Color.rgb(36, 72, 152),
        Color.rgb(72, 168, 232),
        Color.rgb(128, 76, 206),
        Color.rgb(224, 106, 148),
        Color.rgb(52, 196, 184)
    )

    fun resolveDisplayColors(colors: List<Int>): List<Int> {
        if (colors.isEmpty()) return DEFAULT_AMBIENT_PALETTE
        // As soon as two swatches differ this cannot be the initial flat gray placeholder.
        val first = colors[0]
        for (i in 1 until colors.size) if (colors[i] != first) return colors
        val hsv = FloatArray(3)
        Color.colorToHSV(first, hsv)
        return if (hsv[1] < 0.04f) DEFAULT_AMBIENT_PALETTE else colors
    }

    /**
     * Derives a refined, luminous pastel accent from the current album palette suitable for
     * subtle optical glass edge highlights and status indicators without ever clashing.
     */
    fun accentHighlightColor(colors: List<Int>): Int {
        val primary = resolveDisplayColors(colors).firstOrNull() ?: Color.rgb(131, 230, 178)
        val hsv = FloatArray(3)
        Color.colorToHSV(primary, hsv)
        hsv[1] = hsv[1].coerceIn(0.32f, 0.68f)
        hsv[2] = hsv[2].coerceAtLeast(0.84f).coerceAtMost(0.98f)
        return Color.HSVToColor(255, hsv)
    }

    /**
     * Builds the soft, Kawase-blurred RGBA_F16 album-art color field that all AGSL styles warp.
     * Safe to invoke from a background worker thread.
     */
    fun buildField(art: Bitmap, fieldPx: Int): Bitmap? {
        if (art.isRecycled || fieldPx <= 0) return null
        val generation: Int
        val scratch = synchronized(sharedCacheLock) {
            generation = trimGeneration
            spareScratch.also { spareScratch = null }
        } ?: BlurScratch()
        return try {
            val paint = scratch.paint
            val matrix = scratch.matrix
            val rect = scratch.bounds
            rect.set(0f, 0f, 128f, 128f)
            var cur = scratch.input
            // Transparent covers must never inherit pixels from the previous song.
            cur.eraseColor(Color.TRANSPARENT)
            Canvas(cur).drawBitmap(art, null, rect, paint)
            while (cur.width > 8) {
                val size = cur.width / 2
                val next = Bitmap.createScaledBitmap(cur, size, size, true)
                if (cur !== scratch.input) cur.recycle()
                cur = next
            }

            val levels = if (fieldPx > 128) 4 else 3
            for (i in 0 until levels) {
                val next = scratch.levels[i]
                next.eraseColor(Color.TRANSPARENT)
                kawaseUpPass(cur, next, paint, matrix, rect)
                if (i == 0) cur.recycle() // final private 8×8 downsample
                cur = next
            }
            val result = Bitmap.createBitmap(fieldPx, fieldPx, Bitmap.Config.RGBA_F16)
            kawaseUpPass(cur, result, paint, matrix, rect)
            applyFieldLift(result, rect, paint)
            synchronized(sharedCacheLock) {
                if (generation == trimGeneration && spareScratch == null) spareScratch = scratch
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Builds a smooth organic multi-lobe RGBA_F16 palette field when no album art is available.
     */
    fun buildIdleField(rawColors: List<Int>, fieldPx: Int): Bitmap? {
        if (fieldPx <= 0) return null
        val resolved = resolveDisplayColors(rawColors)
        val palette = List(4) { index -> resolved.getOrElse(index) { Color.DKGRAY } }
        val bitmap = try {
            Bitmap.createBitmap(fieldPx, fieldPx, Bitmap.Config.RGBA_F16)
        } catch (_: Exception) {
            return null
        }

        val fieldCanvas = Canvas(bitmap)
        val paint = Paint().apply {
            isAntiAlias = true
            isFilterBitmap = true
            isDither = true
        }

        fieldCanvas.drawColor(softenShade(palette[0], 0.44f))

        val centers = arrayOf(
            floatArrayOf(0.20f, 0.20f),
            floatArrayOf(0.80f, 0.29f),
            floatArrayOf(0.25f, 0.78f),
            floatArrayOf(0.82f, 0.82f),
            floatArrayOf(0.52f, 0.52f)
        )
        val shades = intArrayOf(
            softenShade(palette[0], 0.98f),
            softenShade(palette[1], 0.94f),
            softenShade(palette[2], 0.88f),
            softenShade(palette[3], 0.92f),
            softenShade(palette[0], 0.78f)
        )
        val radius = fieldPx * 0.58f
        for (index in centers.indices) {
            val cx = centers[index][0] * fieldPx
            val cy = centers[index][1] * fieldPx
            paint.shader = RadialGradient(
                cx,
                cy,
                radius,
                intArrayOf(
                    withAlpha(shades[index], if (index == centers.lastIndex) 140 else 198),
                    withAlpha(shades[index], 76),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
            fieldCanvas.drawRect(0f, 0f, fieldPx.toFloat(), fieldPx.toFloat(), paint)
        }
        paint.shader = null
        return bitmap
    }

    /**
     * Builds the 9-element row-major 3x3 RGB color-tuning matrix (saturation + Rec.709 hue +
     * brightness) matching [buildColorTuneFilter] identically. Returns null when all controls are
     * neutral so GPU shaders can skip the matrix multiply completely.
     */
    fun buildColorMatrix3x3(userSat: Float, userBright: Float, userHue: Float): FloatArray? {
        val sat = userSat.coerceIn(0f, 2.5f)
        val bright = userBright.coerceIn(0.2f, 2.0f)
        val hue = userHue
        if (abs(sat - 1f) < 0.01f && abs(bright - 1f) < 0.01f && abs(hue) < 0.5f) {
            return null
        }
        val cm = buildColorMatrix(sat, bright, hue)
        val a = cm.array
        return floatArrayOf(
            a[0], a[1], a[2],
            a[5], a[6], a[7],
            a[10], a[11], a[12]
        )
    }

    /**
     * Collapses saturation, brightness, and Rec.709 luminance-preserving hue rotation into a
     * single ColorMatrixColorFilter (used by the API < 33 Canvas fallback). Returns null when neutral.
     */
    fun buildColorTuneFilter(userSat: Float, userBright: Float, userHue: Float): ColorMatrixColorFilter? {
        val sat = userSat.coerceIn(0f, 2.5f)
        val bright = userBright.coerceIn(0.2f, 2.0f)
        val hue = userHue
        if (abs(sat - 1f) < 0.01f && abs(bright - 1f) < 0.01f && abs(hue) < 0.5f) {
            return null
        }
        return ColorMatrixColorFilter(buildColorMatrix(sat, bright, hue))
    }

    private fun buildColorMatrix(sat: Float, bright: Float, hue: Float): ColorMatrix {
        val cm = ColorMatrix()
        cm.setSaturation(sat)
        if (abs(hue) > 0.5f) {
            val rad = hue / 180f * PI.toFloat()
            val c = cos(rad)
            val s = sin(rad)
            val lr = 0.213f
            val lg = 0.715f
            val lb = 0.072f
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        lr + c * (1f - lr) + s * (-lr), lg + c * (-lg) + s * (-lg), lb + c * (-lb) + s * (1f - lb), 0f, 0f,
                        lr + c * (-lr) + s * 0.143f, lg + c * (1f - lg) + s * 0.140f, lb + c * (-lb) + s * (-0.283f), 0f, 0f,
                        lr + c * (-lr) + s * (-(1f - lr)), lg + c * (-lg) + s * lg, lb + c * (1f - lb) + s * lb, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        if (abs(bright - 1f) > 0.01f) {
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        bright, 0f, 0f, 0f, 0f,
                        0f, bright, 0f, 0f, 0f,
                        0f, 0f, bright, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        return cm
    }

    private fun kawaseUpPass(src: Bitmap, out: Bitmap, p: Paint, tapMatrix: Matrix, dst: RectF) {
        val size = out.width
        val c = Canvas(out)
        dst.set(0f, 0f, size.toFloat(), size.toFloat())
        val tapShader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        p.shader = tapShader
        val tapScale = size.toFloat() / src.width.toFloat()
        val d = tapScale * 1.5f
        for (i in 0 until 4) {
            val ox = if (i and 1 == 0) -d else d
            val oy = if (i < 2) -d else d
            val share = 1f / (i + 1).toFloat()
            p.alpha = (share * 255f).toInt().coerceIn(0, 255)
            tapMatrix.setScale(tapScale, tapScale)
            tapMatrix.postTranslate(ox, oy)
            tapShader.setLocalMatrix(tapMatrix)
            c.drawRect(dst, p)
        }
        p.shader = null
        p.alpha = 255
    }

    private fun applyFieldLift(field: Bitmap, dst: RectF, p: Paint) {
        val c = Canvas(field)
        p.shader = null
        p.color = Color.WHITE
        p.alpha = 18
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        dst.set(0f, 0f, field.width.toFloat(), field.height.toFloat())
        c.drawRect(dst, p)
        p.xfermode = null
        p.alpha = 255
    }

    private fun softenShade(rawColor: Int, darken: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(rawColor, hsv)
        hsv[1] = (hsv[1] * 1.05f).coerceIn(0.24f, 0.90f)
        hsv[2] = (hsv[2] * darken).coerceIn(0.16f, 0.88f)
        return Color.HSVToColor(255, hsv)
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}
