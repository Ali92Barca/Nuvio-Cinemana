package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsRepository

internal fun PlayerScreenRuntime.cachedBuiltinQualities(): List<StreamItem> {
    val provider = activeProviderAddonId?.removePrefix("addon:")?.substringBefore(':')
    if (provider !in setOf("org.nuvio.cinemana.builtin", "org.nuvio.cee")) return emptyList()
    val streams = (sourceStreamsState.groups + PlayerStreamsRepository.episodeStreamsState.value.groups +
        StreamsRepository.uiState.value.groups).flatMap { it.streams }
        .filter { it.addonId.removePrefix("addon:").substringBefore(':') == provider }
    val group = streams.firstOrNull { it.playableDirectUrl == activeSourceUrl }?.behaviorHints?.qualityGroup
        ?: return emptyList()
    return streams.filter { it.behaviorHints.qualityGroup == group && it.playableDirectUrl != null }
        .distinctBy { it.builtinResolution() }
        .sortedByDescending { it.builtinResolution() }
        .filter { it.builtinResolution() > 0 }
}

private val qualityNumber = Regex("""\b(2160|1440|1080|720|576|540|480|360|240)\s*p?\b""", RegexOption.IGNORE_CASE)

internal fun StreamItem.builtinResolution(): Int {
    val text = listOfNotNull(name, title).joinToString(" ")
    return qualityNumber.find(text)?.groupValues?.get(1)?.toIntOrNull()
        ?: if (Regex("""\b4k\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) 2160 else 0
}

internal fun List<StreamItem>.asBuiltinQualityState(source: String): PlayerQualitySelectionState =
    PlayerQualitySelectionState(
        sourceUrl = source,
        variants = mapNotNull { stream ->
            val url = stream.playableDirectUrl ?: return@mapNotNull null
            val height = stream.builtinResolution()
            PlayerQualityVariant(url, "${height}p", null, height, null, "", null, url, url)
        },
    )