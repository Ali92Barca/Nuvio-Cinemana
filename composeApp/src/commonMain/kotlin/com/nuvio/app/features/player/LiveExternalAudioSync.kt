package com.nuvio.app.features.player

import com.nuvio.app.features.livetv.LiveTvChannel
import com.nuvio.app.features.livetv.LiveTvStorage
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure (commonMain) core of the Live TV ball-button external audio, ported
 * from the TV implementation (AudioFingerprintMatcher / ExternalAudioSyncPolicy
 * / LiveSyncBufferPolicy / warm + recovery rules) and adapted to mobile
 * packages. No platform APIs here, so iOS compiles the same logic; only the
 * Android actual captures PCM and plays the station.
 *
 * One signed offset for the pair (channel + station):
 *  - positive: the external audio is delayed (PCM ring, see
 *    ExternalAudioDelayProcessor on Android);
 *  - negative: the picture is delayed (seek back inside the live window when
 *    that picture exists, otherwise a calculated pause-hold; see
 *    LivePictureDelayEffect).
 * Synchronization is fully local fingerprint matching. Gemini/cloud is never
 * part of synchronization.
 */

// ---------------------------------------------------------------------------
// Fingerprint matcher (TV AudioFingerprintMatcher, energy bands)
// ---------------------------------------------------------------------------

internal data class AudioFingerprint(val timeMs: Long, val bands: DoubleArray)

internal data class AudioFingerprintMatch(
    val externalMinusReferenceMs: Long,
    val correlation: Double,
    val margin: Double,
    val landmarkMatches: Int = 0,
    val landmarkSpanMs: Long = 0,
    val landmarkDominance: Double = 0.0,
    val landmarkHashes: Int = 0,
    val spectralWindows: Int = 0,
)

/** Bounded normalized cross-correlation of spectral energy, never a fabricated probability. */
internal object AudioFingerprintMatcher {
    const val STEP_MS = 100L
    const val WINDOW = 120 // twelve seconds of matched audio

    fun match(
        reference: List<AudioFingerprint>,
        external: List<AudioFingerprint>,
        minDeltaMs: Long = Long.MIN_VALUE,
        maxDeltaMs: Long = Long.MAX_VALUE,
    ): AudioFingerprintMatch? {
        // With 60 s captured on each side and a near-60 s difference, only a
        // few seconds overlap; a fixed 12 s window can never see it. Try the
        // full window first, then shorter ones (reliable() demands more from
        // a short window via the matched-audio span it reports).
        var best: AudioFingerprintMatch? = null
        // Short windows only with a full 60 s history on both sides; a short
        // or discontinuous history must never yield a match.
        val windowSizes = if (reference.size >= 600 && external.size >= 600) {
            intArrayOf(WINDOW, 80, 50)
        } else {
            intArrayOf(WINDOW)
        }
        for (windowSize in windowSizes) {
            val forward = search(reference, external, minDeltaMs, maxDeltaMs, windowSize)
            val backward = search(
                external,
                reference,
                if (maxDeltaMs == Long.MAX_VALUE) Long.MIN_VALUE else -maxDeltaMs,
                if (minDeltaMs == Long.MIN_VALUE) Long.MAX_VALUE else -minDeltaMs,
                windowSize,
            )?.let { it.copy(externalMinusReferenceMs = -it.externalMinusReferenceMs) }
            val candidate = listOfNotNull(forward, backward).maxByOrNull { it.correlation } ?: continue
            if (reliable(candidate)) return candidate
            if (best == null || candidate.correlation > best.correlation) best = candidate
        }
        return best
    }

