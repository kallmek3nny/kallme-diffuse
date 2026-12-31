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

    // Playback can also be visually stationary at zero drift. Wait until even the largest
    // allowed step cannot advance the shader clock, including its time-dependent film grain.
    fun playbackNeedsFrames(
        clock: Float, easedSpeed: Float, pulse: Float, shaderActive: Boolean,
        marquee: Boolean, audioExpected: Boolean
    ): Boolean = !shaderActive || marquee || audioExpected || pulse != 0f ||
        clock + easedSpeed * MAX_FRAME_SECONDS != clock

    const val MAX_FRAME_SECONDS = 0.1f

    fun surfaceRate(drawing: Boolean, parked: Boolean, fps: Float): Float =
        if (drawing && !parked) fps else 0f

    // A low but nonzero target is still intentional motion. Wait for the last fade and the
    // delayed audio release before dropping the frame callback for an unmoving wallpaper.
    fun canPark(
        playbackNeedsFrames: Boolean,
        targetSpeed: Float,
        easedSpeed: Float,
        pulse: Float,
        animating: Boolean,
        capturingAudio: Boolean,
        debug: Boolean
    ): Boolean = !playbackNeedsFrames && targetSpeed == 0f && easedSpeed < 0.0005f && pulse < 0.002f &&
        !animating && !capturingAudio && !debug
}
