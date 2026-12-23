package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.nuvio.app.features.livetv.LiveTvChannel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.seekableTimeRanges
import platform.AVFoundation.status
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.volume
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSURL
import kotlin.time.TimeSource

/**
 * iOS external-audio (commentary station) session.
 *
 * The ball dialog, saved per-pair offset, pause-counts-as-offset and the
 * negative-offset picture delay are the common code, identical to Android.
 * Playback here is an AVPlayer on the station URL: a positive offset delays
 * the commentary by holding it paused for the added amount (HLS keeps the
 * buffered window; on a non-seekable stream the applied delay is then
 * approximate, same limit the mobile picture delay already documents), and
 * shrinking the offset catches up by seeking forward or at 1.04x. Recovery
 * is silent: a stalled station is reloaded from the same URL, the original
 * audio is never restored and the offset is never zeroed by an error — only
 * the user's explicit original-audio choice, a channel change or leaving
 * Live TV does that. The station choice is never saved, never auto-started.
 *
 * Fingerprint auto-sync needs channel-audio capture, which the iOS player
 * bridge does not expose; pressing it shows that reason in Arabic instead
 * of failing silently, and manual adjustment works fully.
 */
@OptIn(ExperimentalForeignApi::class)
private class IosExternalAudioSession {
    var player: AVPlayer? = null
    var station: LiveTvChannel? = null
    var offsetMs: Int = 0
    var volume: Int = 100
    var audioPaused: Boolean = false
    var pauseStartedAt: TimeSource.Monotonic.ValueTimeMark? = null
    var holdJob: Job? = null
    var inSection: Boolean = false
    var parked: Boolean = false

    fun load(url: String) {
        val nsUrl = NSURL.URLWithString(url) ?: return
        val item = AVPlayerItem.playerItemWithURL(nsUrl)
        val existing = player
        if (existing == null) {
            player = AVPlayer.playerWithPlayerItem(item)
        } else {
            existing.replaceCurrentItemWithPlayerItem(item)
        }
        player?.volume = if (parked) 0f else volume / 100f
    }

    fun stopAndZero() {
        holdJob?.cancel(); holdJob = null
        player?.pause()
        player?.replaceCurrentItemWithPlayerItem(null)
        station = null
        offsetMs = 0
        audioPaused = false
        pauseStartedAt = null
        parked = false
    }
}

private val iosExternalAudioSession = IosExternalAudioSession()