    private fun search(
        reference: List<AudioFingerprint>,
        external: List<AudioFingerprint>,
        minDeltaMs: Long,
        maxDeltaMs: Long,
        windowSize: Int = WINDOW,
    ): AudioFingerprintMatch? {
        if (reference.size < windowSize || external.size < windowSize) return null
        val window = reference.takeLast(windowSize)
        if (!continuous(window)) return null
        val scores = ArrayList<Pair<Int, Double>>()
        for (start in 0..external.size - windowSize) {
            if (external[start].timeMs - window.first().timeMs !in minDeltaMs..maxDeltaMs) continue
            if (abs(external[start + windowSize - 1].timeMs - external[start].timeMs - (windowSize - 1) * STEP_MS) > STEP_MS) continue
            var total = 0.0
            var valid = 0
            for (band in 0..3) {
                var x = 0.0
                var y = 0.0
                var xx = 0.0
                var yy = 0.0
                var xy = 0.0
                for (i in 0 until windowSize) {
                    val a = window[i].bands[band]
                    val c = external[start + i].bands[band]
                    x += a; y += c; xx += a * a; yy += c * c; xy += a * c
                }
                val vx = xx - x * x / windowSize
                val vy = yy - y * y / windowSize
                if (vx / windowSize < .015 || vy / windowSize < .015) continue // silence/constant noise
                total += (xy - x * y / windowSize) / sqrt(vx * vy)
                valid++
            }
            if (valid >= 3) scores += start to total / valid
        }
        val best = scores.maxByOrNull { it.second } ?: return null
        // Another strong peak away from the same event makes repetitive chants ambiguous.
        val second = scores.filter { abs(it.first - best.first) > 10 }.maxOfOrNull { it.second } ?: -1.0
        return AudioFingerprintMatch(
            external[best.first].timeMs - window.first().timeMs,
            best.second.coerceIn(-1.0, 1.0),
            best.second - second,
            landmarkSpanMs = windowSize * STEP_MS,
        )
    }

    private fun continuous(values: List<AudioFingerprint>): Boolean =
        values.zipWithNext().all { (a, b) -> abs(b.timeMs - a.timeMs - STEP_MS) <= 2 }

    fun reliable(match: AudioFingerprintMatch): Boolean = when {
        match.spectralWindows >= 2 -> match.correlation >= .72 && match.margin >= .12
        match.landmarkMatches > 0 ->
            match.landmarkMatches >= 12 && match.landmarkSpanMs >= 6000 && match.landmarkHashes >= 8 &&
                match.landmarkDominance >= 2.5 && match.correlation >= .08
        match.landmarkSpanMs in 1 until WINDOW * STEP_MS ->
            match.correlation >= .90 && match.margin >= .15
        else -> match.correlation >= .82 && match.margin >= .12
    }

    /**
     * Desired signed offset from the two playback clocks. [referenceClock] and
     * [externalClock] are each side's current media position extrapolated to
     * the same instant; any epoch difference between the two timelines is
     * present in both the clock gap and the fingerprint delta and cancels.
     */
    fun desiredOffsetMs(
        referenceClock: Long,
        externalClock: Long,
        match: AudioFingerprintMatch,
        externalAdvance: Long,
    ): Long = externalClock - externalAdvance - referenceClock - match.externalMinusReferenceMs
}

// ---------------------------------------------------------------------------
// Acceptance policy (TV ExternalAudioSyncPolicy)
// ---------------------------------------------------------------------------

/**
 * Acceptance for stadium-audio fingerprint sync. The fingerprint search
 * window is +/-120 s, the same range as the manual/saved offset. Ali's rule:
 * the first clear reading applies at once, even when absolute confidence is
 * low (foreign commentator: only crowd and whistle are shared), provided the
 * rival margin and matched-span evidence are strong. A second narrow reading
 * then corrects it if it was flawed. A candidate with no margin or too little
 * matched audio is never applied, and a failed reading never zeroes the
 * offset.
 */
internal object ExternalAudioSyncPolicy {
    const val FINGERPRINT_RANGE_MS = 120_000L
    const val VERIFY_WINDOW_MS = 5_000L
    const val TWO_READINGS_TOLERANCE_MS = 250L
    const val MIN_MATCHED_AUDIO_MS = 6_000L
    const val DRIFT_CORRECTION_SPEED = 1.04f
    const val DRIFT_DEADBAND_MS = 120L

    /** Ali's design: capture 60 s of channel audio and 60 s of commentary, then compare. */
    const val CAPTURE_TARGET_MS = 60_000L

