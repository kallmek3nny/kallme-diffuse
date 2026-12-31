package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPolicyTest {
    @Test fun idleAndPausedSessionsCanWaitForCallbacks() {
        assertNull(PlaybackPolicy.nextCheckMs(true, 0, false, false))
        assertNull(PlaybackPolicy.nextCheckMs(true, 1, false, false))
    }

    @Test fun keepRecoveryForMissingCallbacksIncompleteArtAndPlayerChanges() {
        assertEquals(4_000L, PlaybackPolicy.nextCheckMs(false, 0, false, false))
        assertEquals(4_000L, PlaybackPolicy.nextCheckMs(false, 1, true, true))
        assertEquals(15_000L, PlaybackPolicy.nextCheckMs(true, 1, false, true))
        assertEquals(15_000L, PlaybackPolicy.nextCheckMs(true, 2, false, false))
        assertEquals(15_000L, PlaybackPolicy.nextCheckMs(true, 1, true, false))
    }

    @Test fun parkOnlyAfterMotionAndAudioSettle() {
        fun park(playing: Boolean = false, target: Float = 0f, speed: Float = 0f,
                 pulse: Float = 0f, animating: Boolean = false, capture: Boolean = false,
                 debug: Boolean = false) =
            PlaybackPolicy.canPark(playing, target, speed, pulse, animating, capture, debug)

        assertTrue(park())
        assertTrue(park(speed = 0.0004f))
        assertFalse(park(playing = true))
        // Even the slowest selectable nonzero motion is intentional.
        assertFalse(park(target = 0.22f * 0.01f * 0.02f))
        assertFalse(park(speed = 0.0005f))
        assertFalse(park(pulse = 0.002f))
        assertFalse(park(animating = true))
        assertFalse(park(capture = true))
        assertFalse(park(debug = true))
    }
}
