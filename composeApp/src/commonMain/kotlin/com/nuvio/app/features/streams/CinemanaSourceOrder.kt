package com.nuvio.app.features.streams

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.nuvio.app.features.downloads.DownloadsRepository

internal const val DOWNLOAD_SOURCE_ID = "local:nuvio-downloads"

internal fun sourcePriority(addonId: String): Int = when {
    addonId == DOWNLOAD_SOURCE_ID -> 0
    addonId.removePrefix("addon:").substringBefore(':') == "org.nuvio.cinemana.builtin" -> 1
    addonId.removePrefix("addon:").substringBefore(':') == "org.nuvio.cee" -> 2
    else -> 3
}

@Composable
internal fun orderedSourcesWithDownload(
    state: StreamsUiState,
    parentId: String,
    videoId: String?,
    season: Int?,
    episode: Int?,
    downloadLabel: String,
    pinnedSourceIds: List<String> = emptyList(),
): StreamsUiState {
    val downloads = remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsState().value
    val local = remember(downloads.items, parentId, videoId, season, episode, downloadLabel) {
        DownloadsRepository.findPlayableDownload(parentId, season, episode, videoId)?.let { item ->
            val uri = DownloadsRepository.playableLocalFileUri(item) ?: return@let null
            AddonStreamGroup(
                addonName = downloadLabel,
                addonId = DOWNLOAD_SOURCE_ID,
                streams = listOf(StreamItem(
                    name = item.streamTitle.ifBlank { downloadLabel },
                    description = item.streamSubtitle,
                    url = uri,
                    addonName = downloadLabel,
                    addonId = DOWNLOAD_SOURCE_ID,
                    externalSubtitles = item.externalSubtitles.filter {
                        it.url.startsWith("file:") || it.url.startsWith("content:")
                    },
                )),
            )
        }
    }
    return state.copy(
        groups = (listOfNotNull(local) + state.groups).withPinnedGroupsFirst(pinnedSourceIds),
        selectedFilter = state.selectedFilter.takeUnless { it == DOWNLOAD_SOURCE_ID && local == null },
    )
}
internal fun List<AddonStreamGroup>.withPinnedGroupsFirst(pinnedSourceIds: List<String>): List<AddonStreamGroup> {
    if (pinnedSourceIds.isEmpty()) return sortedBy { sourcePriority(it.addonId) }
    val pinnedOrder = pinnedSourceIds
        .mapIndexed { index, sourceId -> sourceId to index }
        .toMap()
    return withIndex()
        .sortedWith(
            compareBy<IndexedValue<AddonStreamGroup>> { sourcePriority(it.value.addonId) }.thenBy { indexedGroup ->
                pinnedOrder[indexedGroup.value.addonId] ?: Int.MAX_VALUE
            }.thenBy { indexedGroup -> indexedGroup.index },
        )
        .map { indexedGroup -> indexedGroup.value }
}
