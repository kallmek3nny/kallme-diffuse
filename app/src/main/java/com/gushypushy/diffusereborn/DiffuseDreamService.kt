package com.gushypushy.diffusereborn

import android.service.dreams.DreamService
import android.view.LayoutInflater

/**
 * Android Screen Saver ([DreamService]) rendering Diffuse Reborn's live GPU AGSL shaders,
 * OLED-safe ambient clock, charging indicator, and Liquid Glass Now Playing controls while docked
 * or charging on a stand.
 */
class DiffuseDreamService : DreamService() {

    private var controller: DeskModeController? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = true
        isFullscreen = true
        isScreenBright = true

        val root = LayoutInflater.from(this).inflate(R.layout.dream_diffuse, null)
        setContentView(root)
        controller = DeskModeController(
            context = this,
            root = root,
            onRequestExit = { finish() }
        )
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        controller?.start()
    }

    override fun onDreamingStopped() {
        controller?.stop()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        controller?.stop()
        controller = null
        super.onDetachedFromWindow()
    }
}
