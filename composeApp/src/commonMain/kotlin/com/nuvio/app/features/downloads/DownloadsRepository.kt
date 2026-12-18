package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.runBlocking
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

object DownloadsRepository {
    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    private val stateLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val subtitleRetries = mutableSetOf<String>()
    private val subtitleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var hasLoaded = false
    private var nextDownloadOrdinal = 0L

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        DownloadsExternalFolderPlatform.onProfileChanged()
        loadFromDisk()
    }

    fun markCompletedSeen() {
        _hasUnseenCompleted.value = false
    }

    fun clearLocalState() {
        activeHandles.values.forEach(DownloadsTaskHandle::cancel)
        activeHandles.clear()
        hasLoaded = false
        _hasUnseenCompleted.value = false
        _uiState.value = DownloadsUiState()
        notifyLiveStatusPlatform()
    }

    fun findPlayableDownloadByVideoId(videoId: String?): DownloadItem? {
        ensureLoaded()
        val normalizedVideoId = videoId?.trim().orEmpty()
        if (normalizedVideoId.isBlank()) return null
        return _uiState.value.items.firstOrNull { item ->
            item.videoId == normalizedVideoId && item.hasPlayableLocalFile()
        }
    }

    fun findPlayableDownload(
        parentMetaId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        videoId: String? = null,
    ): DownloadItem? {
        ensureLoaded()
        val items = _uiState.value.items
        val normalizedParentMetaId = parentMetaId.trim()

        findPlayableDownloadByVideoId(videoId)?.let { return it }

        return if (seasonNumber != null && episodeNumber != null) {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == seasonNumber &&
                    item.episodeNumber == episodeNumber &&
                    item.hasPlayableLocalFile()
            }
        } else {
            items.firstOrNull { item ->
                item.parentMetaId == normalizedParentMetaId &&
                    item.seasonNumber == null &&
                    item.episodeNumber == null &&
                    item.hasPlayableLocalFile()
            }
        }
    }

    fun playableLocalFileUri(item: DownloadItem): String? {
        ensureLoaded()
        if (item.status != DownloadStatus.Completed) return null
        val resolvedUri = DownloadsPlatformDownloader.resolveLocalFileUri(
            localFileUri = item.localFileUri,
            destinationFileName = item.fileName,
        ) ?: return null

        if (resolvedUri != item.localFileUri) {
            mutateItem(item.id) { current ->
                if (current.fileName == item.fileName) {
                    current.copy(
                        localFileUri = resolvedUri,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    current
                }
            }
        }

        return resolvedUri
    }

    fun enqueueFromStream(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        episodeOverview: String? = null,
        stream: StreamItem,
        queueMode: DownloadQueueMode = DownloadQueueMode.AllAtOnce,
        selectedExternalSubtitle: StreamSubtitle? = null,
        subtitleSelectionMade: Boolean = false,
    ): DownloadEnqueueResult {
        ensureLoaded()

        val directUrl = stream.playableDirectUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val torrentSource = if (directUrl == null) {
            val infoHash = stream.p2pInfoHash ?: return DownloadEnqueueResult.MissingUrl
            if (!P2pSettingsRepository.isVisible) {
                return DownloadEnqueueResult.UnsupportedFormat
            }
            P2pSettingsRepository.ensureLoaded()
            if (!P2pSettingsRepository.uiState.value.p2pEnabled) {
                return DownloadEnqueueResult.P2pDisabled
            }
            DownloadTorrentSource(
                infoHash = infoHash,
                fileIdx = stream.p2pFileIdx,
                filename = stream.behaviorHints.filename,
                trackers = stream.p2pTrackers,
            )
        } else {
            null
        }
        val sourceUrl = directUrl
            ?: torrentSource?.let { buildP2pMagnetUri(it.infoHash, it.trackers) }
            ?: return DownloadEnqueueResult.MissingUrl

        // A ClearKey file would be stored encrypted, with no keys to play it back.
        if ((torrentSource == null && !sourceUrl.isSupportedDownloadUrl()) || stream.behaviorHints.clearKeys != null) {
            return DownloadEnqueueResult.UnsupportedFormat
        }

        val now = DownloadsClock.nowEpochMs()
        val logicalKey = buildLogicalKey(
            parentMetaId = parentMetaId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
        )

        var replacedExisting = false
        val currentItems = _uiState.value.items.toMutableList()
        val existing = currentItems.firstOrNull { it.logicalContentKey == logicalKey }
        if (existing != null) {
            replacedExisting = true
            activeHandles.remove(existing.id)?.cancel()
            DownloadsPlatformDownloader.removeFile(playableLocalFileUri(existing) ?: existing.localFileUri)
            DownloadsPlatformDownloader.removePartialFile(existing.fileName)
            currentItems.removeAll { it.id == existing.id }
        }

        val downloadId = nextDownloadId(now)
        val fileName = uniqueDownloadRelativePath(
            buildDownloadRelativePath(
                title = title,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                fallbackTitle = stream.streamLabel,
                sourceUrl = sourceUrl,
                sourceFileName = stream.behaviorHints.filename,
            ),
            currentItems.map { it.fileName },
        )

        val item = DownloadItem(
            id = downloadId,
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            videoId = videoId,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            episodeOverview = episodeOverview,
            streamTitle = stream.streamLabel,
            streamSubtitle = stream.streamSubtitle,
            providerName = stream.addonName,
            providerAddonId = stream.addonId,
            sourceUrl = sourceUrl,
            sourceHeaders = sanitizeRequestHeaders(stream.behaviorHints.proxyHeaders?.request),
            sourceResponseHeaders = sanitizeResponseHeaders(stream.behaviorHints.proxyHeaders?.response),
            torrentSource = torrentSource,
            // When the user already picked a subtitle in the download
            // picker (including "without external subtitle"), do not fetch
            // every add-on subtitle again during prepare: only the stream's
            // own subtitles plus the picked one are saved.
            subtitleRequests = if (subtitleSelectionMade) {
                emptyList()
            } else {
                addonSubtitleRequests(
                    type = contentType,
                    videoId = videoId,
                    extras = SubtitleRequestExtras.from(stream.behaviorHints, sourceUrl),
                )
            },
            sourceSubtitles = (listOfNotNull(selectedExternalSubtitle) + stream.externalSubtitles)
                .distinctBy { it.url },
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Waiting,
            queueMode = queueMode,
            downloadedBytes = 0L,
            totalBytes = null,
            expectedBytes = stream.behaviorHints.videoSize?.takeIf { it > 0L },
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

        val shouldStartNow = queueMode == DownloadQueueMode.AllAtOnce ||
            currentItems.none { it.status == DownloadStatus.Downloading }
        val admitted = item.copy(
            status = if (shouldStartNow) DownloadStatus.Downloading else DownloadStatus.Waiting,
        )
        currentItems.add(0, admitted)
        publish(currentItems)
        persist()
        if (shouldStartNow) {
            startDownload(admitted)
        }

        return if (replacedExisting) {
            DownloadEnqueueResult.Replaced
        } else {
            DownloadEnqueueResult.Started
        }
    }


    fun queuePendingSourceSearch(
        contentType: String,
        videoId: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        seasonNumber: Int?,
        episodeNumber: Int?,
        episodeTitle: String?,
        episodeThumbnail: String?,
        episodeOverview: String?,
        providerName: String,
        providerAddonId: String,
        providerManifestUrl: String?,
        qualityKey: String,
    ): PendingEpisodeDownload {
        ensureLoaded()
        val now = DownloadsClock.nowEpochMs()
        val logicalKey = downloadLogicalContentKey(parentMetaId, seasonNumber, episodeNumber)
        val pending = PendingEpisodeDownload(
            id = "source_${nextDownloadId(now)}",
            contentType = contentType,
            videoId = videoId,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            episodeThumbnail = episodeThumbnail,
            episodeOverview = episodeOverview,
            providerName = providerName,
            providerAddonId = providerAddonId,
            providerManifestUrl = providerManifestUrl,
            qualityKey = qualityKey,
            createdAtEpochMs = now,
            nextAttemptAtEpochMs = now + SOURCE_SEARCH_RETRY_DELAYS_MS.first(),
            expiresAtEpochMs = now + SOURCE_SEARCH_MAX_AGE_MS,
        )
        val existing = _uiState.value.pendingSourceSearches
            .filterNot { it.logicalContentKey == logicalKey }
        publish(
            items = _uiState.value.items,
            pendingSourceSearches = listOf(pending) + existing,
        )
        persist()
        PendingDownloadSourceSearchPlatform.schedule(pending)
        return pending
    }

    fun pendingSourceSearch(searchId: String): PendingEpisodeDownload? {
        ensureLoaded()
        return _uiState.value.pendingSourceSearches.firstOrNull { it.id == searchId }
    }

    fun pendingSourceSearchesForShow(parentMetaId: String): List<PendingEpisodeDownload> {
        ensureLoaded()
        return _uiState.value.pendingSourceSearches.filter { it.parentMetaId == parentMetaId }
    }

    fun updatePendingSourceSearch(search: PendingEpisodeDownload) {
        ensureLoaded()
        val updated = _uiState.value.pendingSourceSearches.map { current ->
            if (current.id == search.id) search else current
        }
        publish(items = _uiState.value.items, pendingSourceSearches = updated)
        persist()
        if (search.status == PendingSourceSearchStatus.Searching) {
            PendingDownloadSourceSearchPlatform.schedule(search)
        } else {
            PendingDownloadSourceSearchPlatform.cancel(search.id)
        }
    }

    fun removePendingSourceSearch(searchId: String) {
        ensureLoaded()
        val updated = _uiState.value.pendingSourceSearches.filterNot { it.id == searchId }
        if (updated.size == _uiState.value.pendingSourceSearches.size) return
        publish(items = _uiState.value.items, pendingSourceSearches = updated)
        persist()
        PendingDownloadSourceSearchPlatform.cancel(searchId)
    }

    fun removePendingSourceSearchForContent(logicalContentKey: String) {
        ensureLoaded()
        val searchId = _uiState.value.pendingSourceSearches
            .firstOrNull { it.logicalContentKey == logicalContentKey }
            ?.id
            ?: return
        removePendingSourceSearch(searchId)
    }

    fun markPendingSourceSearchPrompted(searchIds: Collection<String>) {
        ensureLoaded()
        val ids = searchIds.toSet()
        if (ids.isEmpty()) return
        val updated = _uiState.value.pendingSourceSearches.map { search ->
            if (search.id in ids) search.copy(manualChoicePrompted = true) else search
        }
        publish(items = _uiState.value.items, pendingSourceSearches = updated)
        persist()
    }

    private fun normalizeCompletedLocalFileUri(item: DownloadItem): DownloadItem {
        if (item.status != DownloadStatus.Completed) return item
        val resolved = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) ?: return item
        return if (resolved != item.localFileUri) item.copy(localFileUri = resolved) else item
    }

    fun pauseDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Downloading && item.status != DownloadStatus.Waiting) return

        activeHandles.remove(downloadId)?.cancel()
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Paused,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
        }
        promoteWaitingDownload()
    }

    fun pauseActiveDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Downloading }
            .map { it.id }
            .forEach(::pauseDownload)
    }

    fun resumePausedDownloads() {
        ensureLoaded()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused }
            .map { it.id }
            .forEach(::resumeDownload)
    }

    fun resumeDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed) return

        val anyActive = _uiState.value.items.any {
            it.id != downloadId && it.status == DownloadStatus.Downloading
        }
        val resumeImmediately = item.queueMode != DownloadQueueMode.OneAtATime || !anyActive
        val reset = item.copy(
            status = if (resumeImmediately) DownloadStatus.Downloading else DownloadStatus.Waiting,
            errorMessage = null,
            localFileUri = null,
            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
        )

        replaceItem(reset)
        persist()
        if (resumeImmediately) {
            startDownload(reset)
        }
    }

    fun retryDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId }
        if (item?.status == DownloadStatus.Completed) {
            // The video is already saved; retry only the subtitles that
            // prepare could not save (manifest left incomplete).
            if (!synchronized(stateLock) { subtitleRetries.add(downloadId) }) return
            subtitleScope.launch {
                try {
                    val localUri = playableLocalFileUri(item) ?: item.localFileUri
                    val complete = localUri != null && try {
                        DownloadSubtitles.prepare(item, localUri)
                    } catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        false
                    }
                    mutateItem(downloadId) { current ->
                        if (current.status != DownloadStatus.Completed) {
                            current
                        } else {
                            current.copy(
                                errorMessage = if (complete) null else DOWNLOAD_SUBTITLE_PARTIAL_ERROR,
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                    }
                } finally {
                    synchronized(stateLock) { subtitleRetries.remove(downloadId) }
                }
            }
        } else resumeDownload(downloadId)
    }

    internal fun reattachBackgroundDownload(downloadId: String) {
        if (!hasLoaded) return
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        activeHandles.remove(downloadId)?.cancel()
        val restored = DownloadsPlatformDownloader.restoreItem(item)
        replaceItem(restored)
        persist()
        if (restored.status == DownloadStatus.Downloading) startDownload(restored)
    }

    fun cancelDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return

        activeHandles.remove(downloadId)?.cancel()
        DownloadsPlatformDownloader.removeFile(playableLocalFileUri(item) ?: item.localFileUri)
        DownloadsPlatformDownloader.removePartialFile(item.fileName)

        publish(_uiState.value.items.filterNot { it.id == downloadId })
        persist()
        promoteWaitingDownload()
    }

    private fun loadFromDisk() {
        _hasUnseenCompleted.value = false
        hasLoaded = true
        val payload = DownloadsStorage.loadPayload().orEmpty().trim()
        if (payload.isEmpty()) {
            _uiState.value = DownloadsUiState()
            notifyLiveStatusPlatform()
            return
        }

        var shouldPersistNormalized = false
        val decoded = DownloadsCodec.decode(payload)
        val now = DownloadsClock.nowEpochMs()
        val activePendingSearches = decoded.pendingSourceSearches.filter { search ->
            search.status == PendingSourceSearchStatus.Searching &&
                now < search.expiresAtEpochMs &&
                search.attemptCount < MAX_SOURCE_SEARCH_ATTEMPTS
        }
        if (activePendingSearches.size != decoded.pendingSourceSearches.size) {
            shouldPersistNormalized = true
        }
        val normalized = decoded.items
            .map { item ->
                val statusNormalized = DownloadsPlatformDownloader.restoreItem(item)

                val localUriNormalized = normalizeCompletedLocalFileUri(statusNormalized)
                if (localUriNormalized != item) {
                    shouldPersistNormalized = true
                }
                localUriNormalized
            }

        _uiState.value = DownloadsUiState(
            items = normalized,
            pendingSourceSearches = activePendingSearches,
        )
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        activePendingSearches.forEach { PendingDownloadSourceSearchPlatform.schedule(it) }
        normalized.filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
            .forEach(::startDownload)
        if (normalized.none { it.status == DownloadStatus.Downloading }) {
            promoteWaitingDownload()
        }
    }

    private fun startDownload(item: DownloadItem) {
        val request = DownloadPlatformRequest(item)

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            downloadedBytes = downloadedBytes.coerceAtLeast(0L),
                            totalBytes = totalBytes?.takeIf { it > 0L },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            errorMessage = null,
                        )
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(
                        status = DownloadStatus.Completed,
                        localFileUri = localFileUri,
                        downloadedBytes = if (totalBytes != null && totalBytes > 0L) {
                            totalBytes
                        } else {
                            current.downloadedBytes
                        },
                        totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                        errorMessage = null,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                }
                // Surface a partial subtitle failure on the completed item
                // so the subtitle retry stays reachable; prepare itself
                // already ran before the video transfer.
                val completedItem = _uiState.value.items.firstOrNull { it.id == item.id }
                if (completedItem != null && completedItem.status == DownloadStatus.Completed) {
                    subtitleScope.launch {
                        if (!DownloadSubtitles.isComplete(completedItem, localFileUri)) {
                            mutateItem(item.id) { current ->
                                if (current.status == DownloadStatus.Completed &&
                                    current.localFileUri == localFileUri
                                ) {
                                    current.copy(errorMessage = DOWNLOAD_SUBTITLE_PARTIAL_ERROR)
                                } else {
                                    current
                                }
                            }
                        }
                    }
                }
                promoteWaitingDownload()
            },
            onFailure = { message ->
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) {
                        current
                    } else {
                        current.copy(
                            status = DownloadStatus.Failed,
                            errorMessage = message.ifBlank { runBlocking { getString(Res.string.download_failed) } },
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                }
                promoteWaitingDownload()
            },
            onPaused = {
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(status = DownloadStatus.Paused, errorMessage = null)
                }
                promoteWaitingDownload()
            },
        )

        activeHandles[item.id] = handle
    }

    private fun mutateItem(downloadId: String, transform: (DownloadItem) -> DownloadItem) {
        var changed = false
        val updated = _uiState.value.items.map { item ->
            if (item.id == downloadId) {
                changed = true
                transform(item)
            } else {
                item
            }
        }

        if (changed) {
            publish(updated)
            persist()
        }
    }

    private fun replaceItem(item: DownloadItem) {
        val updated = _uiState.value.items.map { existing ->
            if (existing.id == item.id) item else existing
        }
        publish(updated)
    }

    private fun publish(
        items: List<DownloadItem>,
        pendingSourceSearches: List<PendingEpisodeDownload> = _uiState.value.pendingSourceSearches,
    ) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        _uiState.value = DownloadsUiState(
            items = items,
            pendingSourceSearches = pendingSourceSearches,
        )
        notifyLiveStatusPlatform()
    }

    /**
     * In one-at-a-time mode, starts the oldest queued episode download once no other
     * download is active. Newest items are stored at the front of the list, so the
     * oldest queued item is the last Waiting entry.
     */
    private fun promoteWaitingDownload() {
        val promoted = synchronized(stateLock) {
            val state = _uiState.value
            if (state.items.any { it.status == DownloadStatus.Downloading }) return@synchronized null
            val next = state.items.asReversed().firstOrNull { it.status == DownloadStatus.Waiting }
                ?: return@synchronized null
            val candidate = next.copy(
                status = DownloadStatus.Downloading,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
            _uiState.value = state.copy(
                items = state.items.map { item -> if (item.id == candidate.id) candidate else item },
            )
            candidate
        } ?: return
        notifyLiveStatusPlatform()
        persist()
        startDownload(promoted)
    }

    private fun notifyLiveStatusPlatform() {
        runCatching {
            DownloadsLiveStatusPlatform.onItemsChanged(_uiState.value.items)
        }
        val pendingToPrompt = _uiState.value.pendingSourceSearches.filter { search ->
            search.status == PendingSourceSearchStatus.Searching && !search.manualChoicePrompted
        }
        if (_uiState.value.items.none { it.status == DownloadStatus.Downloading } && pendingToPrompt.isNotEmpty()) {
            runCatching { PendingDownloadSourceSearchPlatform.notifyManualChoice(pendingToPrompt) }
        }
    }

    private fun persist() {
        val state = _uiState.value
        DownloadsStorage.savePayload(
            DownloadsCodec.encode(
                items = state.items,
                pendingSourceSearches = state.pendingSourceSearches,
            ),
        )
    }

    private fun nextDownloadId(nowEpochMs: Long): String {
        nextDownloadOrdinal += 1L
        return buildString {
            append(nowEpochMs.toString(36))
            append('_')
            append(nextDownloadOrdinal.toString(36))
        }
    }

    private fun DownloadItem.hasPlayableLocalFile(): Boolean =
        status == DownloadStatus.Completed &&
            DownloadsPlatformDownloader.resolveLocalFileUri(
                localFileUri = localFileUri,
                destinationFileName = fileName,
            ) != null
}

