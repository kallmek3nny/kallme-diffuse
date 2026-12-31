package com.gushypushy.diffusereborn

import android.graphics.Bitmap

/** The source is shared with the media listener. Only recycle our private intermediate. */
internal object CenterArtwork {
    fun prepare(source: Bitmap, blur: Float): Bitmap {
        if (blur < 0.05f) return source
        val factor = 1f - blur * 0.95f
        val w = (source.width * factor).toInt().coerceAtLeast(10)
        val h = (source.height * factor).toInt().coerceAtLeast(10)
        val small = Bitmap.createScaledBitmap(source, w, h, true)
        val result = Bitmap.createScaledBitmap(small, 512, 512, true)
        if (small !== source && small !== result) small.recycle()
        return result
    }
}
