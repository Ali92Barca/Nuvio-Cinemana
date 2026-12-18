package com.nuvio.app.features.downloads

import co.touchlab.kermit.Logger
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal data class DownloadSourceOption(
    val providerName: String,
    val providerAddonId: String,
    val providerManifestUrl: String? = null,
    val qualityKey: String,
    val qualityLabel: String,
    val stream: StreamItem,
)

internal data class EpisodeDownloadTarget(
    val videoId: String,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val title: String?,
    val thumbnail: String?,
    val overview: String?,
    val embeddedStreams: List<StreamItem> = emptyList(),
    val parentMetaId: String? = null,
    val parentMetaType: String? = null,
    val searchTitle: String? = null,
)

/** User-configurable options for multi-episode downloads (Auto Select etc.). */
internal data class EpisodeDownloadSettings(
    val autoSelect: Boolean = false,
    val preferredQuality: DownloadPreferredQuality = DownloadPreferredQuality.Best,
    val downloadMode: DownloadQueueMode = DownloadQueueMode.AllAtOnce,
)

/**
 * Persists [EpisodeDownloadSettings] across app launches so the user's Auto Select
 * preference (and the other download options) survive reopening the sheet.
 */
internal object EpisodeDownloadSettingsStorage {
    fun load(): EpisodeDownloadSettings {
        val raw = DownloadsStorage.loadEpisodeDownloadSettings() ?: return EpisodeDownloadSettings()
        val parts = raw.split('|')
        fun part(index: Int): String? = parts.getOrNull(index)?.trim()?.takeIf { it.isNotBlank() }
        return EpisodeDownloadSettings(
            autoSelect = part(0) == "1",
            preferredQuality = part(1)?.let(::preferredQualityFromKey) ?: DownloadPreferredQuality.Best,
            downloadMode = part(2)?.let(::downloadModeFromKey) ?: DownloadQueueMode.AllAtOnce,
        )
    }

    fun save(settings: EpisodeDownloadSettings) {
        DownloadsStorage.saveEpisodeDownloadSettings(
            listOf(
                if (settings.autoSelect) "1" else "0",
                preferredQualityKey(settings.preferredQuality),
                downloadModeKey(settings.downloadMode),
            ).joinToString("|"),
        )
    }

    private fun preferredQualityKey(quality: DownloadPreferredQuality): String = when (quality) {
        DownloadPreferredQuality.Best -> "best"
        DownloadPreferredQuality.Q2160 -> "2160"
        DownloadPreferredQuality.Q1080 -> "1080"
        DownloadPreferredQuality.Q720 -> "720"
        DownloadPreferredQuality.Q480 -> "480"
        DownloadPreferredQuality.Q360 -> "360"
    }

    private fun preferredQualityFromKey(key: String): DownloadPreferredQuality? = when (key) {
        "best" -> DownloadPreferredQuality.Best
        "2160" -> DownloadPreferredQuality.Q2160
        "1080" -> DownloadPreferredQuality.Q1080
        "720" -> DownloadPreferredQuality.Q720
        "480" -> DownloadPreferredQuality.Q480
        "360" -> DownloadPreferredQuality.Q360
        else -> null
    }

    private fun downloadModeKey(mode: DownloadQueueMode): String = when (mode) {
        DownloadQueueMode.AllAtOnce -> "all"
        DownloadQueueMode.OneAtATime -> "one"
    }

    private fun downloadModeFromKey(key: String): DownloadQueueMode? = when (key) {
        "all" -> DownloadQueueMode.AllAtOnce
        "one" -> DownloadQueueMode.OneAtATime
        else -> null
    }
}

/** Per-episode progress reported while the automatic multi-episode selection runs. */
internal data class EpisodeAutoSelectStatus(
    val target: EpisodeDownloadTarget,
    val state: ProviderSearchState,
    val providerName: String? = null,
    val qualityLabel: String? = null,
)

internal data class BatchDownloadResult(
    val started: Int,
    val replaced: Int,
    val awaitingSource: Int,
)