    /**
     * Extended history target for large differences: at a +/-120 s offset the
     * two 60 s captures do not overlap at all, so collecting continues until
     * each side holds 120 s + 24 s of evidence + the 12 s confirmation.
     * Analysis still runs from 60/60 upward, so a +66.848 s difference is
     * found as soon as its overlap exists.
     */
    const val EXTENDED_CAPTURE_TARGET_MS = 156_000L

    /** Capture ring history kept per side; must exceed the extended target. */
    const val HISTORY_MS = 180_000L

    /** Matched audio a reliable large-offset reading needs on top of the offset. */
    const val OVERLAP_EVIDENCE_MS = 24_000L

    /** Search a little past the apply range so an out-of-range result is an explicit rejection. */
    const val SEARCH_RANGE_MS = 132_000L

    /** After a successful sync, a quick drift check every two minutes inside ±5 s. */
    const val QUICK_CHECK_INTERVAL_MS = 120_000L

    /** Hard deadline for the first acquisition; failure is explicit, never endless analysis. */
    const val ACQUISITION_DEADLINE_MS = 240_000L

    /** One quick-check correction never jumps more than this; drift converges gradually. */
    const val MAX_DRIFT_STEP_MS = 500L

    /** First correction reading: fresh audio, narrow search around the applied value. */
    const val FIRST_CORRECTION_DELAY_MS = 20_000L
    const val FIRST_CORRECTION_WINDOW_MS = 10_000L
    const val FIRST_READING_MIN_MARGIN = 0.25
    const val FIRST_READING_MIN_EVENTS = 20
    const val FIRST_READING_MIN_SPAN_MS = 8_000L

    /** Capture progress of one side in whole seconds, capped at [targetMs], for the UI. */
    fun captureProgressSec(capturedMs: Long, targetMs: Long = CAPTURE_TARGET_MS): Int =
        (capturedMs.coerceIn(0L, targetMs) / 1000L).toInt()

    fun captureReady(referenceCapturedMs: Long, externalCapturedMs: Long): Boolean =
        referenceCapturedMs >= CAPTURE_TARGET_MS && externalCapturedMs >= CAPTURE_TARGET_MS

    /** History each side needs before an offset of [offsetMs] can overlap reliably. */
    fun requiredHistoryMs(offsetMs: Long): Long = abs(offsetMs) + OVERLAP_EVIDENCE_MS

    /** True once both sides hold enough history to overlap even at +/-120 s. */
    fun extendedCaptureReady(referenceCapturedMs: Long, externalCapturedMs: Long): Boolean =
        referenceCapturedMs >= EXTENDED_CAPTURE_TARGET_MS &&
            externalCapturedMs >= EXTENDED_CAPTURE_TARGET_MS

    /** True when the captured history can overlap at the given offset. */
    fun historySufficientForOffset(
        referenceCapturedMs: Long,
        externalCapturedMs: Long,
        offsetMs: Long,
    ): Boolean = minOf(referenceCapturedMs, externalCapturedMs) >= requiredHistoryMs(offsetMs)

    /**
     * UI capture target: 60 s during the first stage, then the extended
     * target, so the progress never reads "complete" while a large
     * difference still has no overlap.
     */
    fun captureTargetMs(referenceCapturedMs: Long, externalCapturedMs: Long): Long =
        if (captureReady(referenceCapturedMs, externalCapturedMs)) EXTENDED_CAPTURE_TARGET_MS
        else CAPTURE_TARGET_MS

    /** Which side is still missing capture, for the UI and the log; null when both are ready. */
    fun missingSide(referenceCapturedMs: Long?, externalCapturedMs: Long?): String? = when {
        referenceCapturedMs == null && externalCapturedMs == null -> "channel+commentary"
        referenceCapturedMs == null -> "channel"
        externalCapturedMs == null -> "commentary"
        referenceCapturedMs < CAPTURE_TARGET_MS && externalCapturedMs < CAPTURE_TARGET_MS -> "channel+commentary"
        referenceCapturedMs < CAPTURE_TARGET_MS -> "channel"
        externalCapturedMs < CAPTURE_TARGET_MS -> "commentary"
        else -> null
    }