@Composable
internal actual fun LiveExternalAudioSectionEffect() {
    DisposableEffect(Unit) {
        iosExternalAudioSession.inSection = true
        onDispose {
            iosExternalAudioSession.inSection = false
            iosExternalAudioSession.stopAndZero()
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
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
    val session = iosExternalAudioSession
    val scope = rememberCoroutineScope()
    var state by remember(channelKey) { mutableStateOf(LiveExternalAudioUiState()) }

    fun publish(next: LiveExternalAudioUiState) {
        state = next
        onStateChange(next)
    }

    fun publishFromSession(
        statusAr: String? = state.statusAr,
        sync: LiveAudioSyncUiState = state.sync,
    ) {
        publish(
            LiveExternalAudioUiState(
                active = session.station != null,
                selectedStationUrl = session.station?.streamUrl,
                selectedStationName = session.station?.name,
                loading = session.station != null &&
                    session.player?.timeControlStatus != AVPlayerTimeControlStatusPlaying &&
                    !session.audioPaused,
                offsetMs = session.offsetMs,
                volume = session.volume,
                audioPaused = session.audioPaused,
                savedPairOffsetMs = session.station?.let {
                    loadLiveExternalAudioPairAdjustment(channelKey, it.streamUrl)?.offsetMs
                },
                sync = sync,
                statusAr = statusAr,
            ),
        )
    }

    fun applyOffset(newOffsetMs: Int) {
        val clamped = newOffsetMs.coerceIn(-120_000, 120_000)
        val delta = clamped - session.offsetMs
        session.offsetMs = clamped
        session.station?.let {
            saveLiveExternalAudioPairAdjustment(
                channelKey, it.streamUrl,
                LiveExternalAudioAdjustment(clamped, session.volume),
            )
        }
        val player = session.player
        if (player != null && session.station != null && !session.audioPaused && delta != 0) {
            session.holdJob?.cancel()
            if (delta > 0) {
                player.pause()
                session.holdJob = scope.launch {
                    delay(delta.toLong())
                    if (!session.audioPaused && session.station != null && !session.parked) {
                        player.play()
                    }
                    publishFromSession()
                }
            } else {
                val ranges = player.currentItem?.seekableTimeRanges
                if (!ranges.isNullOrEmpty()) {
                    val shifted = CMTimeMakeWithSeconds(
                        CMTimeGetSeconds(player.currentTime()) + (-delta) / 1000.0,
                        600,
                    )
                    player.seekToTime(shifted)
                } else {
                    player.rate = 1.04f
                    session.holdJob = scope.launch {
                        delay(-delta * 25L)
                        if (session.station != null) player.rate = 1f
                    }
                }
            }
        }
        publishFromSession()
    }

    fun selectStation(station: LiveTvChannel?) {
        session.holdJob?.cancel()
        if (station == null) {
            session.stopAndZero()
            onOriginalMuted(false)
            publish(LiveExternalAudioUiState())
            return
        }
        val saved = loadLiveExternalAudioPairAdjustment(channelKey, station.streamUrl)
        session.station = station
        session.offsetMs = saved?.offsetMs ?: 0
        session.volume = saved?.volume ?: 100
        session.audioPaused = false
        session.pauseStartedAt = null
        session.parked = false
        onOriginalMuted(true)
        session.load(station.streamUrl)
        if (playing) session.player?.play()
        val initialDelay = session.offsetMs
        if (initialDelay > 0) {
            session.player?.pause()
            session.holdJob = scope.launch {
                delay(initialDelay.toLong())
                if (!session.audioPaused && session.station?.streamUrl == station.streamUrl && !session.parked) {
                    session.player?.play()
                }
                publishFromSession()
            }
        }
        publishFromSession(statusAr = null)
    }

    LaunchedEffect(channelKey, state.selectedStationUrl) {
        val url = state.selectedStationUrl ?: return@LaunchedEffect
        var stalledChecks = 0
        while (true) {
            delay(4_000)
            val player = session.player ?: continue
            if (session.station?.streamUrl != url || session.audioPaused || session.parked || !playing) {
                stalledChecks = 0
                continue
            }
            val failed = player.currentItem?.status == AVPlayerItemStatusFailed
            val stalled = player.timeControlStatus != AVPlayerTimeControlStatusPlaying &&
                session.holdJob?.isActive != true
            if (failed || stalled) {
                stalledChecks++
                if (stalledChecks >= 2) {
                    stalledChecks = 0
                    session.load(url)
                    session.player?.play()
                }
            } else {
                stalledChecks = 0
            }
            publishFromSession()
        }
    }

    LaunchedEffect(playing) {
        val player = session.player ?: return@LaunchedEffect
        if (session.station == null || session.audioPaused || session.parked) return@LaunchedEffect
        if (playing) player.play() else player.pause()
    }

    DisposableEffect(channelKey) {
        onDispose {
            if (session.inSection && session.station != null) {
                session.parked = true
                session.player?.volume = 0f
            }
        }
    }

    if (showDialog) {
        LiveExternalAudioBallDialog(
            state = state,
            onSelectStation = { selectStation(it) },
            onOffsetChange = { applyOffset(it) },
            onVolumeChange = { newVolume ->
                session.volume = newVolume.coerceIn(0, 100)
                if (!session.parked) session.player?.volume = session.volume / 100f
                session.station?.let {
                    saveLiveExternalAudioPairAdjustment(
                        channelKey, it.streamUrl,
                        LiveExternalAudioAdjustment(session.offsetMs, session.volume),
                    )
                }
                publishFromSession()
            },
            onToggleAudioPaused = {
                if (session.station != null) {
                    if (!session.audioPaused) {
                        session.audioPaused = true
                        session.pauseStartedAt = TimeSource.Monotonic.markNow()
                        session.holdJob?.cancel()
                        session.player?.pause()
                        publishFromSession()
                    } else {
                        val stoppedMs = session.pauseStartedAt?.elapsedNow()?.inWholeMilliseconds ?: 0L
                        session.audioPaused = false
                        session.pauseStartedAt = null
                        session.player?.play()
                        if (stoppedMs > 0) {
                            applyOffset(session.offsetMs + stoppedMs.toInt())
                        } else {
                            publishFromSession()
                        }
                    }
                }
            },
            onToggleAutoSync = {
                publishFromSession(
                    sync = LiveAudioSyncUiState(
                        enabled = false,
                        phase = "failed",
                        rejectionAr = "المزامنة التلقائية تحتاج التقاط صوت القناة، ومو متاحة بنسخة الآيفون بعد — عدّل الإزاحة يدوياً أو بزر الإيقاف.",
                    ),
                )
            },
            onDismiss = onDismissDialog,
        )
    }
}
