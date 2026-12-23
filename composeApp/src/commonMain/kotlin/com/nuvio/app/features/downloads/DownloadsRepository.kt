package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.buildP2pMagnetUri
import com.nuvio.app.features.player.SubtitleRequestExtras
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nuvio.composeapp.generated.resources.*

object DownloadsRepository {
    private val _uiState = MutableStateFlow(DownloadsUiState())
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    private val _hasUnseenCompleted = MutableStateFlow(false)
    val hasUnseenCompleted: StateFlow<Boolean> = _hasUnseenCompleted.asStateFlow()

    private val activeHandles = mutableMapOf<String, DownloadsTaskHandle>()
    private val stateLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val subtitleRetries = mutableSetOf<String>()
    private val restartingIds = mutableSetOf<String>()
    private var stallWatchdogStarted = false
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
        batchId: String? = null,
        queueSequence: Long? = null,
        sourceQualityKey: String? = null,
        subtitleChoice: BatchSubtitleChoice? = null,
        includeStreamSubtitles: Boolean = true,
        fallbackAttemptCount: Int = 0,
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
            sourceSubtitles = (
                listOfNotNull(selectedExternalSubtitle) +
                    if (includeStreamSubtitles) stream.externalSubtitles else emptyList()
                ).distinctBy { it.url },
            localFileUri = null,
            fileName = fileName,
            status = DownloadStatus.Waiting,
            queueMode = if (batchId != null) DownloadQueueMode.OneAtATime else queueMode,
            batchId = batchId,
            queueSequence = queueSequence ?: nextQueueSequence(currentItems),
            sourceQualityKey = sourceQualityKey,
            subtitleChoice = subtitleChoice,
            transferPhase = DownloadTransferPhase.Waiting,
            lastProgressAtEpochMs = now,
            fallbackAttemptCount = fallbackAttemptCount,
            downloadedBytes = 0L,
            totalBytes = null,
            expectedBytes = stream.behaviorHints.videoSize?.takeIf { it > 0L },
            errorMessage = null,
            createdAtEpochMs = now,
            updatedAtEpochMs = now,
        )

        // Batch items always run exactly one at a time, in queue order, and
        // never jump ahead of an earlier waiting item or a paused queue.
        val effectiveQueueMode = admittedQueueMode(batchId, queueMode)
        val shouldStartNow = !_uiState.value.batchQueuePaused &&
            currentItems.none { it.status == DownloadStatus.Downloading } &&
            (effectiveQueueMode == DownloadQueueMode.AllAtOnce ||
                currentItems.none {
                    it.status == DownloadStatus.Waiting && it.queueSequence < item.queueSequence
                })
        val admitted = item.copy(
            status = if (shouldStartNow) DownloadStatus.Downloading else DownloadStatus.Waiting,
            transferPhase = if (shouldStartNow) {
                DownloadTransferPhase.Connecting
            } else {
                DownloadTransferPhase.Waiting
            },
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
        batchId: String? = null,
        queueSequence: Long? = null,
        subtitleChoice: BatchSubtitleChoice? = null,
        preferredQualityHeight: Int? = null,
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
            batchId = batchId,
            queueSequence = queueSequence ?: nextQueueSequence(_uiState.value.items),
            subtitleChoice = subtitleChoice,
            preferredQualityHeight = preferredQualityHeight,
            createdAtEpochMs = now,
            // Batch-queue jobs are due immediately: the runner starts the
            // first episode right away and each next one as soon as the
            // previous finishes. The retry delay below is only for
            // standalone pending source searches, never for the queue
            // (inheriting it made a fresh queue sit idle for 5 minutes).
            nextAttemptAtEpochMs = if (batchId != null) {
                now
            } else {
                now + SOURCE_SEARCH_RETRY_DELAYS_MS.first()
            },
            expiresAtEpochMs = now + SOURCE_SEARCH_MAX_AGE_MS,
        )
        val existing = _uiState.value.pendingSourceSearches
            .filterNot { it.logicalContentKey == logicalKey }
        publish(
            items = _uiState.value.items,
            pendingSourceSearches = listOf(pending) + existing,
        )
        persist()
        if (batchId != null) {
            // Scheduled batch jobs are run in order by the in-app queue
            // runner, never by the per-search background worker.
            EpisodeDownloadCoordinator.ensureBatchRunner()
        } else {
            PendingDownloadSourceSearchPlatform.schedule(pending)
        }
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
        if (search.status == PendingSourceSearchStatus.Searching && !search.isBatchQueueJob) {
            PendingDownloadSourceSearchPlatform.schedule(search)
        } else if (search.isBatchQueueJob) {
            EpisodeDownloadCoordinator.ensureBatchRunner()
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

    /** Next global queue sequence (after every existing item/job). */
    fun nextQueueSequence(): Long {
        ensureLoaded()
        return nextQueueSequence(_uiState.value.items)
    }

    private fun nextQueueSequence(items: List<DownloadItem>): Long {
        val fromItems = items.maxOfOrNull { it.queueSequence } ?: 0L
        val fromJobs = _uiState.value.pendingSourceSearches.maxOfOrNull { it.queueSequence } ?: 0L
        return maxOf(fromItems, fromJobs) + 1L
    }

    private fun admittedQueueMode(batchId: String?, queueMode: DownloadQueueMode): DownloadQueueMode =
        if (batchId != null) DownloadQueueMode.OneAtATime else queueMode

    /** True when this exact episode/movie is already fully downloaded. */
    fun hasCompletedDownload(
        parentMetaId: String,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): Boolean {
        ensureLoaded()
        val logicalKey = buildLogicalKey(parentMetaId, seasonNumber, episodeNumber)
        return _uiState.value.items.any {
            it.logicalContentKey == logicalKey &&
                it.status == DownloadStatus.Completed &&
                it.hasPlayableLocalFile()
        }
    }

    /** Logical keys already fully downloaded, so batches skip them. */
    fun downloadedLogicalKeys(): Set<String> {
        ensureLoaded()
        return _uiState.value.items
            .filter { it.status == DownloadStatus.Completed && it.hasPlayableLocalFile() }
            .mapTo(mutableSetOf()) { it.logicalContentKey }
    }

    fun isBatchQueuePaused(): Boolean {
        ensureLoaded()
        return _uiState.value.batchQueuePaused
    }

    /** Pauses the whole scheduled queue: active transfer + no next start. */
    fun pauseBatchQueue() {
        ensureLoaded()
        publish(
            items = _uiState.value.items,
            pendingSourceSearches = _uiState.value.pendingSourceSearches,
            batchQueuePaused = true,
        )
        persist()
        _uiState.value.items
            .filter { it.status == DownloadStatus.Downloading }
            .map { it.id }
            .forEach { id ->
                activeHandles.remove(id)?.cancel()
                mutateItem(id) { current ->
                    current.copy(
                        status = DownloadStatus.Paused,
                        transferPhase = DownloadTransferPhase.Paused,
                        updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        errorMessage = null,
                    )
                }
            }
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    fun resumeBatchQueue() {
        ensureLoaded()
        publish(
            items = _uiState.value.items,
            pendingSourceSearches = _uiState.value.pendingSourceSearches.map { search ->
                if (search.isBatchQueueJob && search.paused) {
                    search.copy(
                        paused = false,
                        nextAttemptAtEpochMs = DownloadsClock.nowEpochMs(),
                    )
                } else {
                    search
                }
            },
            batchQueuePaused = false,
        )
        persist()
        resumePausedDownloads()
        promoteWaitingDownload()
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    // ------------------------------------------------ queue details page

    /** Pauses one waiting batch episode; the rest of the queue continues. */
    fun pausePendingQueueJob(searchId: String) {
        ensureLoaded()
        val updated = _uiState.value.pendingSourceSearches.map { search ->
            if (search.id == searchId && search.isBatchQueueJob) {
                search.copy(paused = true)
            } else {
                search
            }
        }
        publish(items = _uiState.value.items, pendingSourceSearches = updated)
        persist()
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    /**
     * Resumes one waiting batch episode and switches priority to it: it moves
     * to the front of the queue, the currently downloading episode pauses
     * back to Waiting (its partial file is kept and resumed later), and this
     * episode starts next. Exactly one concurrent download, always.
     */
    fun prioritizePendingQueueJob(searchId: String) {
        ensureLoaded()
        val state = _uiState.value
        val job = state.pendingSourceSearches.firstOrNull { it.id == searchId } ?: return
        val front = frontQueueSequence(
            state.items.map { it.queueSequence } +
                state.pendingSourceSearches.map { it.queueSequence },
        )
        // Park the active transfer back to Waiting; it keeps its sequence,
        // so it is next after the prioritized episode finishes.
        state.items.filter { it.status == DownloadStatus.Downloading }
            .forEach { active -> activeHandles.remove(active.id)?.cancel() }
        val items = state.items.map { item ->
            if (item.status == DownloadStatus.Downloading) {
                item.copy(
                    status = DownloadStatus.Waiting,
                    transferPhase = DownloadTransferPhase.Waiting,
                    updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                    errorMessage = null,
                )
            } else {
                item
            }
        }
        val searches = state.pendingSourceSearches.map { search ->
            if (search.id == job.id) {
                search.copy(
                    paused = false,
                    attemptCount = 0,
                    lastError = null,
                    queueSequence = front,
                    nextAttemptAtEpochMs = DownloadsClock.nowEpochMs(),
                )
            } else {
                search
            }
        }
        publish(items = items, pendingSourceSearches = searches, batchQueuePaused = false)
        persist()
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    /**
     * Resumes/pauses-switches to one existing download item: it moves to the
     * front, the active transfer parks back to Waiting (partial kept), and
     * this item starts immediately from its partial file.
     */
    fun prioritizeDownload(downloadId: String) {
        ensureLoaded()
        val state = _uiState.value
        val item = state.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status == DownloadStatus.Completed ||
            item.status == DownloadStatus.Downloading
        ) {
            return
        }
        val front = frontQueueSequence(
            state.items.map { it.queueSequence } +
                state.pendingSourceSearches.map { it.queueSequence },
        )
        state.items
            .filter { it.status == DownloadStatus.Downloading && it.id != downloadId }
            .forEach { active -> activeHandles.remove(active.id)?.cancel() }
        val now = DownloadsClock.nowEpochMs()
        val items = state.items.map { current ->
            when {
                current.id == downloadId -> current.copy(
                    status = DownloadStatus.Downloading,
                    transferPhase = DownloadTransferPhase.Connecting,
                    queueSequence = front,
                    stallRetryCount = 0,
                    fallbackAttemptCount = 0,
                    lastProgressAtEpochMs = now,
                    errorMessage = null,
                    updatedAtEpochMs = now,
                )
                current.status == DownloadStatus.Downloading -> current.copy(
                    status = DownloadStatus.Waiting,
                    transferPhase = DownloadTransferPhase.Waiting,
                    updatedAtEpochMs = now,
                    errorMessage = null,
                )
                else -> current
            }
        }
        publish(items = items, batchQueuePaused = false)
        persist()
        items.firstOrNull { it.id == downloadId }?.let(::startDownload)
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    /** «إيقاف الكل»: holds the whole queue and the active transfer. */
    fun pauseAllDownloads() = pauseBatchQueue()

    /** «استئناف الكل»: unpauses queue, waiting episodes and paused items. */
    fun resumeAllDownloads() = resumeBatchQueue()

    /** Starts the oldest Waiting item when nothing is downloading. */
    internal fun promoteWaitingIfIdle() {
        if (_uiState.value.items.any { it.status == DownloadStatus.Downloading }) return
        promoteWaitingDownload()
    }

    /** Retries only failed items, in queue order; completed ones untouched. */
    fun retryFailedDownloads() {
        ensureLoaded()
        val failed = _uiState.value.items
            .filter { it.status == DownloadStatus.Failed }
            .sortedBy { it.queueSequence }
        failed.forEach { item ->
            mutateItem(item.id) { current ->
                current.copy(
                    status = DownloadStatus.Waiting,
                    transferPhase = DownloadTransferPhase.Waiting,
                    stallRetryCount = 0,
                    fallbackAttemptCount = 0,
                    errorMessage = null,
                    lastProgressAtEpochMs = DownloadsClock.nowEpochMs(),
                    updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                )
            }
        }
        if (failed.isNotEmpty()) {
            if (_uiState.value.batchQueuePaused) resumeBatchQueue() else promoteWaitingDownload()
        }
    }

    internal fun markItemFailed(downloadId: String, arabicReason: String) {
        activeHandles.remove(downloadId)?.cancel()
        val wasActive = _uiState.value.items.firstOrNull { it.id == downloadId }
            ?.status == DownloadStatus.Downloading
        mutateItem(downloadId) { current ->
            current.copy(
                status = DownloadStatus.Failed,
                transferPhase = DownloadTransferPhase.Failed,
                errorMessage = arabicReason,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
            )
        }
        if (wasActive) {
            _uiState.value.items.firstOrNull { it.id == downloadId }
                ?.let { notifyEpisodeFinished(it, success = false, reason = arabicReason) }
        }
        promoteWaitingDownload()
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    /**
     * Per-episode completion/failure alert: a system notification when
     * allowed, plus an in-app toast so the result is visible even when
     * notifications are off. Series name + episode code are always shown.
     */
    private fun notifyEpisodeFinished(item: DownloadItem, success: Boolean, reason: String? = null) {
        DownloadsLiveStatusPlatform.onEpisodeFinished(item, success, reason)
        val label = listOfNotNull(
            item.title,
            if (item.isEpisode) {
                "S${item.seasonNumber} E${item.episodeNumber}"
            } else {
                null
            },
        ).joinToString(" • ")
        com.nuvio.app.core.ui.NuvioToastController.show(
            if (success) {
                "اكتمل تحميل: $label ✓"
            } else {
                "فشل تحميل: $label — ${reason ?: "سبب غير معروف"}"
            },
        )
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
                transferPhase = DownloadTransferPhase.Paused,
                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                errorMessage = null,
            )
        }
        promoteWaitingDownload()
    }

    fun pauseActiveDownloads() {
        // Pausing must also hold the scheduled queue, otherwise the runner
        // would immediately start the next episode.
        pauseBatchQueue()
    }

    fun resumePausedDownloads() {
        ensureLoaded()
        if (_uiState.value.batchQueuePaused) {
            publish(
                items = _uiState.value.items,
                pendingSourceSearches = _uiState.value.pendingSourceSearches,
                batchQueuePaused = false,
            )
            persist()
        }
        // Queue order, so the earliest paused episode resumes first and the
        // rest wait behind it (exactly one concurrent download).
        _uiState.value.items
            .filter { it.status == DownloadStatus.Paused }
            .sortedBy { it.queueSequence }
            .map { it.id }
            .forEach(::resumeDownload)
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    fun resumeDownload(downloadId: String) {
        ensureLoaded()
        val item = _uiState.value.items.firstOrNull { it.id == downloadId } ?: return
        if (item.status != DownloadStatus.Paused && item.status != DownloadStatus.Failed) return

        val anyActive = _uiState.value.items.any {
            it.id != downloadId && it.status == DownloadStatus.Downloading
        }
        val resumeImmediately = !anyActive &&
            !_uiState.value.batchQueuePaused &&
            (item.batchId == null && item.queueMode != DownloadQueueMode.OneAtATime ||
                _uiState.value.items.none {
                    it.id != downloadId && it.status == DownloadStatus.Waiting &&
                        it.queueSequence < item.queueSequence
                })
        val reset = item.copy(
            status = if (resumeImmediately) DownloadStatus.Downloading else DownloadStatus.Waiting,
            transferPhase = if (resumeImmediately) {
                DownloadTransferPhase.Connecting
            } else {
                DownloadTransferPhase.Waiting
            },
            stallRetryCount = 0,
            lastProgressAtEpochMs = DownloadsClock.nowEpochMs(),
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
                    val (complete, reason) = if (localUri == null) {
                        false to "$DOWNLOAD_SUBTITLE_PARTIAL_ERROR — السبب: ما لكينا ملف الحلقة المحفوظ"
                    } else {
                        try {
                            DownloadSubtitles.prepareWithReason(item, localUri)
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            false to "$DOWNLOAD_SUBTITLE_PARTIAL_ERROR — السبب: ${error.message?.take(120) ?: "خطأ غير معروف"}"
                        }
                    }
                    mutateItem(downloadId) { current ->
                        if (current.status != DownloadStatus.Completed) {
                            current
                        } else {
                            current.copy(
                                errorMessage = if (complete) null else reason,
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
        EpisodeDownloadCoordinator.ensureBatchRunner()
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
                // Scheduled batch jobs persist until done/cancelled: a queue
                // of 170 episodes legitimately outlives the search expiry.
                (search.isBatchQueueJob ||
                    (now < search.expiresAtEpochMs &&
                        search.attemptCount < MAX_SOURCE_SEARCH_ATTEMPTS))
        }.map { search ->
            // Queues saved by older builds carry the 5-minute source-search
            // retry delay; a never-attempted batch job is due now so the
            // existing queue runs immediately after updating, without
            // recreating it. Attempted jobs keep their retry backoff.
            if (search.isBatchQueueJob && search.attemptCount == 0 &&
                search.nextAttemptAtEpochMs > now
            ) {
                shouldPersistNormalized = true
                search.copy(nextAttemptAtEpochMs = now)
            } else {
                search
            }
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

        // Exactly one concurrent download after a restart: if an older
        // build left several batch items Downloading, keep the earliest in
        // queue order running and put the rest back to Waiting.
        // Platform restore turns a killed Downloading item into Paused
        // without the Paused phase; that is not a user pause, so the queue
        // resumes it. A user pause always carries the Paused phase.
        val interrupted = normalized.filter {
            it.status == DownloadStatus.Paused &&
                it.transferPhase != DownloadTransferPhase.Paused &&
                !decoded.batchQueuePaused
        }
        val downloading = normalized.filter { it.status == DownloadStatus.Downloading } +
            interrupted
        val keepDownloadingId = downloading.minByOrNull { it.queueSequence }?.id
        val queueNormalized = normalized.map { item ->
            when {
                item in interrupted && item.id == keepDownloadingId ->
                    item.copy(
                        status = DownloadStatus.Downloading,
                        transferPhase = DownloadTransferPhase.Connecting,
                        lastProgressAtEpochMs = now,
                        errorMessage = null,
                    )
                item in interrupted ->
                    item.copy(
                        status = DownloadStatus.Waiting,
                        transferPhase = DownloadTransferPhase.Waiting,
                        errorMessage = null,
                    )
                item.status == DownloadStatus.Downloading && item.id != keepDownloadingId ->
                    item.copy(
                        status = DownloadStatus.Waiting,
                        transferPhase = DownloadTransferPhase.Waiting,
                    )
                item.status == DownloadStatus.Downloading ->
                    item.copy(
                        transferPhase = if (item.downloadedBytes > 0L) {
                            DownloadTransferPhase.Downloading
                        } else {
                            DownloadTransferPhase.Connecting
                        },
                        lastProgressAtEpochMs = now,
                    )
                item.status == DownloadStatus.Waiting ->
                    item.copy(transferPhase = DownloadTransferPhase.Waiting)
                else -> item
            }
        }
        if (queueNormalized != normalized) shouldPersistNormalized = true

        _uiState.value = DownloadsUiState(
            items = queueNormalized,
            pendingSourceSearches = activePendingSearches,
            batchQueuePaused = decoded.batchQueuePaused,
        )
        notifyLiveStatusPlatform()
        if (shouldPersistNormalized) {
            persist()
        }
        activePendingSearches
            .filterNot { it.isBatchQueueJob }
            .forEach { PendingDownloadSourceSearchPlatform.schedule(it) }
        if (!decoded.batchQueuePaused) {
            queueNormalized.filter { it.status == DownloadStatus.Downloading && it.id !in activeHandles }
                .forEach(::startDownload)
            if (queueNormalized.none { it.status == DownloadStatus.Downloading }) {
                promoteWaitingDownload()
            }
            // Resume the persisted batch queue where it left off.
            EpisodeDownloadCoordinator.ensureBatchRunner()
        }
        ensureStallWatchdog()
    }

    private fun startDownload(item: DownloadItem) {
        ensureStallWatchdog()
        val request = DownloadPlatformRequest(item)

        val handle = DownloadsPlatformDownloader.start(
            request = request,
            onProgress = { downloadedBytes, totalBytes ->
                if (item.id !in restartingIds) {
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            val received = downloadedBytes.coerceAtLeast(0L)
                            val grew = received > current.downloadedBytes
                            current.copy(
                                downloadedBytes = received,
                                totalBytes = totalBytes?.takeIf { it > 0L } ?: current.totalBytes,
                                transferPhase = if (received > 0L) {
                                    DownloadTransferPhase.Downloading
                                } else {
                                    DownloadTransferPhase.Connecting
                                },
                                lastProgressAtEpochMs = if (grew) {
                                    DownloadsClock.nowEpochMs()
                                } else {
                                    current.lastProgressAtEpochMs
                                },
                                stallRetryCount = if (grew) 0 else current.stallRetryCount,
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                                errorMessage = null,
                            )
                        }
                    }
                }
            },
            onSuccess = { localFileUri, totalBytes ->
                if (item.id in restartingIds) return@start
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(
                        status = DownloadStatus.Completed,
                        transferPhase = DownloadTransferPhase.Completed,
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
                            // Automatic retry (with backoff) before showing
                            // any failure; the saved video is never touched.
                            val (complete, reason) = try {
                                DownloadSubtitles.prepareWithReason(completedItem, localFileUri)
                            } catch (error: Exception) {
                                if (error is kotlinx.coroutines.CancellationException) throw error
                                false to "$DOWNLOAD_SUBTITLE_PARTIAL_ERROR — السبب: ${error.message?.take(120) ?: "خطأ غير معروف"}"
                            }
                            mutateItem(item.id) { current ->
                                if (current.status == DownloadStatus.Completed &&
                                    current.localFileUri == localFileUri
                                ) {
                                    current.copy(
                                        errorMessage = if (complete) null else reason,
                                    )
                                } else {
                                    current
                                }
                            }
                        }
                    }
                }
                completedItem?.takeIf { it.status == DownloadStatus.Completed }
                    ?.let { notifyEpisodeFinished(it, success = true) }
                promoteWaitingDownload()
                EpisodeDownloadCoordinator.ensureBatchRunner()
            },
            onFailure = { message ->
                if (item.id in restartingIds) return@start
                activeHandles.remove(item.id)
                val failedItem = _uiState.value.items.firstOrNull { it.id == item.id }
                if (failedItem != null &&
                    failedItem.status == DownloadStatus.Downloading &&
                    (failedItem.batchId != null || failedItem.queueMode == DownloadQueueMode.OneAtATime) &&
                    failedItem.fallbackAttemptCount < DOWNLOAD_MAX_FALLBACK_ATTEMPTS
                ) {
                    // Batch episode failed: try the next matching source
                    // instead of stopping the queue on this episode.
                    mutateItem(item.id) { current ->
                        current.copy(
                            transferPhase = DownloadTransferPhase.Retrying,
                            errorMessage = "تعذر التحميل من هذا المصدر؛ جارٍ تجربة مصدر بديل…",
                            updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                        )
                    }
                    subtitleScope.launch {
                        EpisodeDownloadCoordinator.fallbackAfterFailure(
                            failedItem,
                            reason = message,
                        )
                    }
                } else {
                    val wasDownloading = _uiState.value.items
                        .firstOrNull { it.id == item.id }?.status == DownloadStatus.Downloading
                    mutateItem(item.id) { current ->
                        if (current.status != DownloadStatus.Downloading) {
                            current
                        } else {
                            current.copy(
                                status = DownloadStatus.Failed,
                                transferPhase = DownloadTransferPhase.Failed,
                                errorMessage = arabicDownloadFailureReason(message),
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                    }
                    if (wasDownloading) {
                        _uiState.value.items.firstOrNull { it.id == item.id }
                            ?.let {
                                notifyEpisodeFinished(
                                    it,
                                    success = false,
                                    reason = arabicDownloadFailureReason(message),
                                )
                            }
                    }
                    promoteWaitingDownload()
                    EpisodeDownloadCoordinator.ensureBatchRunner()
                }
            },
            onPaused = {
                if (item.id in restartingIds) return@start
                activeHandles.remove(item.id)
                mutateItem(item.id) { current ->
                    if (current.status != DownloadStatus.Downloading) return@mutateItem current
                    current.copy(
                        status = DownloadStatus.Paused,
                        transferPhase = DownloadTransferPhase.Paused,
                        errorMessage = null,
                    )
                }
                promoteWaitingDownload()
                EpisodeDownloadCoordinator.ensureBatchRunner()
            },
        )

        activeHandles[item.id] = handle
    }

    /**
     * 0 B / stall watchdog: a downloading item whose bytes stop growing is
     * retried on the same source, then moved to the next matching source,
     * then failed with an Arabic reason while the queue continues. It never
     * hangs forever at 0 B.
     */
    private fun ensureStallWatchdog() {
        if (stallWatchdogStarted) return
        stallWatchdogStarted = true
        subtitleScope.launch {
            while (true) {
                delay(5_000L)
                if (!hasLoaded || _uiState.value.batchQueuePaused) continue
                val now = DownloadsClock.nowEpochMs()
                val stalled = _uiState.value.items.firstOrNull { item ->
                    item.status == DownloadStatus.Downloading &&
                        item.id !in restartingIds &&
                        stallAction(
                            nowEpochMs = now,
                            lastProgressAtEpochMs = item.lastProgressAtEpochMs,
                            downloadedBytes = item.downloadedBytes,
                            stallRetryCount = item.stallRetryCount,
                            fallbackAttemptCount = item.fallbackAttemptCount,
                        ) != StallAction.None
                } ?: continue
                when (
                    stallAction(
                        nowEpochMs = now,
                        lastProgressAtEpochMs = stalled.lastProgressAtEpochMs,
                        downloadedBytes = stalled.downloadedBytes,
                        stallRetryCount = stalled.stallRetryCount,
                        fallbackAttemptCount = stalled.fallbackAttemptCount,
                    )
                ) {
                    StallAction.None -> Unit
                    StallAction.RetrySameSource -> {
                        restartingIds += stalled.id
                        activeHandles.remove(stalled.id)?.cancel()
                        mutateItem(stalled.id) { current ->
                            current.copy(
                                transferPhase = DownloadTransferPhase.Retrying,
                                stallRetryCount = current.stallRetryCount + 1,
                                lastProgressAtEpochMs = DownloadsClock.nowEpochMs(),
                                errorMessage = if (current.downloadedBytes <= 0L) {
                                    "المصدر ما ردّ؛ إعادة محاولة الاتصال…"
                                } else {
                                    "توقف وصول البيانات؛ إعادة المحاولة…"
                                },
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                        delay(1_500L)
                        restartingIds -= stalled.id
                        val current = _uiState.value.items.firstOrNull { it.id == stalled.id }
                        if (current != null && current.status == DownloadStatus.Downloading) {
                            mutateItem(stalled.id) {
                                it.copy(transferPhase = DownloadTransferPhase.Connecting)
                            }
                            startDownload(current)
                        }
                    }
                    StallAction.FallbackSource -> {
                        restartingIds += stalled.id
                        activeHandles.remove(stalled.id)?.cancel()
                        mutateItem(stalled.id) { current ->
                            current.copy(
                                transferPhase = DownloadTransferPhase.Stalled,
                                errorMessage = "المصدر توقف؛ جارٍ تجربة مصدر بديل…",
                                updatedAtEpochMs = DownloadsClock.nowEpochMs(),
                            )
                        }
                        EpisodeDownloadCoordinator.fallbackAfterFailure(
                            stalled,
                            reason = "stall",
                        )
                        restartingIds -= stalled.id
                    }
                    StallAction.FailEpisode -> markItemFailed(
                        stalled.id,
                        "توقف التحميل وما وصلت بيانات من المصدر. جرّب إعادة المحاولة أو مصدراً آخر.",
                    )
                }
            }
        }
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
        batchQueuePaused: Boolean = _uiState.value.batchQueuePaused,
    ) {
        val previousStatuses = _uiState.value.items.associate { it.id to it.status }
        if (items.any { it.status == DownloadStatus.Completed && previousStatuses[it.id].let { status -> status != null && status != DownloadStatus.Completed } }) {
            _hasUnseenCompleted.value = true
        }
        _uiState.value = DownloadsUiState(
            items = items,
            pendingSourceSearches = pendingSourceSearches,
            batchQueuePaused = batchQueuePaused,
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
            if (state.batchQueuePaused) return@synchronized null
            val nextId = nextBatchQueueEntry(
                state.items.map { BatchQueueEntry(it.id, it.status, it.queueSequence) },
            )?.id ?: return@synchronized null
            val next = state.items.first { it.id == nextId }
            val candidate = next.copy(
                status = DownloadStatus.Downloading,
                transferPhase = DownloadTransferPhase.Connecting,
                lastProgressAtEpochMs = DownloadsClock.nowEpochMs(),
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
            search.status == PendingSourceSearchStatus.Searching &&
                !search.manualChoicePrompted &&
                !search.isBatchQueueJob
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
                batchQueuePaused = state.batchQueuePaused,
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
    val batchQueuePaused: Boolean = false,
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
        batchQueuePaused: Boolean = false,
    ): String =
        json.encodeToString(
            StoredDownloadsPayload(
                items = items.toList(),
                pendingSourceSearches = pendingSourceSearches.toList(),
                batchQueuePaused = batchQueuePaused,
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


/** Clear Arabic reason for a failed transfer; raw platform text kept as detail. */
internal fun arabicDownloadFailureReason(message: String): String {
    val detail = message.trim()
    val lower = detail.lowercase()
    val reason = when {
        detail.isBlank() -> "فشل التحميل لسبب غير معروف."
        "509" in detail || "too many" in lower || "rate" in lower ->
            "المصدر رفض الاتصال بسبب كثرة الطلبات (509). انتظر قليلاً ثم أعد المحاولة."
        "403" in detail || "401" in detail || "forbidden" in lower || "unauthorized" in lower ->
            "المصدر رفض الوصول (رابط منتهٍ أو محمي). جرّب مصدراً آخر."
        "404" in detail || "not found" in lower ->
            "الملف غير موجود عند المصدر (404). جرّب مصدراً آخر."
        "timeout" in lower || "timed out" in lower || "stall" in lower ->
            "انتهت مهلة الاتصال بالمصدر وما وصلت بيانات."
        "network" in lower || "connect" in lower || "host" in lower || "dns" in lower ->
            "تعذر الاتصال بالمصدر؛ تأكد من الإنترنت ثم أعد المحاولة."
        "space" in lower || "storage" in lower || "no space" in lower ->
            "مساحة التخزين غير كافية لإكمال التحميل."
        else -> "فشل التحميل من هذا المصدر."
    }
    return if (detail.isNotBlank() && detail !in reason) "$reason ($detail)" else reason
}