    /** Delta bounds (externalMinusReference) that correspond to a desired-offset window. */
    fun deltaBoundsForOffsetWindow(clockGapMs: Long, centreOffsetMs: Long, halfWindowMs: Long): LongRange =
        (clockGapMs - centreOffsetMs - halfWindowMs)..(clockGapMs - centreOffsetMs + halfWindowMs)

    /**
     * First reading may apply immediately: either the strict reliable gate, or
     * a clear low-absolute-confidence peak (foreign commentator) with a strong
     * rival margin and enough matched span. No absolute-confidence floor:
     * Ali verified the measured reading is always right (94.703 s at 2.78%
     * confidence, 58.3% margin, exact). Margin + span decide; the narrow
     * correction reading fixes a flawed first value.
     */
    fun firstReadingAcceptable(match: AudioFingerprintMatch, targetOffsetMs: Long): Boolean {
        if (abs(targetOffsetMs) > FINGERPRINT_RANGE_MS) return false
        if (AudioFingerprintMatcher.reliable(match)) return true
        val enoughEvidence = match.landmarkMatches >= FIRST_READING_MIN_EVENTS ||
            match.landmarkSpanMs >= FIRST_READING_MIN_SPAN_MS
        return match.margin >= FIRST_READING_MIN_MARGIN && enoughEvidence
    }

    /** Second narrow reading uses the same evidence gate; it corrects, never zeroes. */
    fun correctionAcceptable(match: AudioFingerprintMatch, targetOffsetMs: Long): Boolean =
        firstReadingAcceptable(match, targetOffsetMs)

    /** A measured offset may be saved for the pair only when it was acceptable to apply. */
    fun calibrationToSave(match: AudioFingerprintMatch, targetOffsetMs: Long): Long? =
        targetOffsetMs.takeIf { firstReadingAcceptable(match, it) }

    /** Gradual drift step toward the measured offset; zero inside the deadband. */
    fun driftStepMs(currentOffsetMs: Long, measuredOffsetMs: Long): Long {
        val drift = measuredOffsetMs - currentOffsetMs
        if (abs(drift) <= DRIFT_DEADBAND_MS) return 0L
        return drift.coerceIn(-MAX_DRIFT_STEP_MS, MAX_DRIFT_STEP_MS)
    }

    enum class Rejection { NONE, OUT_OF_FINGERPRINT_RANGE, LOW_CONFIDENCE, RIVAL_TOO_CLOSE, TOO_LITTLE_AUDIO, READINGS_DISAGREE }

    fun rejection(match: AudioFingerprintMatch, targetOffsetMs: Long): Rejection = when {
        abs(targetOffsetMs) > FINGERPRINT_RANGE_MS -> Rejection.OUT_OF_FINGERPRINT_RANGE
        firstReadingAcceptable(match, targetOffsetMs) -> Rejection.NONE
        match.landmarkMatches > 0 && match.landmarkSpanMs < MIN_MATCHED_AUDIO_MS -> Rejection.TOO_LITTLE_AUDIO
        match.margin < FIRST_READING_MIN_MARGIN -> Rejection.RIVAL_TOO_CLOSE
        !AudioFingerprintMatcher.reliable(match) -> Rejection.LOW_CONFIDENCE
        else -> Rejection.NONE
    }

    fun readingsAgree(firstMs: Long, secondMs: Long): Boolean =
        abs(firstMs - secondMs) <= TWO_READINGS_TOLERANCE_MS

    /** Quick-check search bounds: ±5 s around the applied offset. */
    fun verifyBoundsMs(appliedOffsetMs: Long): LongRange =
        (appliedOffsetMs - VERIFY_WINDOW_MS)..(appliedOffsetMs + VERIFY_WINDOW_MS)

