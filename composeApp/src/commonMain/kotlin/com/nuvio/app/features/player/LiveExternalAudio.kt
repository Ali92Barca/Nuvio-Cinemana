package com.nuvio.app.features.player

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.nuvio.app.features.livetv.LiveTvChannel
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.livetv.parseM3uPlaylist
import com.nuvio.app.features.settings.NuvioEnhancedBackupFileBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val audioPlaylistKey = "external_audio_m3u"

internal data class LiveExternalAudioAdjustment(val offsetMs: Int = 0, val volume: Int = 100)

internal fun loadLiveAudioAdjustment(channelKey: String): LiveExternalAudioAdjustment {
    val value = LiveTvStorage.loadXtreamCatalogPreference("audio_adjust_" + channelKey.hashCode()).orEmpty()
    return LiveExternalAudioAdjustment(
        value.substringBefore(',').toIntOrNull()?.coerceIn(-120_000, 120_000) ?: 0,
        value.substringAfter(',').toIntOrNull()?.coerceIn(0, 100) ?: 100,
    )
}

internal fun saveLiveAudioAdjustment(channelKey: String, value: LiveExternalAudioAdjustment) =
    LiveTvStorage.saveXtreamCatalogPreference(
        "audio_adjust_" + channelKey.hashCode(),
        value.offsetMs.toString() + "," + value.volume,
    )

@Composable
internal fun LiveExternalAudioSettings() {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var hasPlaylist by remember {
        mutableStateOf(!LiveTvStorage.loadXtreamCatalogPreference(audioPlaylistKey).isNullOrBlank())
    }
    TextButton(onClick = {
        NuvioEnhancedBackupFileBridge.importBackup { result ->
            scope.launch {
                result.onSuccess { playlist ->
                    val channels = withContext(Dispatchers.Default) { parseM3uPlaylist(playlist) }
                    if (channels.isEmpty() || playlist.lineSequence().any { it.startsWith("#EXT-X-") }) {
                        status = "Select an M3U list of external audio sources."
                    } else {
                        LiveTvStorage.saveXtreamCatalogPreference(audioPlaylistKey, playlist)
                        hasPlaylist = true
                        status = "Imported " + channels.size + " audio sources"
                    }
                }.onFailure { status = "Could not read the audio playlist." }
            }
        }
    }) { Text("Import external audio playlist") }
    if (hasPlaylist) {
        TextButton(onClick = {
            LiveTvStorage.saveXtreamCatalogPreference(audioPlaylistKey, "")
            hasPlaylist = false
            status = ""
        }) { Text("Remove audio playlist") }
    }
    if (status.isNotEmpty()) Text(status)
}

@Composable
internal fun LiveExternalAudioPicker(
    selected: LiveTvChannel?,
    adjustment: LiveExternalAudioAdjustment,
    unappliedAdvance: Boolean,
    onAdjustment: (LiveExternalAudioAdjustment) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (LiveTvChannel?) -> Unit,
) {
    var entries by remember { mutableStateOf<List<LiveTvChannel>?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        entries = withContext(Dispatchers.Default) {
            parseM3uPlaylist(LiveTvStorage.loadXtreamCatalogPreference(audioPlaylistKey).orEmpty())
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("External audio") },
        text = {
            LazyColumn {
                item { TextButton(onClick = { onSelect(null) }) { Text("Original audio") } }
                if (selected != null) {
                    item {
                        Text("Audio offset: " + adjustment.offsetMs + " ms")
                        if (unappliedAdvance) Text("Audio advance needs a seekable buffer.")
                        Row {
                            for (step in listOf(-5_000, -100, 100, 5_000)) {
                                TextButton(onClick = {
                                    onAdjustment(adjustment.copy(
                                        offsetMs = (adjustment.offsetMs + step).coerceIn(-120_000, 120_000),
                                    ))
                                }) { Text(if (step > 0) "+$step" else step.toString()) }
                            }
                        }
                        TextButton(onClick = { onAdjustment(adjustment.copy(offsetMs = 0)) }) { Text("Reset offset") }
                        Row {
                            TextButton(onClick = {
                                onAdjustment(adjustment.copy(volume = (adjustment.volume - 5).coerceAtLeast(0)))
                            }) { Text("−") }
                            Text("Volume " + adjustment.volume + "%")
                            TextButton(onClick = {
                                onAdjustment(adjustment.copy(volume = (adjustment.volume + 5).coerceAtMost(100)))
                            }) { Text("+") }
                        }
                    }
                }
                val channels = entries
                if (channels == null) {
                    item { Text("Loading audio sources…") }
                } else if (channels.isEmpty()) {
                    item { Text("Import an audio playlist in Live TV settings.") }
                } else {
                    items(channels, key = { it.id }) { channel ->
                        TextButton(onClick = { onSelect(channel) }) {
                            Text(if (channel == selected) "✓ " + channel.name else channel.name)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
internal expect fun LiveExternalAudioPlayer(
    channel: LiveTvChannel?,
    playing: Boolean,
    adjustment: LiveExternalAudioAdjustment,
    onAdvanceApplied: (Boolean) -> Unit,
    onAudible: (Boolean) -> Unit,
    onError: () -> Unit,
)
