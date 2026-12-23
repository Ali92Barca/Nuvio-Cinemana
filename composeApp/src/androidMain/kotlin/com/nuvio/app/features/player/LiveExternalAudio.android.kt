@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.nuvio.app.features.livetv.LiveTvChannel
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android session behind the Live TV ball button, ported from the TV
 * ExternalAudioPlayback + ExternalAudioAutoSync and adapted to mobile:
 *
 *  - The station is chosen by Ali himself in the ball dialog; binding a
 *    channel never auto-starts commentary and the station choice is never
 *    saved. Only the offset/volume per channel+station pair is saved and
 *    restored when he selects that pair again.
 *  - One signed offset ±120 s: positive delays the station audio in the PCM
 *    ring (ExternalAudioDelayProcessor); negative is reported to the runtime
 *    which delays the picture (LivePictureDelayEffect).
 *  - While navigating channels/catalogues inside Live TV the station player
 *    is parked muted and keeps filling its delay ring, so re-selecting it is
 *    instant. Leaving the Live TV section (or app destroy) zeroes it.
 *  - Errors (periodic provider 509/407 included) recover silently:
 *    reconnect with backoff, original audio is never restored, the offset is
 *    never zeroed, and no HTTP code is ever shown.
 *  - Fingerprint auto-sync is fully local: visible 60/60 s capture of
 *    channel + station, first clear reading applies immediately, then a
 *    narrow correction reading, then a 2-minute ±5 s drift check.
 *  - The station path is PCM with tunneling disabled; the main channel is
 *    forced to PCM only while a station is active. Films are untouched.
 */