    /** Station detection order: current first, then Anis/Max priority names. */
    fun stationPriority(entries: List<LiveTvChannel>, currentUrl: String?): List<LiveTvChannel> {
        fun score(entry: LiveTvChannel): Int {
            val name = entry.name.lowercase()
            return when {
                entry.streamUrl == currentUrl -> 0
                "anis" in name && "max" in name -> 1
                "anis" in name -> 2
                "max" in name -> 3
                else -> 4
            }
        }
        return entries.sortedBy(::score)
    }

    fun rejectionLabel(rejection: Rejection): String = when (rejection) {
        Rejection.NONE -> ""
        Rejection.OUT_OF_FINGERPRINT_RANGE -> "الفرق أكبر من ±120 ثانية؛ اضبط يدويًا بالسلايدر"
        Rejection.LOW_CONFIDENCE -> "لا قراءة واضحة بعد؛ الالتقاط مستمر ولم تُطبق إزاحة"
        Rejection.RIVAL_TOO_CLOSE -> "المرشح غير واضح أو المنافس قريب؛ لم تُطبق إزاحة"
        Rejection.TOO_LITTLE_AUDIO -> "الصوت المتطابق قصير؛ بانتظار صوت أوضح"
        Rejection.READINGS_DISAGREE -> "القراءتان غير متفقتين؛ بانتظار تأكيد"
    }
}

// ---------------------------------------------------------------------------
// Buffer / offset split policy (TV LiveSyncBufferPolicy, pure parts)
// ---------------------------------------------------------------------------

internal data class LiveBufferParams(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val targetBufferBytes: Int,
    val prioritizeTimeOverSize: Boolean,
    val liveTargetOffsetMs: Long,
    val backBufferMs: Int = 0,
)

/**
 * Live buffer sizing: direct playback by default with a fast start
 * (bufferForPlaybackMs stays small, so the channel never waits on a long
 * startup buffer), then a quiet reserve. The sync variant keeps a long back
 * buffer so a negative offset can seek/hold inside already-downloaded
 * picture. A larger buffer cannot fix a subscription connection limit
 * (509/407); recovery for that is silent reconnect, never a shown HTTP code.
 */
internal object LiveSyncBufferPolicy {
    const val MAX_OFFSET_MS = 120_000L

    /** Picture delay is the only thing that needs recorded/buffered picture. */
    fun needsPictureDelay(offsetMs: Long): Boolean = offsetMs < 0L

    fun mainBuffer(sync: Boolean): LiveBufferParams = if (sync) LiveBufferParams(
        minBufferMs = 45_000, maxBufferMs = 150_000,
        bufferForPlaybackMs = 2_500, bufferForPlaybackAfterRebufferMs = 6_000,
        targetBufferBytes = 128 * 1024 * 1024, prioritizeTimeOverSize = false,
        liveTargetOffsetMs = 12_000L, backBufferMs = 150_000,
    ) else LiveBufferParams(
        minBufferMs = 25_000, maxBufferMs = 90_000,
        bufferForPlaybackMs = 2_500, bufferForPlaybackAfterRebufferMs = 5_000,
        targetBufferBytes = 96 * 1024 * 1024, prioritizeTimeOverSize = false,
        liveTargetOffsetMs = 8_000L, backBufferMs = 60_000,
    )

    /**
     * External audio: longer reserve with a fast start. The reserve is a
     * stability cushion; the signed-offset PCM processor still decides the
     * audible delay, so building reserve does not shift synchronization.
     */
    fun externalBuffer(sync: Boolean): LiveBufferParams = if (sync) LiveBufferParams(
        minBufferMs = 20_000, maxBufferMs = 60_000,
        bufferForPlaybackMs = 1_200, bufferForPlaybackAfterRebufferMs = 4_000,
        targetBufferBytes = 32 * 1024 * 1024, prioritizeTimeOverSize = false,
        liveTargetOffsetMs = 0L,
    ) else LiveBufferParams(
        minBufferMs = 15_000, maxBufferMs = 45_000,
        bufferForPlaybackMs = 1_200, bufferForPlaybackAfterRebufferMs = 3_000,
        targetBufferBytes = 24 * 1024 * 1024, prioritizeTimeOverSize = false,
        liveTargetOffsetMs = 0L,
    )