internal enum class ProviderSearchState {
    Searching,
    Found,
    NoSources,
    Failed,
}

internal data class ProviderSearchStatus(
    val providerAddonId: String,
    val providerName: String,
    val state: ProviderSearchState,
    val sourceCount: Int = 0,
    val errorMessage: String? = null,
)

internal object DownloadSourceResolver {
    suspend fun options(
        contentType: String,
        target: EpisodeDownloadTarget,
    ): List<DownloadSourceOption> = resolveOptions(contentType, target, onProgress = {})

    suspend fun findMatchingStream(
        contentType: String,
        target: EpisodeDownloadTarget,
        providerAddonId: String,
        providerName: String,
        providerManifestUrl: String?,
        qualityKey: String,
    ): StreamItem? {
        val matchingEmbedded = target.embeddedStreams.firstOrNull { stream ->
            stream.addonId == providerAddonId &&
                stream.downloadQualityKey() == qualityKey &&
                isDownloadCandidate(stream)
        }
        if (matchingEmbedded != null) return matchingEmbedded

        return resolveOptions(contentType, target, onProgress = {})
            .firstOrNull { option ->
                option.providerAddonId == providerAddonId && option.qualityKey == qualityKey
            }
            ?.stream
    }

    /**
     * Resolves downloadable sources through the official stream search (addons,
     * plugins, servers, built-in Usenet), reporting per-provider progress as each
     * provider answers and streaming found options to the UI immediately.
     */
    suspend fun resolveOptions(
        contentType: String,
        target: EpisodeDownloadTarget,
        onProgress: suspend (List<ProviderSearchStatus>) -> Unit,
        onFound: suspend (List<DownloadSourceOption>) -> Unit = {},
    ): List<DownloadSourceOption> {
        val log = Logger.withTag("DownloadSources")
        val embedded = target.embeddedStreams.filter(::isDownloadCandidate)
        if (embedded.isNotEmpty()) {
            log.d { "embedded: reusing ${embedded.size} already-loaded download source(s) for id=${target.videoId}" }
            return embedded.mapNotNull(StreamItem::toDownloadOption).toDownloadOptions()
        }

        var latestOptions: List<DownloadSourceOption> = emptyList()
        var reportedOptionKeys: Set<String> = emptySet()
        val groups = withTimeoutOrNull(DOWNLOAD_SOURCE_TOTAL_TIMEOUT_MS) {
            StreamsRepository.fetchSourceGroups(
                type = contentType,
                videoId = target.videoId,
                parentMetaId = target.parentMetaId,
                season = target.seasonNumber,
                episode = target.episodeNumber,
            ) { snapshot ->
                val statuses = snapshot.map { group ->
                    val options = group.streams.mapNotNull(StreamItem::toDownloadOption)
                    ProviderSearchStatus(
                        providerAddonId = group.addonId,
                        providerName = group.addonName,
                        state = when {
                            group.isLoading -> ProviderSearchState.Searching
                            !group.error.isNullOrBlank() && options.isEmpty() -> ProviderSearchState.Failed
                            options.isNotEmpty() -> ProviderSearchState.Found
                            else -> ProviderSearchState.NoSources
                        },
                        sourceCount = options.size,
                        errorMessage = group.error,
                    )
                }
                onProgress(statuses)
                val options = snapshot
                    .flatMap { group -> group.streams.mapNotNull(StreamItem::toDownloadOption) }
                    .toDownloadOptions()
                latestOptions = options
                val newOptions = options.filter { option ->
                    "${option.providerAddonId}|${option.qualityKey}|${option.stream.streamLabel}" !in reportedOptionKeys
                }
                if (newOptions.isNotEmpty()) {
                    reportedOptionKeys = reportedOptionKeys + newOptions.map { option ->
                        "${option.providerAddonId}|${option.qualityKey}|${option.stream.streamLabel}"
                    }
                    onFound(newOptions)
                }
            }
        }
        if (groups == null) {
            log.w { "discovery: TIMED OUT for id=${target.videoId} -> ${latestOptions.size} download source(s) so far" }
            return latestOptions
        }
        val options = groups
            .flatMap { group -> group.streams.mapNotNull(StreamItem::toDownloadOption) }
            .toDownloadOptions()
        log.d { "discovery: COMPLETE id=${target.videoId} -> ${options.size} download source(s)" }
        return options
    }

