package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import com.nuvio.app.features.livetv.LiveTvChannel

@Composable
internal actual fun LiveExternalAudioPlayer(
    channel: LiveTvChannel?,
    playing: Boolean,
    adjustment: LiveExternalAudioAdjustment,
    onAdvanceApplied: (Boolean) -> Unit,
    onAudible: (Boolean) -> Unit,
    onError: () -> Unit,
) = Unit