internal object LiveExternalAudioSession {
    private val mutableState = MutableStateFlow(LiveExternalAudioUiState())
    val state = mutableState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sinks = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<LiveAudioCaptureSink, Boolean>()),
    )

    private var boundChannelKey: String? = null
    private var player: ExoPlayer? = null
    private var activeStation: LiveTvChannel? = null
    private var warmPlayer: ExoPlayer? = null
    private var warmStation: LiveTvChannel? = null
    private var warmOffset: AtomicInteger? = null
    private var warmProcessor: ExternalAudioDelayProcessor? = null
    @Volatile private var processorOffset: AtomicInteger? = null
    @Volatile private var delayProcessor: ExternalAudioDelayProcessor? = null
    private var playbackRequested = false
    private var lifecyclePaused = false
    private var sectionCount = 0
    private var recoveryJob: Job? = null
    private var recoveryAttempt = 0
    private var syncJob: Job? = null
    private var statusJob: Job? = null
    private var parkTimerJob: Job? = null
    private var syncWasEnabledBeforeRecovery = false

    // -- capture sinks -------------------------------------------------------

    fun registerSink(sink: LiveAudioCaptureSink) {
        sinks.add(sink)
    }

    fun unregisterSink(sink: LiveAudioCaptureSink) {
        sinks.remove(sink)
    }

    private fun allSinks(): List<LiveAudioCaptureSink> = synchronized(sinks) { sinks.toList() }

    /** Main-channel capture runs while a station is active (history ready for sync). */
    fun mainCaptureEnabled(): Boolean =
        mutableState.value.active || mutableState.value.sync.enabled

    /** PCM forcing applies to the live external-audio path only. */
    fun mainForcePcm(): Boolean =
        LiveAudioPcmPolicy.forcePcm(isLiveTv = true, externalAudioActive = mutableState.value.active)

    private fun refreshMainForcePcm() {
        allSinks().filter { !it.external }.forEach { it.refreshForcePcm() }
    }

    // -- binding / navigation -------------------------------------------------

    fun bindChannel(channelKey: String) {
        parkTimerJob?.cancel()
        parkTimerJob = null
        if (boundChannelKey == channelKey) return
        // Channel change inside Live TV: park the station muted/filling and
        // clear the selection. Ali selects a station himself on the new
        // channel; nothing auto-starts.
        parkActiveAudio()
        boundChannelKey = channelKey
        mutableState.value = mutableState.value.copy(
            active = false,
            selectedStationUrl = null,
            selectedStationName = null,
            loading = false,
            recovering = false,
            offsetMs = 0,
            savedPairOffsetMs = null,
            sync = LiveAudioSyncUiState(),
            statusAr = null,
        )
    }

    fun sectionEntered() {
        sectionCount++
        parkTimerJob?.cancel()
        parkTimerJob = null
    }

    fun sectionExited() {
        sectionCount = (sectionCount - 1).coerceAtLeast(0)
        if (sectionCount == 0) stopAll("leave-live-section")
    }

    val insideLiveSection: Boolean get() = sectionCount > 0

    /**
     * Player host disposed. Inside Live TV (back to catalogue / channel
     * switch) the station parks muted/filling with no timer. If no Live
     * section marker is present (player opened from another host), fall back
     * to the TV rule: reset if nothing rebinds within a few seconds.
     */
    fun hostDisposed() {
        parkActiveAudio()
        if (!insideLiveSection) {
            parkTimerJob?.cancel()
            parkTimerJob = scope.launch {
                delay(4_000)
                stopAll("host-dispose-no-rebind")
            }
        }
    }

    fun lifecyclePause() {
        lifecyclePaused = true
        player?.playWhenReady = false
        warmPlayer?.playWhenReady = false
    }

    fun lifecycleResume() {
        lifecyclePaused = false
        player?.playWhenReady = playbackRequested
        warmPlayer?.let {
            it.volume = 0f
            it.playWhenReady = true
        }
    }

    fun stopAll(reason: String) {
        android.util.Log.i("NuvioAudioSync", "external stop reason=$reason active=${mutableState.value.active}")
        stopAutoSync()
        recoveryJob?.cancel()
        recoveryJob = null
        statusJob?.cancel()
        statusJob = null
        parkTimerJob?.cancel()
        parkTimerJob = null
        player?.release()
        warmPlayer?.release()
        player = null
        warmPlayer = null
        activeStation = null
        warmStation = null
        warmOffset = null
        warmProcessor = null
        processorOffset = null
        delayProcessor = null
        boundChannelKey = null
        recoveryAttempt = 0
        mutableState.value = LiveExternalAudioUiState()
        refreshMainForcePcm()
    }

    // -- selection -------------------------------------------------------------

    fun selectStation(context: Context, station: LiveTvChannel?) {
        if (station == null) {
            // Explicit original-audio choice: release the station entirely
            // (a second subscription connection is what brings 509).
            stopAutoSync()
            recoveryJob?.cancel()
            recoveryJob = null
            statusJob?.cancel()
            statusJob = null
            player?.release()
            warmPlayer?.release()
            player = null
            warmPlayer = null
            activeStation = null
            warmStation = null
            warmOffset = null
            warmProcessor = null
            processorOffset = null
            delayProcessor = null
            mutableState.value = mutableState.value.copy(
                active = false,
                selectedStationUrl = null,
                selectedStationName = null,
                loading = false,
                recovering = false,
                offsetMs = 0,
                savedPairOffsetMs = null,
                sync = LiveAudioSyncUiState(),
                statusAr = null,
            )
            refreshMainForcePcm()
            return
        }
        startStation(context.applicationContext, station)
    }

    private fun startStation(context: Context, station: LiveTvChannel) {
        stopAutoSync()
        recoveryJob?.cancel()
        recoveryJob = null
        recoveryAttempt = 0
        parkTimerJob?.cancel()
        parkTimerJob = null

        // Opening a known pair restores its saved offset/volume automatically.
        val pair = boundChannelKey?.let { loadLiveExternalAudioPairAdjustment(it, station.streamUrl) }
        val offsetMs = pair?.offsetMs ?: 0
        val volume = pair?.volume ?: 100

        // Warm reuse: same station parked muted/filling -> instant, ring full.
        val reusable = warmPlayer?.takeIf {
            warmStation?.streamUrl == station.streamUrl &&
                warmStation?.headers == station.headers &&
                it.playerError == null
        }
        if (reusable != null && warmOffset != null && warmProcessor != null) {
            player?.release()
            player = reusable
            activeStation = station
            processorOffset = warmOffset
            delayProcessor = warmProcessor
            warmPlayer = null
            warmStation = null
            warmOffset = null
            warmProcessor = null
            processorOffset?.set(LiveSyncBufferPolicy.audioDelayMs(offsetMs.toLong()).toInt())
            reusable.volume = volume / 100f
            reusable.playWhenReady = playbackRequested && !lifecyclePaused
            mutableState.value = mutableState.value.copy(
                active = true,
                selectedStationUrl = station.streamUrl,
                selectedStationName = station.name,
                loading = false,
                recovering = false,
                offsetMs = offsetMs,
                volume = volume,
                savedPairOffsetMs = pair?.offsetMs,
                sync = LiveAudioSyncUiState(),
                statusAr = null,
                audioPaused = false,
            )
            refreshMainForcePcm()
            startStatusLoop()
            android.util.Log.i("NuvioAudioSync", "external warm-reuse offsetMs=$offsetMs")
            return
        }

        player?.release()
        player = null
        activeStation = null
        if (warmStation?.streamUrl != station.streamUrl) {
            warmPlayer?.release()
            warmPlayer = null
            warmStation = null
            warmOffset = null
            warmProcessor = null
        }

        val offsetRef = AtomicInteger(LiveSyncBufferPolicy.audioDelayMs(offsetMs.toLong()).toInt())
        processorOffset = offsetRef
        val processor = ExternalAudioDelayProcessor { offsetRef.get() }
        delayProcessor = processor

        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val base = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(processor))
                    .build()
                return LiveAudioCaptureSink(
                    sink = base,
                    external = true,
                    selected = { processorOffset === offsetRef },
                    forcePcm = { true },
                    captureEnabled = { true },
                )
            }
        }
        val bufferParams = LiveSyncBufferPolicy.externalBuffer(
            sync = LiveSyncBufferPolicy.needsPictureDelay(offsetMs.toLong()),
        )
        val engine = ExoPlayer.Builder(context, renderers)
            .setTrackSelector(
                DefaultTrackSelector(context).apply {
                    setParameters(buildUponParameters().setTunnelingEnabled(false))
                },
            )
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        bufferParams.minBufferMs,
                        bufferParams.maxBufferMs,
                        bufferParams.bufferForPlaybackMs,
                        bufferParams.bufferForPlaybackAfterRebufferMs,
                    )
                    .setTargetBufferBytes(bufferParams.targetBufferBytes)
                    .setPrioritizeTimeOverSizeThresholds(bufferParams.prioritizeTimeOverSize)
                    .build(),
            )
            .build()
        engine.setAudioAttributes(AudioAttributes.DEFAULT, false)
        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        engine.volume = volume / 100f
        engine.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (processorOffset !== offsetRef) return
                if (playbackState == Player.STATE_READY) {
                    recoveryAttempt = 0
                    val wasRecovering = mutableState.value.recovering
                    mutableState.value = mutableState.value.copy(
                        loading = false,
                        recovering = false,
                        bufferedSeconds = bufferedSeconds(),
                    )
                    if (wasRecovering) {
                        // Fresh capture after the interruption; offset kept.
                        allSinks().filter { it.external }.forEach { it.clearHistory() }
                        if (syncWasEnabledBeforeRecovery) {
                            syncWasEnabledBeforeRecovery = false
                            scope.launch {
                                delay(3_000)
                                if (processorOffset === offsetRef && mutableState.value.active) {
                                    startAutoSync()
                                }
                            }
                        }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (processorOffset !== offsetRef) return
                // Silent recovery: keep selection and offset, never restore
                // original audio, never zero the offset, show no HTTP code.
                syncWasEnabledBeforeRecovery = mutableState.value.sync.enabled
                android.util.Log.w(
                    "NuvioAudioSync",
                    "external error cause=${error.cause?.javaClass?.simpleName} " +
                        "offsetMs=${mutableState.value.offsetMs} recovering silently",
                )
                mutableState.value = mutableState.value.copy(
                    active = true,
                    loading = true,
                    recovering = true,
                    statusAr = ExternalAudioRecoveryPolicy.RECOVERING_LABEL_AR,
                )
                if (recoveryJob?.isActive == true) return
                recoveryJob = scope.launch {
                    val attempt = recoveryAttempt++
                    delay(ExternalAudioRecoveryPolicy.recoveryDelayMs(attempt))
                    if (processorOffset === offsetRef && mutableState.value.active) {
                        runCatching {
                            engine.prepare()
                            engine.playWhenReady = playbackRequested && !lifecyclePaused
                        }
                    }
                    recoveryJob = null
                }
            }
        })
        val http = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(station.headers)
            .setConnectTimeoutMs(5_000)
            .setReadTimeoutMs(8_000)
        val mediaItem = playbackMediaItemFromUrl(station.streamUrl, streamType = station.streamType)
        engine.setMediaSource(
            DefaultMediaSourceFactory(context).setDataSourceFactory(http).createMediaSource(mediaItem),
        )
        player = engine
        activeStation = station
        mutableState.value = mutableState.value.copy(
            active = true,
            selectedStationUrl = station.streamUrl,
            selectedStationName = station.name,
            loading = true,
            recovering = false,
            offsetMs = offsetMs,
            volume = volume,
            savedPairOffsetMs = pair?.offsetMs,
            sync = LiveAudioSyncUiState(),
            statusAr = null,
        )
        engine.prepare()
        engine.playWhenReady = playbackRequested && !lifecyclePaused
        refreshMainForcePcm()
        startStatusLoop()
        android.util.Log.i("NuvioAudioSync", "external start offsetMs=$offsetMs savedPair=${pair != null}")
    }

    private fun parkActiveAudio() {
        stopAutoSync()
        recoveryJob?.cancel()
        recoveryJob = null
        statusJob?.cancel()
        statusJob = null
        val engine = player
        val station = activeStation
        if (engine != null && station != null && mutableState.value.active && engine.playerError == null) {
            if (warmPlayer !== engine) warmPlayer?.release()
            engine.volume = 0f
            // Muted but playing inside Live TV, so the delay ring keeps
            // filling and re-selecting the station is instant.
            engine.playWhenReady = !lifecyclePaused
            warmPlayer = engine
            warmStation = station
            warmOffset = processorOffset
            warmProcessor = delayProcessor
        } else {
            engine?.release()
        }
        player = null
        activeStation = null
        processorOffset = null
        delayProcessor = null
        if (mutableState.value.active) {
            mutableState.value = mutableState.value.copy(
                active = false,
                selectedStationUrl = null,
                selectedStationName = null,
                loading = false,
                recovering = false,
                offsetMs = 0,
                savedPairOffsetMs = null,
                sync = LiveAudioSyncUiState(),
                statusAr = null,
            )
        }
        refreshMainForcePcm()
    }

    // -- offset / volume / playing ---------------------------------------------

    fun setOffset(offsetMs: Int, fromAutoSync: Boolean = false) {
        if (!mutableState.value.active) return
        if (!fromAutoSync) stopAutoSync()
        val value = offsetMs.coerceIn(-120_000, 120_000)
        processorOffset?.set(LiveSyncBufferPolicy.audioDelayMs(value.toLong()).toInt())
        mutableState.value = mutableState.value.copy(
            offsetMs = value,
            savedPairOffsetMs = value,
            delayCountdownSec = delayCountdownSec(value),
        )
        savePairAdjustment()
    }

    /** When the user pressed pause; its duration becomes offset on resume. */
    private var audioPauseStartedAtMs: Long = 0L

    /**
     * Pause stops the commentary and counts the stopped duration as
     * offset (Ali: «من ادوس إيقاف مؤقت ما يسوي ازاحة»): on resume the
     * elapsed pause is added to the signed offset and saved for the pair.
     */
    fun toggleAudioPaused() {
        if (!mutableState.value.active) return
        val paused = !mutableState.value.audioPaused
        if (paused) {
            audioPauseStartedAtMs = SystemClock.elapsedRealtime()
            player?.volume = 0f
            mutableState.value = mutableState.value.copy(audioPaused = true)
        } else {
            val elapsedMs = (SystemClock.elapsedRealtime() - audioPauseStartedAtMs)
                .coerceAtLeast(0L)
            audioPauseStartedAtMs = 0L
            mutableState.value = mutableState.value.copy(audioPaused = false)
            player?.volume = mutableState.value.volume / 100f
            if (elapsedMs > 0L) {
                setOffset(
                    (mutableState.value.offsetMs + elapsedMs)
                        .coerceIn(-120_000L, 120_000L).toInt(),
                )
            }
        }
    }

    fun setVolume(volume: Int) {
        if (!mutableState.value.active) return
        val value = volume.coerceIn(0, 100)
        if (!mutableState.value.audioPaused) player?.volume = value / 100f
        mutableState.value = mutableState.value.copy(volume = value)
        savePairAdjustment()
    }

    private fun savePairAdjustment() {
        val channel = boundChannelKey ?: return
        val stationUrl = mutableState.value.selectedStationUrl ?: return
        saveLiveExternalAudioPairAdjustment(
            channel,
            stationUrl,
            LiveExternalAudioAdjustment(mutableState.value.offsetMs, mutableState.value.volume),
        )
    }

    /**
     * Apply a policy-accepted measured offset and save it for the pair.
     * [measuredOffsetMs] is the full measured value saved for the pair when a
     * drift correction only steps part of the way there.
     */
    fun applyAutoOffset(offsetMs: Int, measuredOffsetMs: Int = offsetMs): Boolean {
        if (player == null || !mutableState.value.active) return false
        if (!LiveSyncBufferPolicy.offsetInRange(offsetMs.toLong())) return false
        setOffset(offsetMs, fromAutoSync = true)
        if (measuredOffsetMs != offsetMs &&
            LiveSyncBufferPolicy.offsetInRange(measuredOffsetMs.toLong())
        ) {
            val channel = boundChannelKey
            val stationUrl = mutableState.value.selectedStationUrl
            if (channel != null && stationUrl != null) {
                saveLiveExternalAudioPairAdjustment(
                    channel,
                    stationUrl,
                    LiveExternalAudioAdjustment(measuredOffsetMs, mutableState.value.volume),
                )
                mutableState.value = mutableState.value.copy(savedPairOffsetMs = measuredOffsetMs)
            }
        }
        return true
    }

    fun setPlaying(requested: Boolean) {
        playbackRequested = requested
        player?.let { engine ->
            engine.volume = if (mutableState.value.audioPaused) 0f
                else mutableState.value.volume / 100f
            engine.playWhenReady = requested && !lifecyclePaused
        }
        // Warm station stays muted/filling regardless of picture pause.
        warmPlayer?.let { engine ->
            engine.volume = 0f
            engine.playWhenReady = !lifecyclePaused
        }
    }

    fun bufferedSeconds(): Int {
        val engine = player ?: return 0
        return ((engine.bufferedPosition - engine.currentPosition) / 1000)
            .toInt().coerceAtLeast(0)
    }

    private fun delayCountdownSec(offsetMs: Int = mutableState.value.offsetMs): Int {
        if (offsetMs <= 0) return 0
        val filled = delayProcessor?.filledMs() ?: warmProcessor?.filledMs() ?: 0L
        return ((offsetMs - filled).coerceAtLeast(0L) + 999L).div(1000L).toInt()
    }

    private fun startStatusLoop() {
        statusJob?.cancel()
        statusJob = scope.launch {
            while (isActive && mutableState.value.active) {
                val buffered = bufferedSeconds()
                val countdown = delayCountdownSec()
                val current = mutableState.value
                if (current.bufferedSeconds != buffered || current.delayCountdownSec != countdown) {
                    mutableState.value = current.copy(
                        bufferedSeconds = buffered,
                        delayCountdownSec = countdown,
                    )
                }
                delay(1_000)
            }
        }
    }

    // -- fingerprint auto-sync ---------------------------------------------------

    fun toggleAutoSync() {
        if (mutableState.value.sync.enabled) stopAutoSync() else startAutoSync()
    }

    fun startAutoSync() {
        stopAutoSync()
        if (!mutableState.value.active || player == null) {
            mutableState.value = mutableState.value.copy(
                sync = LiveAudioSyncUiState(
                    enabled = false,
                    phase = "failed",
                    rejectionAr = "اختر صوتية خارجية أولًا حتى تشتغل المزامنة التلقائية",
                ),
            )
            return
        }
        mutableState.value = mutableState.value.copy(
            sync = LiveAudioSyncUiState(enabled = true, phase = "collecting"),
            statusAr = null,
        )
        refreshMainForcePcm()
        syncJob = scope.launch { runAutoSync() }
    }

    fun stopAutoSync() {
        val wasEnabled = mutableState.value.sync.enabled
        syncJob?.cancel()
        syncJob = null
        if (wasEnabled || mutableState.value.sync.phase != "off") {
            mutableState.value = mutableState.value.copy(sync = LiveAudioSyncUiState())
        }
    }

    private data class Captures(
        val reference: LiveAudioCaptureSnapshot?,
        val external: LiveAudioCaptureSnapshot?,
        val referenceDiag: LiveAudioCaptureDiagnostic?,
        val externalDiag: LiveAudioCaptureDiagnostic?,
    ) {
        val referenceCapturedMs: Long get() = reference?.capturedMs ?: referenceDiag?.capturedMs ?: 0L
        val externalCapturedMs: Long get() = external?.capturedMs ?: externalDiag?.capturedMs ?: 0L
    }

    private fun captures(now: Long): Captures {
        val sinksNow = allSinks()
        // Prefer a sink with a fresh clock (live player) over a stale sink
        // left by a previous channel/renderer rebuild, whose diagnostic
        // history may be longer but whose snapshot is unusable.
        fun pick(external: Boolean): Pair<LiveAudioCaptureSnapshot?, LiveAudioCaptureDiagnostic?> {
            val candidates = sinksNow.filter { it.external == external }
            val snapshots = candidates.mapNotNull { sink ->
                sink.snapshot(now)?.let { sink to it }
            }
            val bestSnapshot = snapshots.maxByOrNull { it.second.capturedMs }
            if (bestSnapshot != null) {
                return bestSnapshot.second to bestSnapshot.first.diagnostic(now)
            }
            val bestDiagSink = candidates.maxByOrNull { it.diagnostic(now).capturedMs }
            return null to bestDiagSink?.diagnostic(now)
        }
        val (reference, referenceDiag) = pick(external = false)
        val (external, externalDiag) = pick(external = true)
        return Captures(reference, external, referenceDiag, externalDiag)
    }

    private fun updateSync(transform: (LiveAudioSyncUiState) -> LiveAudioSyncUiState) {
        mutableState.value = mutableState.value.copy(sync = transform(mutableState.value.sync))
    }

    private suspend fun runAutoSync() {
        val startedAt = SystemClock.elapsedRealtime()
        var tracking = false
        var verificationPending = false
        var nextCheckAt = 0L
        var lastAnalysisAt = 0L
        while (currentCoroutineContext().isActive && mutableState.value.sync.enabled) {
            if (!mutableState.value.active) {
                updateSync {
                    it.copy(
                        enabled = false,
                        phase = "failed",
                        rejectionAr = "توقفت الصوتية؛ لم تُطبق إزاحة جديدة",
                    )
                }
                return
            }
            val now = SystemClock.elapsedRealtime()
            val cap = withContext(Dispatchers.Default) { captures(now) }
            val captureTargetMs = ExternalAudioSyncPolicy.captureTargetMs(
                cap.referenceCapturedMs, cap.externalCapturedMs,
            )
            val captureTargetSec = (captureTargetMs / 1000L).toInt()
            val extendedCapture = captureTargetMs > ExternalAudioSyncPolicy.CAPTURE_TARGET_MS &&
                !ExternalAudioSyncPolicy.extendedCaptureReady(
                    cap.referenceCapturedMs, cap.externalCapturedMs,
                )
            val refSec = ExternalAudioSyncPolicy.captureProgressSec(cap.referenceCapturedMs, captureTargetMs)
            val extSec = ExternalAudioSyncPolicy.captureProgressSec(cap.externalCapturedMs, captureTargetMs)

            if (tracking) {
                val remainSec = ((nextCheckAt - now) / 1000).toInt().coerceAtLeast(0)
                updateSync {
                    it.copy(
                        enabled = true,
                        phase = if (verificationPending) "verifying" else "tracking",
                        referenceCapturedSec = refSec,
                        externalCapturedSec = extSec,
                        captureTargetSec = captureTargetSec,
                        extendedCapture = extendedCapture,
                        nextCheckSec = remainSec,
                    )
                }
                if (now < nextCheckAt) {
                    delay(1_000)
                    continue
                }
                // Narrow correction (±10 s) first, then 2-minute checks (±5 s).
                val currentOffset = mutableState.value.offsetMs.toLong()
                val checkWindowMs = if (verificationPending) {
                    ExternalAudioSyncPolicy.FIRST_CORRECTION_WINDOW_MS
                } else {
                    ExternalAudioSyncPolicy.VERIFY_WINDOW_MS
                }
                if (cap.reference == null || cap.external == null ||
                    !ExternalAudioSyncPolicy.captureReady(cap.referenceCapturedMs, cap.externalCapturedMs) ||
                    !ExternalAudioSyncPolicy.historySufficientForOffset(
                        cap.referenceCapturedMs, cap.externalCapturedMs, currentOffset,
                    )
                ) {
                    updateSync {
                        it.copy(
                            phase = "tracking",
                            nextCheckSec = 120,
                            rejectionAr = "فحص الدقيقتين: تاريخ الالتقاط لا يكفي بعد؛ الإزاحة بقيت كما هي",
                        )
                    }
                    nextCheckAt = now + ExternalAudioSyncPolicy.QUICK_CHECK_INTERVAL_MS
                    continue
                }
                val clockGap = cap.external.positionMs - cap.reference.positionMs
                val bounds = ExternalAudioSyncPolicy.deltaBoundsForOffsetWindow(
                    clockGap, currentOffset, checkWindowMs,
                )
                val match = withContext(Dispatchers.Default) {
                    AudioFingerprintMatcher.match(
                        cap.reference.samples, cap.external.samples, bounds.first, bounds.last,
                    )
                }
                val target = match?.let {
                    AudioFingerprintMatcher.desiredOffsetMs(
                        cap.reference.positionMs, cap.external.positionMs, it, 0L,
                    )
                }
                val acceptable = match != null && target != null &&
                    ExternalAudioSyncPolicy.correctionAcceptable(match, target) &&
                    abs(target - currentOffset) <= checkWindowMs
                if (!acceptable || match == null || target == null) {
                    // No/weak/out-of-window reading: keep the offset, never zero it.
                    android.util.Log.i(
                        "NuvioAudioSync",
                        "quickCheck no-apply targetMs=$target currentMs=$currentOffset offsetKept=true",
                    )
                    updateSync {
                        it.copy(
                            phase = "tracking",
                            matchPercent = match?.let { m ->
                                (m.correlation.coerceIn(0.0, 1.0) * 100).roundToInt()
                            },
                            rivalMarginPercent = match?.let { m -> (m.margin * 100).roundToInt() },
                            matchedAudioMs = match?.landmarkSpanMs ?: 0,
                            driftMs = target?.minus(currentOffset),
                            nextCheckSec = 120,
                            rejectionAr = "فحص الدقيقتين: لا قراءة موثوقة داخل النافذة؛ الإزاحة بقيت كما هي",
                        )
                    }
                    nextCheckAt = now + if (verificationPending) {
                        30_000L
                    } else {
                        ExternalAudioSyncPolicy.QUICK_CHECK_INTERVAL_MS
                    }
                    continue
                }
                val step = if (verificationPending) {
                    target - currentOffset
                } else {
                    ExternalAudioSyncPolicy.driftStepMs(currentOffset, target)
                }
                applyAutoOffset((currentOffset + step).toInt(), measuredOffsetMs = target.toInt())
                verificationPending = false
                android.util.Log.i(
                    "NuvioAudioSync",
                    "quickCheck applied targetMs=$target driftMs=${target - currentOffset} stepMs=$step",
                )
                updateSync {
                    it.copy(
                        phase = "tracking",
                        matchPercent = (match.correlation.coerceIn(0.0, 1.0) * 100).roundToInt(),
                        diffMs = target,
                        driftMs = target - currentOffset,
                        rivalMarginPercent = (match.margin * 100).roundToInt(),
                        matchedAudioMs = match.landmarkSpanMs,
                        readings = 2,
                        nextCheckSec = 120,
                        rejectionAr = null,
                    )
                }
                nextCheckAt = now + ExternalAudioSyncPolicy.QUICK_CHECK_INTERVAL_MS
                continue
            }

            // Acquisition: hard deadline, explicit failure.
            if (now - startedAt > ExternalAudioSyncPolicy.ACQUISITION_DEADLINE_MS) {
                val reason = mutableState.value.sync.rejectionAr
                    ?: "انتهت مهلة المزامنة بدون قراءة موثوقة؛ لم تُطبق إزاحة"
                android.util.Log.i("NuvioAudioSync", "acquire deadline-failure")
                updateSync {
                    it.copy(
                        enabled = false,
                        phase = "failed",
                        referenceCapturedSec = refSec,
                        externalCapturedSec = extSec,
                        captureTargetSec = captureTargetSec,
                        extendedCapture = extendedCapture,
                        rejectionAr = reason,
                    )
                }
                return
            }

            val ready = cap.reference != null && cap.external != null &&
                ExternalAudioSyncPolicy.captureReady(cap.referenceCapturedMs, cap.externalCapturedMs)
            if (!ready) {
                val noMainCapture = cap.referenceDiag == null
                updateSync {
                    it.copy(
                        enabled = true,
                        phase = "collecting",
                        referenceCapturedSec = refSec,
                        externalCapturedSec = extSec,
                        captureTargetSec = captureTargetSec,
                        extendedCapture = extendedCapture,
                        readings = 0,
                        rejectionAr = if (noMainCapture && now - startedAt > 5_000) {
                            "لا التقاط من القناة بعد؛ المزامنة تحتاج محرك ExoPlayer للقناة (ليس MPV)"
                        } else {
                            it.rejectionAr
                        },
                    )
                }
                delay(1_000)
                continue
            }

            val reference = cap.reference!!
            val external = cap.external!!
            if (now - lastAnalysisAt < 5_000L) {
                delay(1_000)
                continue
            }
            lastAnalysisAt = now
            updateSync {
                it.copy(
                    enabled = true,
                    phase = "analysing",
                    referenceCapturedSec = refSec,
                    externalCapturedSec = extSec,
                    captureTargetSec = captureTargetSec,
                    extendedCapture = extendedCapture,
                )
            }
            val clockGap = external.positionMs - reference.positionMs
            val bounds = ExternalAudioSyncPolicy.deltaBoundsForOffsetWindow(
                clockGap, 0L, ExternalAudioSyncPolicy.SEARCH_RANGE_MS,
            )
            val match = withContext(Dispatchers.Default) {
                AudioFingerprintMatcher.match(
                    reference.samples, external.samples, bounds.first, bounds.last,
                )
            }
            if (!mutableState.value.sync.enabled) return
            val target = match?.let {
                AudioFingerprintMatcher.desiredOffsetMs(reference.positionMs, external.positionMs, it, 0L)
            }
            val acceptable = match != null && target != null &&
                ExternalAudioSyncPolicy.firstReadingAcceptable(match, target)
            android.util.Log.i(
                "NuvioAudioSync",
                "analyse targetMs=$target score=${match?.correlation} margin=${match?.margin} " +
                    "matchedMs=${match?.landmarkSpanMs ?: 0} acceptable=$acceptable",
            )
            if (!acceptable || match == null || target == null) {
                val label = if (match == null || target == null) {
                    "لا تطابق بصمة بين القناة والصوتية؛ لم تُطبق إزاحة"
                } else {
                    ExternalAudioSyncPolicy.rejectionLabel(
                        ExternalAudioSyncPolicy.rejection(match, target),
                    )
                }
                updateSync {
                    it.copy(
                        enabled = true,
                        phase = if (extendedCapture) "collecting-extended" else "collecting",
                        referenceCapturedSec = refSec,
                        externalCapturedSec = extSec,
                        captureTargetSec = captureTargetSec,
                        extendedCapture = extendedCapture,
                        matchPercent = match?.let { m ->
                            (m.correlation.coerceIn(0.0, 1.0) * 100).roundToInt()
                        },
                        rivalMarginPercent = match?.let { m -> (m.margin * 100).roundToInt() },
                        matchedAudioMs = match?.landmarkSpanMs ?: 0,
                        diffMs = target,
                        readings = 0,
                        rejectionAr = label,
                    )
                }
                delay(1_000)
                continue
            }

            // Ali's rule: first clear reading applies at once and is saved for
            // the pair; the narrow correction reading then fixes it if flawed.
            val applied = applyAutoOffset(target.toInt())
            if (!applied) {
                updateSync {
                    it.copy(
                        enabled = false,
                        phase = "failed",
                        rejectionAr = "تعذر تطبيق الإزاحة المقاسة؛ لم تُحفظ",
                    )
                }
                return
            }
            tracking = true
            verificationPending = true
            nextCheckAt = SystemClock.elapsedRealtime() +
                ExternalAudioSyncPolicy.FIRST_CORRECTION_DELAY_MS
            updateSync {
                it.copy(
                    enabled = true,
                    phase = "verifying",
                    referenceCapturedSec = refSec,
                    externalCapturedSec = extSec,
                    captureTargetSec = captureTargetSec,
                    extendedCapture = extendedCapture,
                    matchPercent = (match.correlation.coerceIn(0.0, 1.0) * 100).roundToInt(),
                    diffMs = target,
                    rivalMarginPercent = (match.margin * 100).roundToInt(),
                    matchedAudioMs = match.landmarkSpanMs,
                    readings = 1,
                    nextCheckSec = (ExternalAudioSyncPolicy.FIRST_CORRECTION_DELAY_MS / 1000).toInt(),
                    rejectionAr = "طُبقت أول قراءة؛ قراءة تصحيح ضيقة بعد صوت جديد",
                )
            }
            delay(1_000)
        }
    }
}