    /**
     * Resolves the best downloadable source for every target episode independently, so a
     * single episode without sources never blocks the others. Episodes are scanned with a
     * bounded number of concurrent searches and progress is reported per episode.
     */
    suspend fun autoSelectOptions(
        contentType: String,
        targets: List<EpisodeDownloadTarget>,
        preferredQuality: DownloadPreferredQuality,
        onProgress: suspend (List<EpisodeAutoSelectStatus>) -> Unit,
    ): List<Pair<EpisodeDownloadTarget, DownloadSourceOption?>> {
        val log = Logger.withTag("DownloadSources")
        if (targets.isEmpty()) return emptyList()

        val statuses = targets.map { target ->
            EpisodeAutoSelectStatus(target = target, state = ProviderSearchState.Searching)
        }.toMutableList()
        val statusLock = Mutex()
        suspend fun publishProgress() {
            onProgress(statusLock.withLock { statuses.toList() })
        }
        publishProgress()

        val results = MutableList(targets.size) { index -> targets[index] to (null as DownloadSourceOption?) }
        val rounds = (targets.size + MAX_CONCURRENT_EPISODE_SELECTIONS - 1) / MAX_CONCURRENT_EPISODE_SELECTIONS
        val batchTimeoutMs = rounds * DOWNLOAD_SOURCE_TOTAL_TIMEOUT_MS + 10_000L
        log.d { "auto-select: resolving ${targets.size} episode(s) with batch timeout ${batchTimeoutMs}ms" }
        withTimeoutOrNull(batchTimeoutMs) {
            val semaphore = Semaphore(MAX_CONCURRENT_EPISODE_SELECTIONS)
            coroutineScope {
                targets.mapIndexed { index, target ->
                    async {
                        semaphore.withPermit {
                            val chosen = resolveOptions(contentType, target, onProgress = {})
                                .pickBestForQuality(preferredQuality)
                            if (chosen != null) {
                                log.d {
                                    "auto-select: episode=${target.episodeLogLabel()} -> " +
                                        "${chosen.providerName} ${chosen.qualityKey} (${chosen.providerAddonId})"
                                }
                                statusLock.withLock {
                                    statuses[index] = EpisodeAutoSelectStatus(
                                        target = target,
                                        state = ProviderSearchState.Found,
                                        providerName = chosen.providerName,
                                        qualityLabel = chosen.qualityLabel,
                                    )
                                }
                            } else {
                                log.w { "auto-select: episode=${target.episodeLogLabel()} -> no downloadable source found" }
                                statusLock.withLock {
                                    statuses[index] = EpisodeAutoSelectStatus(
                                        target = target,
                                        state = ProviderSearchState.NoSources,
                                    )
                                }
                            }
                            publishProgress()
                            target to chosen
                        }
                    }
                }.forEachIndexed { index, deferred ->
                    results[index] = deferred.await()
                }
            }
        }

        val stillSearching = statusLock.withLock {
            statuses.indices.filter { statuses[it].state == ProviderSearchState.Searching }
        }
        if (stillSearching.isNotEmpty()) {
            log.w { "auto-select: ${stillSearching.size} episode(s) did not respond in time; marking them as unavailable" }
            statusLock.withLock {
                stillSearching.forEach { index ->
                    statuses[index] = EpisodeAutoSelectStatus(
                        target = targets[index],
                        state = ProviderSearchState.Failed,
                    )
                }
            }
        }
        publishProgress()
        return results
    }
}

private fun StreamItem.toDownloadOption(): DownloadSourceOption? =
    takeIf(::isDownloadCandidate)?.let {
        DownloadSourceOption(
            providerName = addonName,
            providerAddonId = addonId,
            providerManifestUrl = providerManifestUrl(),
            qualityKey = downloadQualityKey(),
            qualityLabel = downloadQualityLabel(),
            stream = it,
        )
    }

