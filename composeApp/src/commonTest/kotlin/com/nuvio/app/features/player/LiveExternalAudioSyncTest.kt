package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.LiveTvChannel
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveExternalAudioSyncTest {

    // Deterministic pseudo-random band content for a 100 ms step index.
    private fun bands(step: Int): DoubleArray {
        var state = (step.toLong() * 2654435761L) xor 0x9E3779B9L
        return DoubleArray(4) {
            state = state * 6364136223846793005L + 1442695040888963407L
            ((state ushr 33) % 1000L) / 250.0 - 2.0
        }
    }

    private fun series(steps: IntRange, contentShiftSteps: Int): List<AudioFingerprint> =
        steps.map { step ->
            AudioFingerprint(step * AudioFingerprintMatcher.STEP_MS, bands(step - contentShiftSteps))
        }

    @Test
    fun matcherFindsPositiveDelta() {
        // Same event appears 30 s later on the external side.
        val reference = series(0 until 700, contentShiftSteps = 0)
        val external = series(0 until 700, contentShiftSteps = 300)
        val match = AudioFingerprintMatcher.match(reference, external)
        assertTrue(match != null)
        assertEquals(30_000L, match.externalMinusReferenceMs)
        assertTrue(match.correlation > 0.99)
        assertTrue(AudioFingerprintMatcher.reliable(match))
    }

    @Test
    fun matcherFindsNegativeDelta() {
        val reference = series(0 until 700, contentShiftSteps = 0)
        val external = series(0 until 700, contentShiftSteps = -200)
        val match = AudioFingerprintMatcher.match(reference, external)
        assertTrue(match != null)
        assertEquals(-20_000L, match.externalMinusReferenceMs)
    }

    @Test
    fun matcherRespectsDeltaBounds() {
        val reference = series(0 until 700, contentShiftSteps = 0)
        val external = series(0 until 700, contentShiftSteps = 300)
        val bounds = ExternalAudioSyncPolicy.deltaBoundsForOffsetWindow(
            clockGapMs = 0L, centreOffsetMs = 0L, halfWindowMs = 5_000L,
        )
        val match = AudioFingerprintMatcher.match(reference, external, bounds.first, bounds.last)
        // The true +30 s delta is outside the ±5 s window: no reliable reading.
        assertTrue(match == null || !AudioFingerprintMatcher.reliable(match))
    }

    @Test
    fun desiredOffsetCancelsTimelineEpochs() {
        val match = AudioFingerprintMatch(
            externalMinusReferenceMs = 1_030_000L, correlation = 0.9, margin = 0.4,
            landmarkSpanMs = 12_000L,
        )
        // External timeline epoch is 1,000 s ahead; clocks carry the same gap.
        val offset = AudioFingerprintMatcher.desiredOffsetMs(
            referenceClock = 70_000L,
            externalClock = 1_070_000L,
            match = match,
            externalAdvance = 0L,
        )
        assertEquals(-30_000L, offset)
    }

    @Test
    fun firstReadingAppliesWithoutAbsoluteConfidenceFloor() {
        // Ali's verified foreign-commentator reading: 2.78% confidence,
        // 58.3% rival margin, long matched span -> applies immediately.
        val match = AudioFingerprintMatch(
            externalMinusReferenceMs = 0L, correlation = 0.0278, margin = 0.583,
            landmarkSpanMs = 45_800L,
        )
        assertTrue(ExternalAudioSyncPolicy.firstReadingAcceptable(match, 94_703L))
        assertEquals(94_703L, ExternalAudioSyncPolicy.calibrationToSave(match, 94_703L))
    }

    @Test
    fun noMarginReadingIsRejectedAndNeverSaved() {
        val match = AudioFingerprintMatch(
            externalMinusReferenceMs = 0L, correlation = 0.9, margin = 0.01,
            landmarkSpanMs = 12_000L,
        )
        // Reliable gate also needs margin; a rival-close peak must not apply
        // through the low-confidence path either.
        val weak = match.copy(correlation = 0.2)
        assertFalse(ExternalAudioSyncPolicy.firstReadingAcceptable(weak, 10_000L))
        assertNull(ExternalAudioSyncPolicy.calibrationToSave(weak, 10_000L))
        assertEquals(
            ExternalAudioSyncPolicy.Rejection.RIVAL_TOO_CLOSE,
            ExternalAudioSyncPolicy.rejection(weak, 10_000L),
        )
    }

    @Test
    fun outOfRangeReadingIsRejected() {
        val match = AudioFingerprintMatch(
            externalMinusReferenceMs = 0L, correlation = 0.95, margin = 0.5,
            landmarkSpanMs = 12_000L,
        )
        assertFalse(ExternalAudioSyncPolicy.firstReadingAcceptable(match, 121_000L))
        assertEquals(
            ExternalAudioSyncPolicy.Rejection.OUT_OF_FINGERPRINT_RANGE,
            ExternalAudioSyncPolicy.rejection(match, 121_000L),
        )
    }

    @Test
    fun captureProgressIsSixtySixtyThenExtended() {
        assertEquals(0, ExternalAudioSyncPolicy.captureProgressSec(0L))
        assertEquals(42, ExternalAudioSyncPolicy.captureProgressSec(42_900L))
        assertEquals(60, ExternalAudioSyncPolicy.captureProgressSec(90_000L))
        assertFalse(ExternalAudioSyncPolicy.captureReady(60_000L, 59_999L))
        assertTrue(ExternalAudioSyncPolicy.captureReady(60_000L, 60_000L))
        assertEquals(
            ExternalAudioSyncPolicy.CAPTURE_TARGET_MS,
            ExternalAudioSyncPolicy.captureTargetMs(30_000L, 60_000L),
        )
        assertEquals(
            ExternalAudioSyncPolicy.EXTENDED_CAPTURE_TARGET_MS,
            ExternalAudioSyncPolicy.captureTargetMs(60_000L, 60_000L),
        )
        assertEquals("commentary", ExternalAudioSyncPolicy.missingSide(60_000L, 10_000L))
        assertNull(ExternalAudioSyncPolicy.missingSide(60_000L, 60_000L))
        assertTrue(ExternalAudioSyncPolicy.historySufficientForOffset(156_000L, 156_000L, 120_000L))
        assertFalse(ExternalAudioSyncPolicy.historySufficientForOffset(60_000L, 60_000L, 120_000L))
    }

    @Test
    fun driftCheckWindowAndStep() {
        assertEquals(45_000L..55_000L, ExternalAudioSyncPolicy.verifyBoundsMs(50_000L))
        assertEquals(0L, ExternalAudioSyncPolicy.driftStepMs(50_000L, 50_100L))
        assertEquals(500L, ExternalAudioSyncPolicy.driftStepMs(50_000L, 53_000L))
        assertEquals(-500L, ExternalAudioSyncPolicy.driftStepMs(50_000L, 47_000L))
        assertEquals(300L, ExternalAudioSyncPolicy.driftStepMs(50_000L, 50_300L))
        assertTrue(ExternalAudioSyncPolicy.readingsAgree(50_000L, 50_200L))
        assertFalse(ExternalAudioSyncPolicy.readingsAgree(50_000L, 51_000L))
    }

    @Test
    fun signedOffsetSplitsIntoAudioAndPictureDelay() {
        assertEquals(51_315L, LiveSyncBufferPolicy.audioDelayMs(51_315L))
        assertEquals(0L, LiveSyncBufferPolicy.mainDelayMs(51_315L))
        assertEquals(0L, LiveSyncBufferPolicy.audioDelayMs(-20_000L))
        assertEquals(20_000L, LiveSyncBufferPolicy.mainDelayMs(-20_000L))
        assertEquals(120_000L, LiveSyncBufferPolicy.clampOffsetMs(999_000L))
        assertEquals(-120_000L, LiveSyncBufferPolicy.clampOffsetMs(-999_000L))
        assertTrue(LiveSyncBufferPolicy.needsPictureDelay(-1L))
        assertFalse(LiveSyncBufferPolicy.needsPictureDelay(0L))
    }

    @Test
    fun liveBufferStartsFastAndKeepsBackBuffer() {
        val direct = LiveSyncBufferPolicy.mainBuffer(sync = false)
        val sync = LiveSyncBufferPolicy.mainBuffer(sync = true)
        assertTrue(direct.bufferForPlaybackMs <= 3_000)
        assertTrue(sync.bufferForPlaybackMs <= 3_000)
        assertTrue(sync.backBufferMs >= 120_000)
        val external = LiveSyncBufferPolicy.externalBuffer(sync = false)
        assertTrue(external.bufferForPlaybackMs <= 2_000)
    }

    @Test
    fun pcmAndTunnelingOnlyForLiveExternalPath() {
        assertFalse(LiveAudioPcmPolicy.tunnelingAllowed(isLiveTv = true, settingsEnabled = true))
        assertTrue(LiveAudioPcmPolicy.tunnelingAllowed(isLiveTv = false, settingsEnabled = true))
        assertTrue(LiveAudioPcmPolicy.forcePcm(isLiveTv = true, externalAudioActive = true))
        assertFalse(LiveAudioPcmPolicy.forcePcm(isLiveTv = true, externalAudioActive = false))
        assertFalse(LiveAudioPcmPolicy.forcePcm(isLiveTv = false, externalAudioActive = true))
    }

    @Test
    fun warmBufferAndNoAutoStartRules() {
        assertEquals(
            ExternalAudioWarmPolicy.Action.PARK_MUTED_FILLING,
            ExternalAudioWarmPolicy.onHostDispose(insideLiveSection = true),
        )
        assertEquals(
            ExternalAudioWarmPolicy.Action.RESET,
            ExternalAudioWarmPolicy.onHostDispose(insideLiveSection = false),
        )
        assertEquals(ExternalAudioWarmPolicy.Action.RESET, ExternalAudioWarmPolicy.onLeaveLiveSection())
        assertEquals(ExternalAudioWarmPolicy.Action.RESET, ExternalAudioWarmPolicy.onLeaveApp())
        assertFalse(ExternalAudioWarmPolicy.autoStartOnBind())
        assertFalse(ExternalAudioWarmPolicy.saveStationChoice())
    }

    @Test
    fun silentRecoveryNeverRestoresOrZeroesOrShowsCode() {
        assertFalse(ExternalAudioRecoveryPolicy.restoreOriginalAudioOnError())
        assertFalse(ExternalAudioRecoveryPolicy.zeroOffsetOnError())
        assertFalse(ExternalAudioRecoveryPolicy.showHttpCodeOnError())
        assertEquals(1_000L, ExternalAudioRecoveryPolicy.recoveryDelayMs(0))
        assertEquals(8_000L, ExternalAudioRecoveryPolicy.recoveryDelayMs(9))
        assertFalse(ExternalAudioRecoveryPolicy.RECOVERING_LABEL_AR.contains("509"))
        assertFalse(ExternalAudioRecoveryPolicy.RECOVERING_LABEL_AR.contains("407"))
    }

    @Test
    fun pairKeyIsStableDistinctAndLeaksNoUrl() {
        val channel = "https://example.com/live/channel.m3u8?token=secret"
        val station = "https://example.com/radio/anis.mp3?key=secret"
        val key = liveExternalAudioPairKey(channel, station)
        assertEquals(key, liveExternalAudioPairKey(channel, station))
        assertTrue(key != liveExternalAudioPairKey(channel, "https://example.com/radio/other.mp3"))
        assertTrue(key != liveExternalAudioPairKey("https://example.com/live/other.m3u8", station))
        assertFalse(key.contains("secret"))
        assertFalse(key.contains("example"))
    }

    @Test
    fun stationPriorityPutsCurrentThenAnisMax() {
        fun channel(name: String, url: String) = LiveTvChannel(id = url, name = name, streamUrl = url)
        val entries = listOf(
            channel("Other", "https://x/other"),
            channel("Max FM", "https://x/max"),
            channel("Anis FM", "https://x/anis"),
            channel("Anis Max", "https://x/anismax"),
            channel("Current", "https://x/current"),
        )
        val ordered = ExternalAudioSyncPolicy.stationPriority(entries, "https://x/current")
        assertEquals(
            listOf("Current", "Anis Max", "Anis FM", "Max FM", "Other"),
            ordered.map { it.name },
        )
    }

    @Test
    fun arabicOffsetLabels() {
        assertEquals("بدون إزاحة", formatLiveOffsetAr(0))
        assertTrue(formatLiveOffsetAr(51_315).startsWith("تأخير الصوت 51.3"))
        assertTrue(formatLiveOffsetAr(-20_000).startsWith("تأخير الصورة 20"))
        assertEquals("+51.3s", formatLiveOffsetSigned(51_315))
        assertEquals("−20.0s", formatLiveOffsetSigned(-20_000))
        assertTrue(abs(51_315) > 0)
    }
}