@Serializable
private data class StoredDownloadsPayload(
    val items: List<DownloadItem> = emptyList(),
    val pendingSourceSearches: List<PendingEpisodeDownload> = emptyList(),
)

private const val SOURCE_SEARCH_MAX_AGE_MS = 24L * 60L * 60L * 1_000L
private val SOURCE_SEARCH_RETRY_DELAYS_MS = listOf(
    5L * 60L * 1_000L,
    15L * 60L * 1_000L,
    30L * 60L * 1_000L,
    60L * 60L * 1_000L,
)
private const val MAX_SOURCE_SEARCH_ATTEMPTS = 10

private object DownloadsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decode(payload: String): StoredDownloadsPayload =
        runCatching {
            json.decodeFromString<StoredDownloadsPayload>(payload)
        }.getOrDefault(StoredDownloadsPayload())

    fun encode(
        items: Collection<DownloadItem>,
        pendingSourceSearches: Collection<PendingEpisodeDownload>,
    ): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
                pendingSourceSearches = pendingSourceSearches.toList(),
            ),
        )
}

private fun sanitizeRequestHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (
                normalizedKey.isBlank() ||
                normalizedValue.isBlank() ||
                normalizedKey.equals("Accept-Encoding", ignoreCase = true) ||
                normalizedKey.equals("Range", ignoreCase = true)
            ) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun sanitizeResponseHeaders(headers: Map<String, String>?): Map<String, String> =
    headers
        .orEmpty()
        .mapNotNull { (key, value) ->
            val normalizedKey = key.trim()
            val normalizedValue = value.trim()
            if (normalizedKey.isBlank() || normalizedValue.isBlank()) {
                null
            } else {
                normalizedKey to normalizedValue
            }
        }
        .toMap()

private fun buildLogicalKey(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
): String = if (seasonNumber != null && episodeNumber != null) {
    "${parentMetaId.trim()}|$seasonNumber|$episodeNumber"
} else {
    "${parentMetaId.trim()}|movie"
}

internal fun String.isSupportedDownloadUrl(): Boolean {
    val normalized = trim().lowercase()
    if (normalized.startsWith("magnet:")) return false
    if (normalized.endsWith(".m3u8") || normalized.contains(".m3u8?")) return false
    if (normalized.endsWith(".mpd") || normalized.contains(".mpd?")) return false
    if (normalized.endsWith(".torrent") || normalized.contains(".torrent?")) return false
    return normalized.startsWith("http://") || normalized.startsWith("https://")
}
