package com.gushypushy.diffusereborn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveTempoTrackerTest {

    @Test
    fun convergesOnUpbeat128BpmTrackAndLiftsMotion() {
        val tracker = AdaptiveTempoTracker()
        // Simulate 128 BPM (468.75 ms period) sampled at ~10 Hz (100 ms steps) over 12 seconds.
        val periodMs = 468.75
        var t = 1000L
        for (step in 0 until 120) {
            val phase = (t % periodMs) / periodMs
            val isKick = phase < 0.22
            val bass = if (isKick) 0.85f else 0.18f
            val treble = if (isKick) 0.65f else 0.38f
            tracker.onAudioSample(bass, treble, t, strength = 0.7f, publishTelemetry = false)
            t += 100L
        }

        assertTrue("Expected BPM near 128, got ${tracker.currentBpm}", tracker.currentBpm in 116..140)
        assertTrue("Expected upbeat speed multiplier > 1.15, got ${tracker.speedMultiplier}", tracker.speedMultiplier > 1.15f)
        assertTrue("Expected snappier response > 1.10, got ${tracker.responseMultiplier}", tracker.responseMultiplier > 1.10f)
    }

    @Test
    fun slowsDriftOnChillAmbientTrack() {
        val tracker = AdaptiveTempoTracker()
        // Simulate soft ambient pad with gentle energy and no strong kicks over 10 seconds.
        var t = 1000L
        for (step in 0 until 100) {
            tracker.onAudioSample(bass = 0.14f, treble = 0.16f, uptimeMs = t, strength = 0.7f, publishTelemetry = false)
            t += 100L
        }

        assertTrue("Expected chill speed multiplier < 0.85, got ${tracker.speedMultiplier}", tracker.speedMultiplier < 0.85f)
        assertTrue("Expected softer response < 0.92, got ${tracker.responseMultiplier}", tracker.responseMultiplier < 0.92f)
    }

    @Test
    fun zeroStrengthAndRelaxStayNeutral() {
        val tracker = AdaptiveTempoTracker()
        var t = 1000L
        for (step in 0 until 40) {
            val bass = if (step % 5 == 0) 0.9f else 0.15f
            tracker.onAudioSample(bass, 0.5f, t, strength = 0f, publishTelemetry = false)
            t += 100L
        }
        assertEquals(1.0f, tracker.speedMultiplier, 0.01f)
        assertEquals(1.0f, tracker.pulseMultiplier, 0.01f)
        assertEquals(1.0f, tracker.responseMultiplier, 0.01f)

        // Drive upbeat then relax back to neutral on pause.
        for (step in 0 until 50) {
            val bass = if (step % 4 == 0) 0.9f else 0.15f
            tracker.onAudioSample(bass, 0.6f, t, strength = 0.8f, publishTelemetry = false)
            t += 100L
        }
        assertTrue(tracker.speedMultiplier > 1.1f)
        repeat(60) { tracker.relaxTowardNeutral(0.1f, publishTelemetry = false) }
        assertEquals(1.0f, tracker.speedMultiplier, 0.02f)
        assertEquals(0, tracker.currentBpm)
    }
}