@Composable
internal actual fun LiveExternalAudioHost(
    channelKey: String,
    channelName: String,
    playing: Boolean,
    showDialog: Boolean,
    onDismissDialog: () -> Unit,
    onOriginalMuted: (Boolean) -> Unit,
    onStateChange: (LiveExternalAudioUiState) -> Unit,
) {
    val context = LocalContext.current
    val state by LiveExternalAudioSession.state.collectAsState()
    val latestOnOriginalMuted by rememberUpdatedState(onOriginalMuted)
    val latestOnStateChange by rememberUpdatedState(onStateChange)
    val latestPlaying by rememberUpdatedState(playing)

    LaunchedEffect(channelKey) {
        LiveExternalAudioSession.bindChannel(channelKey)
    }
    LaunchedEffect(playing) {
        LiveExternalAudioSession.setPlaying(playing)
    }
    // Original audio is muted exactly while a station is active. An error
    // keeps active=true (silent recovery), so it can never unmute here.
    LaunchedEffect(state.active) {
        latestOnOriginalMuted(state.active)
    }
    LaunchedEffect(state) {
        latestOnStateChange(state)
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // Entering PiP also pauses the activity; commentary must keep
                // playing in the floating window, so only pause outside PiP.
                Lifecycle.Event.ON_PAUSE -> {
                    var wrapped: Context? = context
                    var activity: android.app.Activity? = null
                    while (wrapped != null && activity == null) {
                        activity = wrapped as? android.app.Activity
                        wrapped = (wrapped as? android.content.ContextWrapper)?.baseContext
                    }
                    val inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                        activity?.isInPictureInPictureMode == true
                    if (!inPip) LiveExternalAudioSession.lifecyclePause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    LiveExternalAudioSession.lifecycleResume()
                    LiveExternalAudioSession.setPlaying(latestPlaying)
                }
                Lifecycle.Event.ON_DESTROY -> LiveExternalAudioSession.stopAll("app-destroy")
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(channelKey) {
        onDispose { LiveExternalAudioSession.hostDisposed() }
    }

    if (showDialog) {
        LiveExternalAudioBallDialog(
            state = state,
            onSelectStation = { station -> LiveExternalAudioSession.selectStation(context, station) },
            onOffsetChange = { LiveExternalAudioSession.setOffset(it) },
            onVolumeChange = { LiveExternalAudioSession.setVolume(it) },
            onToggleAudioPaused = { LiveExternalAudioSession.toggleAudioPaused() },
            onToggleAutoSync = { LiveExternalAudioSession.toggleAutoSync() },
            onDismiss = onDismissDialog,
        )
    }
}

@Composable
internal actual fun LiveExternalAudioSectionEffect() {
    DisposableEffect(Unit) {
        LiveExternalAudioSession.sectionEntered()
        onDispose { LiveExternalAudioSession.sectionExited() }
    }
}