internal fun List<DownloadSourceOption>.toDownloadOptions(): List<DownloadSourceOption> =
    distinctBy { option ->
        listOf(option.providerAddonId, option.qualityKey, option.stream.streamLabel).joinToString("|")
    }
        .sortedWith(compareBy<DownloadSourceOption> { it.providerName.lowercase() }.thenBy { it.qualityLabel.lowercase() })

internal object EpisodeDownloadCoordinator {
    suspend fun enqueue(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        targets: List<EpisodeDownloadTarget>,
        selectedOption: DownloadSourceOption,
        removeResolvedPending: Boolean = false,
        queueMode: DownloadQueueMode = DownloadQueueMode.AllAtOnce,
    ): BatchDownloadResult {
        val log = Logger.withTag("DownloadSources")
        var started = 0
        var replaced = 0
        var awaitingSource = 0

        targets.forEach { target ->
            val stream = if (target.videoId == targets.firstOrNull()?.videoId) {
                selectedOption.stream
            } else {
                try {
                    DownloadSourceResolver.findMatchingStream(
                        contentType = contentType,
                        target = target,
                        providerAddonId = selectedOption.providerAddonId,
                        providerName = selectedOption.providerName,
                        providerManifestUrl = selectedOption.providerManifestUrl,
                        qualityKey = selectedOption.qualityKey,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.w(error) { "enqueue: matching stream failed for episode=${target.episodeLogLabel()}" }
                    null
                }
            }
            val resolvedStream = stream?.let { candidate ->
                try {
                    resolveForDownload(candidate, target.seasonNumber, target.episodeNumber)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.w(error) { "enqueue: stream resolution failed for episode=${target.episodeLogLabel()}" }
                    null
                }
            }
            if (resolvedStream == null) {
                queuePendingSearch(
                    contentType = contentType,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    target = target,
                    providerName = selectedOption.providerName,
                    providerAddonId = selectedOption.providerAddonId,
                    providerManifestUrl = selectedOption.providerManifestUrl,
                    qualityKey = selectedOption.qualityKey,
                )
                awaitingSource++
                return@forEach
            }

            val enqueueResult = enqueueResolved(
                contentType = contentType,
                parentMetaId = parentMetaId,
                parentMetaType = parentMetaType,
                title = title,
                logo = logo,
                poster = poster,
                background = background,
                target = target,
                stream = resolvedStream,
                queueMode = queueMode,
            )
            when (enqueueResult) {
                DownloadEnqueueResult.Started -> {
                    started++
                    if (removeResolvedPending) {
                        DownloadsRepository.removePendingSourceSearchForContent(
                            downloadLogicalContentKey(parentMetaId, target.seasonNumber, target.episodeNumber),
                        )
                    }
                }
                DownloadEnqueueResult.Replaced -> {
                    replaced++
                    if (removeResolvedPending) {
                        DownloadsRepository.removePendingSourceSearchForContent(
                            downloadLogicalContentKey(parentMetaId, target.seasonNumber, target.episodeNumber),
                        )
                    }
                }
                DownloadEnqueueResult.MissingUrl,
                DownloadEnqueueResult.UnsupportedFormat,
                DownloadEnqueueResult.P2pDisabled,
                -> {
                    queuePendingSearch(
                        contentType = contentType,
                        parentMetaId = parentMetaId,
                        parentMetaType = parentMetaType,
                        title = title,
                        logo = logo,
                        poster = poster,
                        background = background,
                        target = target,
                        providerName = selectedOption.providerName,
                        providerAddonId = selectedOption.providerAddonId,
                        providerManifestUrl = selectedOption.providerManifestUrl,
                        qualityKey = selectedOption.qualityKey,
                    )
                    awaitingSource++
                }
            }
        }
        return BatchDownloadResult(started = started, replaced = replaced, awaitingSource = awaitingSource)
    }

    /**
     * Enqueues a multi-episode download using automatic source selection. Each episode is
     * resolved independently (its own source + quality pick), so an episode without a
     * downloadable source only goes to the pending-source queue and never blocks the others.
     */
    suspend fun enqueueAuto(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        targets: List<EpisodeDownloadTarget>,
        settings: EpisodeDownloadSettings,
        onProgress: suspend (List<EpisodeAutoSelectStatus>) -> Unit,
    ): BatchDownloadResult {
        val log = Logger.withTag("DownloadSources")
        val matches = DownloadSourceResolver.autoSelectOptions(
            contentType = contentType,
            targets = targets,
            preferredQuality = settings.preferredQuality,
            onProgress = onProgress,
        )
        var started = 0
        var replaced = 0
        var awaitingSource = 0

        matches.forEach { (target, option) ->
            if (option == null) {
                log.w { "enqueue-auto: episode=${target.episodeLogLabel()} has no source; queued as pending search" }
                queuePendingSearch(
                    contentType = contentType,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    target = target,
                    providerName = null,
                    providerAddonId = null,
                    providerManifestUrl = null,
                    qualityKey = null,
                )
                awaitingSource++
                return@forEach
            }

            val resolvedStream = try {
                resolveForDownload(option.stream, target.seasonNumber, target.episodeNumber)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "enqueue-auto: episode=${target.episodeLogLabel()} resolution threw; queued as pending search" }
                null
            }
            if (resolvedStream == null) {
                log.w {
                    "enqueue-auto: episode=${target.episodeLogLabel()} source (${option.providerName}) " +
                        "could not be resolved; queued as pending search"
                }
                queuePendingSearch(
                    contentType = contentType,
                    parentMetaId = parentMetaId,
                    parentMetaType = parentMetaType,
                    title = title,
                    logo = logo,
                    poster = poster,
                    background = background,
                    target = target,
                    providerName = option.providerName,
                    providerAddonId = option.providerAddonId,
                    providerManifestUrl = option.providerManifestUrl,
                    qualityKey = option.qualityKey,
                )
                awaitingSource++
                return@forEach
            }

            val enqueueResult = enqueueResolved(
                contentType = contentType,
                parentMetaId = parentMetaId,
                parentMetaType = parentMetaType,
                title = title,
                logo = logo,
                poster = poster,
                background = background,
                target = target,
                stream = resolvedStream,
                queueMode = settings.downloadMode,
            )
            when (enqueueResult) {
                DownloadEnqueueResult.Started -> {
                    started++
                    log.d { "enqueue-auto: episode=${target.episodeLogLabel()} started via ${option.providerName} ${option.qualityKey}" }
                }
                DownloadEnqueueResult.Replaced -> {
                    replaced++
                    log.d { "enqueue-auto: episode=${target.episodeLogLabel()} replaced existing download via ${option.providerName}" }
                }
                DownloadEnqueueResult.MissingUrl,
                DownloadEnqueueResult.UnsupportedFormat,
                DownloadEnqueueResult.P2pDisabled,
                -> {
                    queuePendingSearch(
                        contentType = contentType,
                        parentMetaId = parentMetaId,
                        parentMetaType = parentMetaType,
                        title = title,
                        logo = logo,
                        poster = poster,
                        background = background,
                        target = target,
                        providerName = option.providerName,
                        providerAddonId = option.providerAddonId,
                        providerManifestUrl = option.providerManifestUrl,
                        qualityKey = option.qualityKey,
                    )
                    awaitingSource++
                }
            }
        }
        return BatchDownloadResult(started = started, replaced = replaced, awaitingSource = awaitingSource)
    }

