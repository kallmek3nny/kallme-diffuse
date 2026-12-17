package com.gushypushy.diffusereborn

import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Zero-allocation real-time BPM cadence & spectral energy tracker driven directly by the
 * wallpaper's existing audio FFT samples.
 *
 * Slows drift and softens pulse response on chill/ambient tracks (synergizing with LTPO slow-drift
 * battery pacing) while tightening pulse snap and lifting motion on upbeat, high-energy tracks.
 */
internal class AdaptiveTempoTracker {

    companion object {
        private const val RING_SIZE = 8
        private const val MIN_ONSET_GAP_MS = 280L
        private const val MIN_BEAT_MS = 320f   // ~187 BPM
        private const val MAX_BEAT_MS = 1150f  // ~52 BPM

        // Live read-only telemetry exposed to MainActivity's Tune tab (zero IPC/broadcasts).
        @Volatile var liveBpm: Int = 0
            private set
        @Volatile var liveEnergy: Float = 0f
            private set
        @Volatile var liveSpeedMultiplier: Float = 1f
            private set
        @Volatile var liveActive: Boolean = false
            private set

        internal fun resetTelemetry() {
            liveBpm = 0
            liveEnergy = 0f
            liveSpeedMultiplier = 1f
            liveActive = false
        }
    }

    private val ioiRing = FloatArray(RING_SIZE)
    private val sortScratch = FloatArray(RING_SIZE)
    private var ioiHead = 0
    private var ioiCount = 0

    private var prevBass = 0f
    private var prevTreble = 0f
    private var bassFloor = 0.08f
    private var smoothedEnergy = 0f
    private var smoothedFlux = 0f
    private var lastOnsetMs = 0L
    private var lastSampleMs = 0L

    private var estimatedBpm = 100f
    private var cadenceConfidence = 0f

    @Volatile var speedMultiplier: Float = 1f
        private set
    @Volatile var pulseMultiplier: Float = 1f
        private set
    @Volatile var responseMultiplier: Float = 1f
        private set
    @Volatile var currentBpm: Int = 0
        private set
    @Volatile var currentEnergy: Float = 0f
        private set

    fun reset(publishTelemetry: Boolean = true) {
        ioiHead = 0
        ioiCount = 0
        prevBass = 0f
        prevTreble = 0f
        bassFloor = 0.08f
        smoothedEnergy = 0f
        smoothedFlux = 0f
        lastOnsetMs = 0L
        lastSampleMs = 0L
        estimatedBpm = 100f
        cadenceConfidence = 0f
        speedMultiplier = 1f
        pulseMultiplier = 1f
        responseMultiplier = 1f
        currentBpm = 0
        currentEnergy = 0f
        if (publishTelemetry) resetTelemetry()
    }

    /** Clears previous song's beat intervals on track change while letting speed ease smoothly. */
    fun onTrackChanged() {
        ioiHead = 0
        ioiCount = 0
        lastOnsetMs = 0L
        cadenceConfidence *= 0.25f
        currentBpm = 0
    }

    /**
     * Feeds one normalized FFT sample (`bass`, `treble` in `0..1`) from the audio capture thread.
     * Performs pure primitive math with zero heap allocations.
     */
    fun onAudioSample(
        bass: Float,
        treble: Float,
        uptimeMs: Long,
        strength: Float,
        publishTelemetry: Boolean = true
    ) {
        val clampedStrength = strength.coerceIn(0f, 1f)
        val b = bass.coerceIn(0f, 1f)
        val tr = treble.coerceIn(0f, 1f)

        val dtSec = if (lastSampleMs == 0L) 0.1f else ((uptimeMs - lastSampleMs).coerceIn(10L, 1000L) / 1000f)
        lastSampleMs = uptimeMs

        // 1. Track sustained spectral energy + positive onset flux (works even on beatless ambient).
        val instantEnergy = (b * 0.65f + tr * 0.35f).coerceIn(0f, 1f)
        val bassRise = (b - prevBass).coerceAtLeast(0f)
        val trebleRise = (tr - prevTreble).coerceAtLeast(0f)
        val instantFlux = (bassRise + trebleRise * 0.45f).coerceIn(0f, 1f)

        val energyAlpha = 1f - exp(-dtSec * 0.55f)
        val fluxAlpha = 1f - exp(-dtSec * 0.85f)
        smoothedEnergy += (instantEnergy - smoothedEnergy) * energyAlpha
        smoothedFlux += (instantFlux - smoothedFlux) * fluxAlpha

        // 2. Adaptive bass floor + onset detection for beat cadence estimation.
        val floorAlpha = if (b > bassFloor) 0.06f else 0.14f
        bassFloor += (b - bassFloor) * floorAlpha

        val isOnset = b > (bassFloor + 0.12f) && bassRise > 0.055f &&
            (lastOnsetMs == 0L || uptimeMs - lastOnsetMs >= MIN_ONSET_GAP_MS)
        if (isOnset) {
            if (lastOnsetMs > 0L) {
                val gapMs = (uptimeMs - lastOnsetMs).toFloat()
                if (gapMs in MIN_BEAT_MS..MAX_BEAT_MS) {
                    recordInterval(gapMs)
                } else if (gapMs > MAX_BEAT_MS && gapMs <= MAX_BEAT_MS * 2f) {
                    // Single missed beat -> fold half-time interval into musical beat range.
                    recordInterval(gapMs * 0.5f)
                }
            }
            lastOnsetMs = uptimeMs
        }

        // Decay beat confidence smoothly if no beat onset has arrived recently (e.g., ambient pad).
        if (lastOnsetMs > 0L && uptimeMs - lastOnsetMs > 2400L) {
            cadenceConfidence = (cadenceConfidence - dtSec * 0.35f).coerceAtLeast(0f)
        }

        prevBass = b
        prevTreble = tr

        // 3. Recompute musical motion multipliers.
        if (clampedStrength <= 0.001f || (smoothedEnergy < 0.025f && cadenceConfidence < 0.05f)) {
            val relax = 1f - exp(-dtSec * 1.4f)
            speedMultiplier += (1f - speedMultiplier) * relax
            pulseMultiplier += (1f - pulseMultiplier) * relax
            responseMultiplier += (1f - responseMultiplier) * relax
            currentBpm = if (cadenceConfidence >= 0.25f) estimatedBpm.roundToInt() else 0
            currentEnergy = smoothedEnergy
            if (publishTelemetry) publish(active = smoothedEnergy >= 0.025f)
            return
        }

        val bpmNorm = ((estimatedBpm - 65f) / 90f).coerceIn(0f, 1f)
        val energyDrive = (smoothedEnergy * 0.70f + smoothedFlux * 1.35f).coerceIn(0f, 1f)
        val activity = energyDrive + (0.55f * bpmNorm + 0.45f * energyDrive - energyDrive) * cadenceConfidence
        val delta = ((activity - 0.42f) / 0.58f).coerceIn(-1f, 1f)

        val targetSpeed = (1f + delta * (if (delta >= 0f) 0.85f else 0.55f) * clampedStrength).coerceIn(0.45f, 1.85f)
        val targetPulse = (1f + delta * (if (delta >= 0f) 0.42f else 0.25f) * clampedStrength).coerceIn(0.72f, 1.45f)
        val targetResp = (1f + delta * (if (delta >= 0f) 0.70f else 0.35f) * clampedStrength).coerceIn(0.65f, 1.75f)

        val smooth = 1f - exp(-dtSec * 0.90f)
        speedMultiplier += (targetSpeed - speedMultiplier) * smooth
        pulseMultiplier += (targetPulse - pulseMultiplier) * smooth
        responseMultiplier += (targetResp - responseMultiplier) * smooth
        currentBpm = if (cadenceConfidence >= 0.25f) estimatedBpm.roundToInt() else 0
        currentEnergy = smoothedEnergy
        if (publishTelemetry) publish(active = true)
    }

