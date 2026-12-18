package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.SubtitleAddonRequest
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.serialization.Serializable
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_enqueue_missing_url
import nuvio.composeapp.generated.resources.downloads_enqueue_p2p_disabled
import nuvio.composeapp.generated.resources.downloads_enqueue_replaced
import nuvio.composeapp.generated.resources.downloads_enqueue_started
import nuvio.composeapp.generated.resources.downloads_enqueue_unsupported_format
import org.jetbrains.compose.resources.getString

@Serializable
enum class DownloadStatus {
    Downloading,
    Waiting,
    Paused,
    Completed,
    Failed,
}

/** How a batch of multi-episode downloads is started. */
@Serializable
enum class DownloadQueueMode {
    /** Start every selected episode download immediately and concurrently. */
    AllAtOnce,

    /** Start downloads sequentially: the next one begins after the previous finishes. */
    OneAtATime,
}

/** Preferred quality used by the automatic multi-episode source selection. */
enum class DownloadPreferredQuality(val resolution: Int?) {
    Best(null),
    Q2160(2160),
    Q1080(1080),
    Q720(720),
    Q480(480),
    Q360(360),
}

@Serializable
enum class PendingSourceSearchStatus {
    Searching,
    Expired,
}

/**
 * A selected episode whose chosen provider and quality are temporarily unavailable.
 * The source identity is deliberately persisted without signed URLs or request headers.
 */
@Serializable
data class PendingEpisodeDownload(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val episodeOverview: String? = null,
    val providerName: String,
    val providerAddonId: String,
    val providerManifestUrl: String? = null,
    val qualityKey: String,
    val createdAtEpochMs: Long,
    val nextAttemptAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val attemptCount: Int = 0,
    val manualChoicePrompted: Boolean = false,
    val status: PendingSourceSearchStatus = PendingSourceSearchStatus.Searching,
) {
    val logicalContentKey: String
        get() = downloadLogicalContentKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )
}

@Serializable
data class DownloadItem(
    val id: String,
    val contentType: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val videoId: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val episodeOverview: String? = null,
    val streamTitle: String,
    val streamSubtitle: String? = null,
    val providerName: String,
    val providerAddonId: String? = null,
    val sourceUrl: String,
    val sourceHeaders: Map<String, String> = emptyMap(),
    val sourceResponseHeaders: Map<String, String> = emptyMap(),
    val torrentSource: DownloadTorrentSource? = null,
    val subtitleRequests: List<SubtitleAddonRequest> = emptyList(),
    val sourceSubtitles: List<StreamSubtitle> = emptyList(),
    val localFileUri: String? = null,
    val fileName: String,
    val status: DownloadStatus,
    val queueMode: DownloadQueueMode = DownloadQueueMode.AllAtOnce,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val expectedBytes: Long? = null,
    val externalSubtitles: List<StreamSubtitle> = emptyList(),
    val errorMessage: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    val isEpisode: Boolean
        get() = seasonNumber != null && episodeNumber != null

    val isPlayable: Boolean
        get() = status == DownloadStatus.Completed && !localFileUri.isNullOrBlank()

    val displaySubtitle: String
        get() = episodeTitle.orEmpty()

    val progressFraction: Float
        get() {
            val total = totalBytes?.takeIf { it > 0L } ?: return 0f
            return (downloadedBytes.toDouble() / total.toDouble())
                .toFloat()
                .coerceIn(0f, 1f)
        }

    val logicalContentKey: String
        get() = if (isEpisode) {
            "${parentMetaId.trim()}|${seasonNumber ?: -1}|${episodeNumber ?: -1}"
        } else {
            "${parentMetaId.trim()}|movie"
        }
}

data class DownloadsUiState(
    val items: List<DownloadItem> = emptyList(),
    val pendingSourceSearches: List<PendingEpisodeDownload> = emptyList(),
) {
    val activeSourceSearches: List<PendingEpisodeDownload>
        get() = pendingSourceSearches.filter { it.status == PendingSourceSearchStatus.Searching }

    val activeItems: List<DownloadItem>
        get() = items.filter { it.status != DownloadStatus.Completed }

    val completedItems: List<DownloadItem>
        get() = items.filter { it.status == DownloadStatus.Completed }
}

@Serializable
data class DownloadTorrentSource(
    val infoHash: String,
    val fileIdx: Int? = null,
    val filename: String? = null,
    val trackers: List<String> = emptyList(),
)

enum class DownloadEnqueueResult {
    Started,
    Replaced,
    MissingUrl,
    UnsupportedFormat,
    P2pDisabled;

    fun toastMessage(): String = runBlocking {
        when (this@DownloadEnqueueResult) {
            Started -> getString(Res.string.downloads_enqueue_started)
            Replaced -> getString(Res.string.downloads_enqueue_replaced)
            MissingUrl -> getString(Res.string.downloads_enqueue_missing_url)
            UnsupportedFormat -> getString(Res.string.downloads_enqueue_unsupported_format)
            P2pDisabled -> getString(Res.string.downloads_enqueue_p2p_disabled)
        }
    }
}

internal fun List<DownloadItem>.sortedForSeriesDownloads(): List<DownloadItem> =
    sortedWith(downloadSeriesEpisodeComparator)

internal val downloadSeriesEpisodeComparator: Comparator<DownloadItem> =
    compareBy<DownloadItem> { it.seasonNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeTitle?.trim().orEmpty().lowercase() }
        .thenBy { it.title.trim().lowercase() }
        .thenBy { it.id }

data class PendingShowGroup(
    val parentMetaId: String,
    val parentMetaType: String,
    val title: String,
    val logo: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val searches: List<PendingEpisodeDownload>,
) {
    val contentType: String
        get() = searches.firstOrNull()?.contentType ?: "movie"
}

fun List<PendingEpisodeDownload>.groupByShow(): List<PendingShowGroup> =
    groupBy { it.parentMetaId }
        .map { (showId, searches) ->
            val first = searches.first()
            PendingShowGroup(
                parentMetaId = showId,
                parentMetaType = first.parentMetaType,
                title = first.title,
                logo = first.logo,
                poster = first.poster,
                background = first.background,
                searches = searches.sortedWith(pendingEpisodeComparator),
            )
        }
        .sortedBy { it.title.lowercase() }

internal val pendingEpisodeComparator: Comparator<PendingEpisodeDownload> =
    compareBy<PendingEpisodeDownload> { it.seasonNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
        .thenBy { it.episodeTitle?.trim().orEmpty().lowercase() }
        .thenBy { it.title.trim().lowercase() }
        .thenBy { it.id }

internal fun downloadLogicalContentKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String {
    val season = seasonNumber?.takeIf { it > 0 }
    val episode = episodeNumber?.takeIf { it > 0 }
    return if (season != null || episode != null) {
        "${parentMetaId.trim()}|${season ?: -1}|${episode ?: -1}"
    } else {
        "${parentMetaId.trim()}|movie"
    }
}