    private fun enqueueResolved(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        target: EpisodeDownloadTarget,
        stream: StreamItem,
        queueMode: DownloadQueueMode,
    ): DownloadEnqueueResult = try {
        DownloadsRepository.enqueueFromStream(
            contentType = contentType,
            videoId = target.videoId,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = target.seasonNumber,
            episodeNumber = target.episodeNumber,
            episodeTitle = target.title,
            episodeThumbnail = target.thumbnail,
            episodeOverview = target.overview,
            stream = stream,
            queueMode = queueMode,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Logger.withTag("DownloadSources").w(error) {
            "enqueue: enqueue failed for episode=${target.episodeLogLabel()}"
        }
        DownloadEnqueueResult.MissingUrl
    }

    private fun queuePendingSearch(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        target: EpisodeDownloadTarget,
        providerName: String?,
        providerAddonId: String?,
        providerManifestUrl: String?,
        qualityKey: String?,
    ) {
        DownloadsRepository.queuePendingSourceSearch(
            contentType = contentType,
            videoId = target.videoId,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            seasonNumber = target.seasonNumber,
            episodeNumber = target.episodeNumber,
            episodeTitle = target.title,
            episodeThumbnail = target.thumbnail,
            episodeOverview = target.overview,
            providerName = providerName ?: "Unknown provider",
            providerAddonId = providerAddonId ?: "",
            providerManifestUrl = providerManifestUrl,
            qualityKey = qualityKey ?: "source",
        )
    }

    suspend fun retryPending(searchId: String): Boolean {
        val pending = DownloadsRepository.pendingSourceSearch(searchId) ?: return false
        val now = DownloadsClock.nowEpochMs()
        if (pending.status != PendingSourceSearchStatus.Searching) return false
        if (now >= pending.expiresAtEpochMs || pending.attemptCount >= MAX_SOURCE_SEARCH_ATTEMPTS) {
            DownloadsRepository.updatePendingSourceSearch(
                pending.copy(status = PendingSourceSearchStatus.Expired),
            )
            return false
        }
        val target = EpisodeDownloadTarget(
            videoId = pending.videoId,
            parentMetaId = pending.parentMetaId,
            parentMetaType = pending.parentMetaType,
            seasonNumber = pending.seasonNumber,
            episodeNumber = pending.episodeNumber,
            title = pending.episodeTitle,
            thumbnail = pending.episodeThumbnail,
            overview = pending.episodeOverview,
        )
        // A blank provider means auto-select found nothing at all: retry with a
        // fresh automatic pick instead of matching one provider/quality.
        val candidate = if (pending.providerAddonId.isBlank()) {
            DownloadSourceResolver.autoSelectOptions(
                contentType = pending.contentType,
                targets = listOf(target),
                preferredQuality = EpisodeDownloadSettingsStorage.load().preferredQuality,
                onProgress = {},
            ).firstOrNull()?.second?.stream
        } else {
            DownloadSourceResolver.findMatchingStream(
                contentType = pending.contentType,
                target = target,
                providerAddonId = pending.providerAddonId,
                providerName = pending.providerName,
                providerManifestUrl = pending.providerManifestUrl,
                qualityKey = pending.qualityKey,
            )
        }
        val stream = candidate?.let { resolveForDownload(it, pending.seasonNumber, pending.episodeNumber) }

        if (stream == null) {
            DownloadsRepository.updatePendingSourceSearch(
                pending.copy(
                    attemptCount = pending.attemptCount + 1,
                    nextAttemptAtEpochMs = now + sourceSearchRetryDelay(pending.attemptCount),
                ),
            )
            return false
        }

        val result = DownloadsRepository.enqueueFromStream(
            contentType = pending.contentType,
            videoId = pending.videoId,
            parentMetaId = pending.parentMetaId,
            parentMetaType = pending.parentMetaType,
            title = pending.title,
            logo = pending.logo,
            poster = pending.poster,
            background = pending.background,
            seasonNumber = pending.seasonNumber,
            episodeNumber = pending.episodeNumber,
            episodeTitle = pending.episodeTitle,
            episodeThumbnail = pending.episodeThumbnail,
            episodeOverview = pending.episodeOverview,
            stream = stream,
            queueMode = EpisodeDownloadSettingsStorage.load().downloadMode,
        )
        return if (result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Replaced) {
            DownloadsRepository.removePendingSourceSearch(pending.id)
            true
        } else {
            DownloadsRepository.updatePendingSourceSearch(
                pending.copy(
                    attemptCount = pending.attemptCount + 1,
                    nextAttemptAtEpochMs = now + sourceSearchRetryDelay(pending.attemptCount),
                ),
            )
            false
        }
    }

    private suspend fun resolveForDownload(
        stream: StreamItem,
        seasonNumber: Int?,
        episodeNumber: Int?,
    ): StreamItem? {
        if (stream.playableDirectUrl != null) return stream
        if (stream.p2pInfoHash != null) return stream
        if (!DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) return null
        return when (
            val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                stream = stream,
                season = seasonNumber,
                episode = episodeNumber,
            )
        ) {
            is DirectDebridPlayableResult.Success -> resolved.stream
            else -> null
        }
    }
}

