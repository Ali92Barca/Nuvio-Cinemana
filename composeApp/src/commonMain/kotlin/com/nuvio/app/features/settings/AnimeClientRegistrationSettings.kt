package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.anime.AnimeTrackingProvider
import com.nuvio.app.features.anime.AnimeTrackingRepository
import com.nuvio.app.features.anime.animeClientId
import com.nuvio.app.features.anime.bundledAnimeClientId
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AnimeClientRegistrationSettings(repository: AnimeTrackingRepository) {
    val provider = repository.animeProvider
    if (bundledAnimeClientId(provider).isNotBlank()) return
    var open by remember(provider) { mutableStateOf(false) }
    val title = stringResource(Res.string.anime_manual_client_title, provider.displayName)
    TextButton(onClick = { open = true }) { Text(title) }
    if (!open) return
    var id by remember(provider) { mutableStateOf(animeClientId(provider)) }
    val callback = repository.redirectUri()
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                Text(stringResource(Res.string.anime_manual_client_details, callback))
                OutlinedTextField(value = id, onValueChange = { id = it.take(160) }, singleLine = true,
                    label = { Text(stringResource(Res.string.anime_manual_client_label)) })
            }
        },
        confirmButton = {
            TextButton(
                enabled = id.trim().matches(Regex("[a-zA-Z0-9_-]{0,150}")),
                onClick = { repository.setManualClientId(id); open = false },
            ) { Text(stringResource(Res.string.anime_manual_client_save)) }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(Res.string.home_trakt_lists_back)) }
        },
    )
}
