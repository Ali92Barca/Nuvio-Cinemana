package com.nuvio.app.features.downloads

import androidx.compose.runtime.Composable
import com.nuvio.app.core.i18n.localizedByteUnit
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode

internal const val DownloadTextSeparator = " • "

/**
 * Wraps a left-to-right segment (sizes, percent, speed) in Unicode bidi
 * isolates so it renders in order inside Arabic text instead of the
 * numbers/units interleaving with the Arabic words around them.
 */
internal fun ltrIsolate(text: String): String = "\u2066$text\u2069"

internal val DownloadItem.sizeOnDiskBytes: Long
    get() = if (status == DownloadStatus.Completed) totalBytes ?: downloadedBytes else downloadedBytes

internal val DownloadItem.hasKnownSize: Boolean
    get() = (totalBytes ?: 0L) > 0L

internal fun DownloadItem.posterArtwork(): String? =
    listOf(poster, background, episodeThumbnail).firstOrNull { !it.isNullOrBlank() }

internal fun DownloadItem.landscapeArtwork(): String? =
    listOf(episodeThumbnail, background, poster).firstOrNull { !it.isNullOrBlank() }

/** Queued (not yet prepared) episodes show their artwork from creation. */
internal fun PendingEpisodeDownload.landscapeArtwork(): String? =
    listOf(episodeThumbnail, background, poster).firstOrNull { !it.isNullOrBlank() }

internal fun DownloadItem.episodeCode(): String? =
    if (isEpisode) localizedSeasonEpisodeCode(seasonNumber, episodeNumber) else null

internal fun DownloadItem.episodeLabel(): String? {
    val code = episodeCode() ?: return null
    return listOfNotNull(code, episodeTitle?.trim()?.takeIf { it.isNotBlank() })
        .joinToString(DownloadTextSeparator)
}

internal fun DownloadItem.episodeDisplayTitle(): String =
    listOfNotNull(
        localizedSeasonEpisodeCode(seasonNumber = null, episodeNumber = episodeNumber),
        episodeTitle?.trim()?.takeIf { it.isNotBlank() },
    ).joinToString(DownloadTextSeparator).ifBlank { title }

@Composable
internal fun formatTimeLeft(remainingMs: Long): String {
    val totalMinutes = (remainingMs / 60_000L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "$hours ساعة و$minutes دقيقة"
        hours > 0L -> "$hours ساعة"
        else -> "$minutes دقيقة"
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 ${localizedByteUnit("B")}"
    val kib = 1024.0
    val mib = kib * 1024.0
    val gib = mib * 1024.0
    val value = bytes.toDouble()
    return when {
        value >= gib -> "${((value / gib) * 10.0).toInt() / 10.0} ${localizedByteUnit("GB")}"
        value >= mib -> "${((value / mib) * 10.0).toInt() / 10.0} ${localizedByteUnit("MB")}"
        value >= kib -> "${((value / kib) * 10.0).toInt() / 10.0} ${localizedByteUnit("KB")}"
        else -> "$bytes ${localizedByteUnit("B")}"
    }
}
