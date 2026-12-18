package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.nuvio.app.features.livetv.LiveTvChannel

@Composable
internal actual fun LiveExternalAudioPlayer(
    channel: LiveTvChannel?,
    playing: Boolean,
    adjustment: LiveExternalAudioAdjustment,
    onAdvanceApplied: (Boolean) -> Unit,
    onAudible: (Boolean) -> Unit,
    onError: () -> Unit,
) {
    if (channel == null) return
    val context = LocalContext.current
    val currentOnError by rememberUpdatedState(onError)
    var player by remember(channel) { mutableStateOf<ExoPlayer?>(null) }
    var audible by remember(channel) { mutableStateOf(false) }
    var audioReady by remember(channel) { mutableStateOf(false) }
    var appliedAdvance by remember(channel) { mutableStateOf(0L) }
    val offset = remember(channel) { AtomicInteger(adjustment.offsetMs) }
    DisposableEffect(context, channel) {
        val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(channel.headers)
        val processor = ExternalAudioDelayProcessor(offset::get)
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
        }
        val audio = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .build()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                audioReady = playbackState == Player.STATE_READY
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                audible = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) {
                audible = false
                currentOnError()
            }
        }
        audio.trackSelectionParameters = audio.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        audio.addListener(listener)
        audio.setMediaItem(playbackMediaItemFromUrl(channel.streamUrl, streamType = channel.streamType))
        audio.prepare()
        player = audio
        onDispose {
            audio.removeListener(listener)
            audio.release()
        }
    }
    LaunchedEffect(player, adjustment.volume) {
        player?.volume = adjustment.volume / 100f
    }
    LaunchedEffect(player, audioReady, adjustment.offsetMs) {
        offset.set(adjustment.offsetMs)
        val engine = player ?: return@LaunchedEffect
        if (!audioReady) return@LaunchedEffect
        val requested = (-adjustment.offsetMs).coerceAtLeast(0).toLong()
        val difference = requested - appliedAdvance
        if (difference == 0L) {
            onAdvanceApplied(true)
        } else if (engine.isCurrentMediaItemSeekable && engine.duration > 0) {
            val current = engine.currentPosition
            val target = (current + difference).coerceIn(0L, (engine.duration - 500).coerceAtLeast(0))
            appliedAdvance += target - current
            if (target != current) engine.seekTo(target)
            onAdvanceApplied(appliedAdvance == requested)
        } else {
            onAdvanceApplied(false)
        }
    }
    LaunchedEffect(player, playing) {
        player?.playWhenReady = playing
    }
    DisposableEffect(channel, audible, onAudible) {
        onAudible(audible)
        onDispose { onAudible(false) }
    }
}