internal fun StreamItem.downloadQualityKey(): String {
    val technical = clientResolve?.stream?.raw?.parsed?.resolution
        ?: clientResolve?.stream?.raw?.parsed?.quality
    val text = listOfNotNull(technical, name, title, description)
        .joinToString(" ")
        .lowercase()
    val resolution = Regex("(?<!\\d)(2160|1440|1080|720|576|480|360)p?(?!\\d)").find(text)
        ?.groupValues
        ?.getOrNull(1)
    return resolution?.let { "${it}p" } ?: text
        .replace(Regex("s\\d{1,2}e\\d{1,3}"), "")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
        .take(72)
        .ifBlank { "source" }
}

internal fun StreamItem.downloadQualityLabel(): String =
    clientResolve?.stream?.raw?.parsed?.resolution
        ?: clientResolve?.stream?.raw?.parsed?.quality
        ?: streamLabel

private fun StreamItem.providerManifestUrl(): String? =
    addonId.takeIf { it.startsWith("addon:") }
        ?.substringAfter(':', missingDelimiterValue = "")
        ?.substringAfter(':', missingDelimiterValue = "")
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

private fun isDownloadCandidate(stream: StreamItem): Boolean =
    stream.behaviorHints.clearKeys == null && (
        stream.playableDirectUrl?.isSupportedDownloadUrl() == true ||
            stream.p2pInfoHash != null ||
            DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)
        )

