package com.nuvio.app.features.mdblist

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.home.MetaPreview
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MdbListHomeBrowser(profile: Int, padding: Dp, onPosterClick: ((MetaPreview) -> Unit)?) {
    val settings by remember {
        MdbListSettingsRepository.ensureLoaded()
        MdbListSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    val apiKey = settings.apiKey.takeIf { it.isNotBlank() } ?: return
    var open by remember(profile, apiKey) { mutableStateOf(false) }
    val title = stringResource(Res.string.home_mdblist_lists)
    TextButton(modifier = Modifier.padding(horizontal = padding), onClick = { open = true }) { Text(title) }
    if (!open) return
    val client = remember(profile, apiKey) { MdbListBrowseClient(apiKey) }
    val watchlistLabel = stringResource(Res.string.home_mdblist_watchlist)
    val lists by produceState<List<MdbBrowseList>?>(null, client) {
        value = listOf(MdbBrowseList(null, watchlistLabel)) + client.lists()
    }
    var selected by remember(client) { mutableStateOf<MdbBrowseList?>(null) }
    var visited by remember(client, selected) { mutableStateOf(listOf<MdbBrowseCursor?>(null)) }
    val cursor = visited.last()
    val page by key(client, selected, cursor) {
        produceState<MdbBrowsePage?>(null) {
            value = selected?.let { client.page(it, cursor) } ?: MdbBrowsePage(emptyList(), null)
        }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(selected?.name ?: title) },
        text = {
            key(selected, cursor) {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    when {
                        selected == null && lists == null || selected != null && page == null -> CircularProgressIndicator()
                        selected == null -> lists.orEmpty().forEach { list ->
                            TextButton(onClick = { selected = list }) { Text(list.name) }
                        }
                        else -> {
                            val items = page?.items.orEmpty()
                            if (items.isEmpty()) Text(stringResource(Res.string.home_mdblist_empty))
                            items.forEach { item ->
                                TextButton(enabled = onPosterClick != null, onClick = {
                                    open = false
                                    onPosterClick?.invoke(item)
                                }) { Text(item.name) }
                            }
                            if (visited.size > 1) TextButton(onClick = { visited = visited.dropLast(1) }) { Text("‹") }
                            page?.next?.takeUnless { it in visited }?.let { next ->
                                TextButton(onClick = { visited = visited + next }) { Text("›") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (selected == null) open = false else selected = null }) {
                Text(stringResource(Res.string.home_trakt_lists_back))
            }
        },
    )
}
