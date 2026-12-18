package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamSubtitle

internal fun String.isLocalSubtitleUri(): Boolean {
    val trimmed = trim()
    val scheme = trimmed.substringBefore(':', missingDelimiterValue = "")
        .lowercase()
    return when {
        scheme == "file" || scheme == "content" || scheme == "android.resource" -> true
        ':' !in trimmed && trimmed.startsWith("/") -> true
        else -> false
    }
}

internal fun StreamSubtitle.toAddonSubtitle(
    sourceProviderAddonId: String? = null,
    sourceProviderName: String? = null,
): AddonSubtitle = AddonSubtitle(
    id = url,
    url = url,
    language = language,
    display = name?.takeIf { it.isNotBlank() } ?: language,
    // Stream-attached subtitles belong to the playing source (Cinemana/CEE
    // sidecars included); keep that identity so source-matched automatic
    // selection and display pinning can recognize them.
    addonName = sourceProviderName?.takeIf { it.isNotBlank() } ?: name,
    addonId = normalizeSubtitleProviderAddonId(sourceProviderAddonId),
)

internal fun mergeStreamAndAddonSubtitles(
    addonSubtitles: List<AddonSubtitle>,
    streamSubtitles: List<StreamSubtitle>,
    sourceProviderAddonId: String? = null,
    sourceProviderName: String? = null,
): List<AddonSubtitle> {
    val remoteStreamSubtitles = streamSubtitles.filterNot { it.url.isLocalSubtitleUri() }
    if (remoteStreamSubtitles.isEmpty()) return addonSubtitles
    return (remoteStreamSubtitles.map {
        it.toAddonSubtitle(sourceProviderAddonId, sourceProviderName)
    } + addonSubtitles)
        .distinctBy { "${it.id}|${it.url}" }
}
