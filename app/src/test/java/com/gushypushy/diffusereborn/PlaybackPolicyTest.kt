package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPolicyTest {
    @Test fun progressBurstsDoNotKeepReschedulingTheSafetyCheck() {
        val events = PlaybackPolicy.ProgressFilter()
        assertFalse(events.isPositionOnly(3, 20L))
        events.resolved(3, 20L, ready = true)
        repeat(600) { assertTrue(events.isPositionOnly(3, 20L)) }
        assertFalse(events.isPositionOnly(2, 20L)) // pause
        assertFalse(events.isPositionOnly(3, 21L)) // next item
        assertEquals(15_000L, PlaybackPolicy.nextCheckMs(true, 1, true, false))
    }

    @Test fun unresolvedPlayersAndSessionChangesRequireFreshState() {
        val events = PlaybackPolicy.ProgressFilter()
        events.resolved(2, -1L, ready = false)
        assertFalse(events.isPositionOnly(2, -1L))
        events.resolved(2, -1L, ready = true)
        assertTrue(events.isPositionOnly(2, -1L))
        events.reset()
        assertFalse(events.isPositionOnly(2, -1L))
    }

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
