package com.gushypushy.diffusereborn

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * On-demand Desk Stand mode launched directly from Diffuse Reborn so users can use or preview
 * the charging screensaver experience immediately without waiting for Android's idle timer.
 */
class DeskModeActivity : Activity() {

    private var controller: DeskModeController? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        setContentView(R.layout.dream_diffuse)
        // Drop the cold-start dark window background once laid out (dreamPreview paints opaque full-screen).
        window.decorView.post { window.setBackgroundDrawable(null) }
        controller = DeskModeController(
            context = this,
            root = findViewById(R.id.dreamRoot),
            onRequestExit = { finish() }
        )
    }

    override fun onStart() {
        super.onStart()
        controller?.start()
    }

    override fun onStop() {
        controller?.stop()
        super.onStop()
    }
}