    fun offsetInRange(offsetMs: Long): Boolean = offsetMs in -MAX_OFFSET_MS..MAX_OFFSET_MS
    fun clampOffsetMs(offsetMs: Long): Long = offsetMs.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)

    /** Positive part: delay applied to the external audio PCM ring. */
    fun audioDelayMs(offsetMs: Long): Long = clampOffsetMs(offsetMs).coerceAtLeast(0L)

    /** Negative part magnitude: delay applied to the main picture. */
    fun mainDelayMs(offsetMs: Long): Long = (-clampOffsetMs(offsetMs)).coerceAtLeast(0L)
}

/**
 * Live audio is decoded to ordinary PCM on the external-audio path: no
 * encoded passthrough and no tunneled playback while a station is selected
 * (the fingerprint capture needs PCM and tunneling would bypass it).
 * Movies/series keep the user's settings untouched.
 */
internal object LiveAudioPcmPolicy {
    fun tunnelingAllowed(isLiveTv: Boolean, settingsEnabled: Boolean): Boolean =
        !isLiveTv && settingsEnabled

    fun forcePcm(isLiveTv: Boolean, externalAudioActive: Boolean): Boolean =
        isLiveTv && externalAudioActive
}

/** Pure warm-buffer navigation rule, unit-tested (TV ExternalAudioWarmPolicy). */
internal object ExternalAudioWarmPolicy {
    enum class Action { PARK_MUTED_FILLING, RESET }

    /** Navigating channels/catalogues inside Live TV parks muted/filling. */
    fun onHostDispose(insideLiveSection: Boolean): Action =
        if (insideLiveSection) Action.PARK_MUTED_FILLING else Action.RESET

    fun onLeaveLiveSection(): Action = Action.RESET
    fun onLeaveApp(): Action = Action.RESET

    /** Ali chooses the station himself: binding a channel never auto-starts. */
    fun autoStartOnBind(): Boolean = false

    /** The station choice itself is never saved; only the pair offset is. */
    fun saveStationChoice(): Boolean = false
}

/**
 * Silent recovery for periodic provider limits (509/407) and transient
 * errors, on either the station or the main channel: reconnect with backoff,
 * never restore the original audio automatically, never zero the offset,
 * never show an HTTP code.
 */
internal object ExternalAudioRecoveryPolicy {
    fun recoveryDelayMs(attempt: Int): Long =
        listOf(1_000L, 2_000L, 4_000L).getOrElse(attempt) { 8_000L }

    fun restoreOriginalAudioOnError(): Boolean = false
    fun zeroOffsetOnError(): Boolean = false
    fun showHttpCodeOnError(): Boolean = false

    /** Arabic status shown while reconnecting; deliberately code-free. */
    const val RECOVERING_LABEL_AR = "جارٍ إعادة الاتصال بالصوتية بصمت… الإزاحة محفوظة"
    const val MAIN_RECOVERING_LABEL_AR = "جارٍ إعادة الاتصال بالقناة بصمت… الصوتية والإزاحة محفوظة"
}

// ---------------------------------------------------------------------------
// Saved offset per channel+station pair
// ---------------------------------------------------------------------------

internal data class LiveExternalAudioAdjustment(val offsetMs: Int = 0, val volume: Int = 100)

/**
 * Stable, non-reversible-enough storage key for a channel+station pair. The
 * stream URLs themselves (which may carry credentials) are never stored or
 * logged; only this hash key and the offset/volume are.
 */
internal fun liveExternalAudioPairKey(channelKey: String, stationUrl: String): String {
    fun fnv(seed: Long, text: String): Long {
        var hash = seed
        for (ch in text) {
            hash = hash xor ch.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash
    }
    val combined = "$channelKey|$stationUrl"
    val a = fnv(-3750763034362895579L, combined)
    val b = fnv(1469598103934665603L, combined.reversed())
    fun hex(value: Long): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(16)
        var remaining = value
        repeat(16) {
            out.append(digits[(remaining and 0xF).toInt()])
            remaining = remaining ushr 4
        }
        return out.toString()
    }
    return "ext_audio_pair_" + hex(a) + hex(b)
}