private fun List<DownloadSourceOption>.pickBestForQuality(
    preferred: DownloadPreferredQuality,
): DownloadSourceOption? {
    if (isEmpty()) return null
    val bestByQuality = maxByOrNull { it.downloadOptionQualityHeight() }
    val preferredHeight = preferred.resolution
    if (preferredHeight == null) return bestByQuality

    val exact = firstOrNull { it.downloadOptionQualityHeight() == preferredHeight }
    if (exact != null) return exact

    val closestLower = filter { it.downloadOptionQualityHeight() <= preferredHeight }
        .maxByOrNull { it.downloadOptionQualityHeight() }
    return closestLower ?: bestByQuality
}

internal fun DownloadSourceOption.downloadOptionQualityHeight(): Int {
    val key = qualityKey.lowercase()
    return Regex("(\\d{3,4})p").find(key)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: qualityLabel.parseResolutionHeight()
}

private fun String.parseResolutionHeight(): Int {
    val key = lowercase()
    return Regex("(\\d{3,4})p").find(key)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
}

private fun EpisodeDownloadTarget.episodeLogLabel(): String {
    val season = seasonNumber
    val episode = episodeNumber
    return if (season != null && episode != null) {
        "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
    } else {
        title?.trim()?.takeIf { it.isNotBlank() } ?: videoId
    }
}

private fun sourceSearchRetryDelay(attemptCount: Int): Long = when (attemptCount) {
    0 -> 5L * 60L * 1_000L
    1 -> 15L * 60L * 1_000L
    2 -> 30L * 60L * 1_000L
    else -> 60L * 60L * 1_000L
}

private const val DOWNLOAD_SOURCE_TOTAL_TIMEOUT_MS = 25_000L
private const val MAX_CONCURRENT_EPISODE_SELECTIONS = 3
private const val MAX_SOURCE_SEARCH_ATTEMPTS = 10
