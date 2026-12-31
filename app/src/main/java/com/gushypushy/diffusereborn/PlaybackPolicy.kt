package com.gushypushy.diffusereborn

/** Timers are only needed while a player can change without sending a callback. */
internal object PlaybackPolicy {
    /** Only trust repeat position updates from one fully observed, resolved player. */
    class ProgressFilter {
        private var state: Int? = null
        private var queueId = 0L

        fun reset() { state = null }

        fun resolved(playbackState: Int?, activeQueueId: Long, ready: Boolean) {
            state = if (ready) playbackState else null
            queueId = activeQueueId
        }

        fun isPositionOnly(playbackState: Int, activeQueueId: Long): Boolean =
            state == playbackState && queueId == activeQueueId
    }

    fun nextCheckMs(
        callbacksReady: Boolean,
        controllerCount: Int,
        playing: Boolean,
        needsFallback: Boolean
    ): Long? = when {
        !callbacksReady -> 4_000L
        // Some players publish art late, and another session may resume without a list change.
        needsFallback || controllerCount > 1 || playing -> 15_000L
        else -> null
    }

    // A low but nonzero target is still intentional motion. Wait for the last fade and the
    // delayed audio release before dropping the frame callback for an unmoving wallpaper.
    fun canPark(
        playing: Boolean,
        targetSpeed: Float,
        easedSpeed: Float,
        pulse: Float,
        animating: Boolean,
        capturingAudio: Boolean,
        debug: Boolean
    ): Boolean = !playing && targetSpeed == 0f && easedSpeed < 0.0005f && pulse < 0.002f &&
        !animating && !capturingAudio && !debug
}
