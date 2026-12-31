package com.gushypushy.diffusereborn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import java.util.Locale

/** Recolor five stable targets in place, retaining keyboard focus when a new song arrives. */
class AlbumColorStrip(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val fills = Array(5) {
        GradientDrawable().apply {
            cornerRadius = 8f * density
            setStroke(density.toInt().coerceAtLeast(1), 0x68FFFFFF)
        }
    }

    init {
        val horizontal = (2f * density).toInt()
        val vertical = (13f * density).toInt()
        for (fill in fills) {
            val target = View(context).apply {
                isFocusable = true
                background = InsetDrawable(fill, horizontal, vertical, horizontal, vertical)
                setOnClickListener { copyColor(it) }
            }
            addView(target, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        }
    }

    fun setPalette(colors: List<Int>) {
        for (index in fills.indices) {
            val target = getChildAt(index)
            val color = colors.getOrNull(index)
            target.visibility = if (color == null) GONE else VISIBLE
            if (color == null || target.tag == color) continue
            target.tag = color
            fills[index].setColor(color)
            target.contentDescription = "Copy color ${hex(color)}"
        }
    }

    private fun copyColor(target: View) {
        val color = target.tag as? Int ?: return
        val label = hex(color)
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Diffuse color", label))
        target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        target.animate().cancel()
        target.scaleY = 1.35f
        target.animate().scaleY(1f).setDuration(180L).start()
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copied $label", Toast.LENGTH_SHORT).show()
    }

    private fun hex(color: Int) = String.format(Locale.US, "#%06X", color and 0xFFFFFF)
}