/** Saved adjustment for this exact channel+station pair, or null if none. */
internal fun loadLiveExternalAudioPairAdjustment(
    channelKey: String,
    stationUrl: String,
): LiveExternalAudioAdjustment? {
    val raw = LiveTvStorage.loadXtreamCatalogPreference(
        liveExternalAudioPairKey(channelKey, stationUrl),
    )?.takeIf { it.isNotBlank() } ?: return null
    val offset = raw.substringBefore(',').toIntOrNull() ?: return null
    if (!LiveSyncBufferPolicy.offsetInRange(offset.toLong())) return null
    return LiveExternalAudioAdjustment(
        offsetMs = offset,
        volume = raw.substringAfter(',', "100").toIntOrNull()?.coerceIn(0, 100) ?: 100,
    )
}

internal fun saveLiveExternalAudioPairAdjustment(
    channelKey: String,
    stationUrl: String,
    value: LiveExternalAudioAdjustment,
) {
    LiveTvStorage.saveXtreamCatalogPreference(
        liveExternalAudioPairKey(channelKey, stationUrl),
        value.offsetMs.coerceIn(-120_000, 120_000).toString() + "," + value.volume.coerceIn(0, 100),
    )
}

// ---------------------------------------------------------------------------
// UI state shared by the ball dialog (common) and the Android session
// ---------------------------------------------------------------------------

internal data class LiveAudioSyncUiState(
    val enabled: Boolean = false,
    /** off / collecting / analysing / verifying / tracking / failed */
    val phase: String = "off",
    val referenceCapturedSec: Int = 0,
    val externalCapturedSec: Int = 0,
    val captureTargetSec: Int = 60,
    val extendedCapture: Boolean = false,
    val diffMs: Long? = null,
    val matchPercent: Int? = null,
    val rivalMarginPercent: Int? = null,
    val matchedAudioMs: Long = 0,
    val readings: Int = 0,
    val nextCheckSec: Int? = null,
    val driftMs: Long? = null,
    val rejectionAr: String? = null,
)

internal data class LiveExternalAudioUiState(
    val active: Boolean = false,
    val selectedStationUrl: String? = null,
    val selectedStationName: String? = null,
    val loading: Boolean = false,
    val recovering: Boolean = false,
    val offsetMs: Int = 0,
    val volume: Int = 100,
    /** User paused the commentary audio from the ball dialog. */
    val audioPaused: Boolean = false,
    /** Offset saved for the currently selected pair, if any. */
    val savedPairOffsetMs: Int? = null,
    val bufferedSeconds: Int = 0,
    /** Seconds until the delayed audio ring covers a positive offset. */
    val delayCountdownSec: Int = 0,
    val sync: LiveAudioSyncUiState = LiveAudioSyncUiState(),
    val statusAr: String? = null,
)

/** Arabic one-line offset label, e.g. «تأخير الصوت 51.3 ثانية». */
internal fun formatLiveOffsetAr(offsetMs: Int): String {
    if (offsetMs == 0) return "بدون إزاحة"
    val absMs = abs(offsetMs)
    val whole = absMs / 1000
    val tenth = (absMs % 1000) / 100
    val seconds = if (tenth == 0) whole.toString() else "$whole.$tenth"
    return if (offsetMs > 0) "تأخير الصوت $seconds ثانية" else "تأخير الصورة $seconds ثانية"
}

/** Signed seconds for the slider, e.g. «+51.3s» / «−20.0s». */
internal fun formatLiveOffsetSigned(offsetMs: Int): String {
    val absMs = abs(offsetMs)
    val whole = absMs / 1000
    val tenth = (absMs % 1000) / 100
    val sign = when {
        offsetMs > 0 -> "+"
        offsetMs < 0 -> "−"
        else -> ""
    }
    return "$sign$whole.${tenth}s"
}