    /**
     * Smoothly relaxes multipliers back toward neutral 1.0x when playback pauses or is silent.
     */
    fun relaxTowardNeutral(dtSec: Float, publishTelemetry: Boolean = true) {
        if (dtSec <= 0f) return
        val ease = 1f - exp(-dtSec * 1.2f)
        speedMultiplier += (1f - speedMultiplier) * ease
        pulseMultiplier += (1f - pulseMultiplier) * ease
        responseMultiplier += (1f - responseMultiplier) * ease
        cadenceConfidence = (cadenceConfidence - dtSec * 0.5f).coerceAtLeast(0f)
        smoothedEnergy = (smoothedEnergy * (1f - ease)).coerceAtLeast(0f)
        smoothedFlux = (smoothedFlux * (1f - ease)).coerceAtLeast(0f)
        if (kotlin.math.abs(speedMultiplier - 1f) < 0.002f) speedMultiplier = 1f
        if (kotlin.math.abs(pulseMultiplier - 1f) < 0.002f) pulseMultiplier = 1f
        if (kotlin.math.abs(responseMultiplier - 1f) < 0.002f) responseMultiplier = 1f
        currentBpm = if (cadenceConfidence >= 0.25f) estimatedBpm.roundToInt() else 0
        currentEnergy = smoothedEnergy
        if (publishTelemetry) publish(active = false)
    }

    private fun recordInterval(intervalMs: Float) {
        // Fold extreme half/double-time values gently into the primary 68..168 BPM band.
        var normalized = intervalMs
        while (normalized > 880f) normalized *= 0.5f
        while (normalized < 355f) normalized *= 2f

        ioiRing[ioiHead] = normalized
        ioiHead = (ioiHead + 1) % RING_SIZE
        if (ioiCount < RING_SIZE) ioiCount++

        // Copy & insertion-sort into pre-allocated scratch buffer (zero allocations).
        for (i in 0 until ioiCount) {
            val v = ioiRing[i]
            var j = i - 1
            while (j >= 0 && sortScratch[j] > v) {
                sortScratch[j + 1] = sortScratch[j]
                j--
            }
            sortScratch[j + 1] = v
        }

        // Trimmed mean of middle intervals rejects occasional off-beat hits and smooths 10Hz quantization.
        val representativeMs = if (ioiCount >= 4) {
            val start = (ioiCount - 4) / 2
            var sum = 0f
            for (k in start until start + 4) sum += sortScratch[k]
            sum * 0.25f
        } else {
            sortScratch[ioiCount / 2]
        }

        val rawBpm = (60_000f / representativeMs).coerceIn(60f, 175f)
        estimatedBpm = if (ioiCount <= 2) rawBpm else estimatedBpm + (rawBpm - estimatedBpm) * 0.28f
        cadenceConfidence = (ioiCount / 5f).coerceIn(0f, 1f)
    }

    private fun publish(active: Boolean) {
        liveBpm = currentBpm
        liveEnergy = currentEnergy
        liveSpeedMultiplier = speedMultiplier
        liveActive = active
    }
}
