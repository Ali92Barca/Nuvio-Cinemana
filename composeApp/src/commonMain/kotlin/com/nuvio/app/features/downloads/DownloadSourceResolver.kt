package com.nuvio.app.features.downloads

import co.touchlab.kermit.Logger
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.player.CEE_SUBTITLE_ADDON_ID
import com.nuvio.app.features.player.CINEMANA_SUBTITLE_ADDON_ID
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.SubtitleRepository
import com.nuvio.app.features.player.addonSubtitleMatchesLanguage
import com.nuvio.app.features.player.addonSubtitleRequests
import com.nuvio.app.features.player.loadAddonSubtitles
import com.nuvio.app.features.player.normalizeSubtitleProviderAddonId
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import com.nuvio.app.features.streams.StreamsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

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
    val downloadMode: DownloadQueueMode = DownloadQueueMode.OneAtATime,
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
            downloadMode = part(2)?.let(::downloadModeFromKey) ?: DownloadQueueMode.OneAtATime,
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
    /** Episodes placed in the scheduled one-at-a-time queue. */
    val queued: Int = 0,
    /** Episodes skipped because they are already downloaded. */
    val skippedDownloaded: Int = 0,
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
    // Keep variants that differ in description/size/codec: the full source
    // description is what the user chooses by, and variants are the
    // per-episode fallback pool.
    distinctBy { option -> option.batchSourceKey() }
        .sortedWith(
            compareBy<DownloadSourceOption> { it.providerName.lowercase() }
                .thenByDescending { it.downloadOptionQualityHeight() }
                .thenBy { it.stream.streamLabel.lowercase() },
        )

internal object EpisodeDownloadCoordinator {
    private val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var runnerJob: Job? = null
    private val runnerLock = Mutex()
    // Event-driven wakeup: enqueue/completion/failure/resume signal the
    // runner so the next episode starts immediately, with no polling gap.
    private val runnerWake = Channel<Unit>(Channel.CONFLATED)

    /**
     * What the queue runner is doing right now, in Arabic, for the queue
     * card/details page. Null when idle. The UI must never claim the queue
     * is starting while this says it is resolving/retrying/blocked.
     */
    private val _batchActivity = MutableStateFlow<String?>(null)
    val batchActivity: StateFlow<String?> = _batchActivity.asStateFlow()

    /**
     * Queues a whole batch as persisted jobs and starts the scheduled queue.
     * Nothing downloads before this is called (source + subtitle choices are
     * already made); episodes then run exactly one at a time, in order, each
     * resolving its own source (chosen pattern, with fallback) and subtitle.
     * Already-downloaded episodes are skipped automatically.
     */
    suspend fun enqueueBatch(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        targets: List<EpisodeDownloadTarget>,
        pattern: BatchSourcePattern,
        subtitleChoice: BatchSubtitleChoice = BatchSubtitleChoice.NONE,
    ): BatchDownloadResult {
        val log = Logger.withTag("DownloadSources")
        val downloaded = DownloadsRepository.downloadedLogicalKeys()
        val ordered = targets.sortedWith(
            compareBy<EpisodeDownloadTarget> { it.seasonNumber ?: Int.MAX_VALUE }
                .thenBy { it.episodeNumber ?: Int.MAX_VALUE }
                .thenBy { it.videoId },
        )
        val batchId = "batch_${DownloadsClock.nowEpochMs()}_${Random.nextLong().toString(36)}"
        var sequence = DownloadsRepository.nextQueueSequence()
        var queued = 0
        var skipped = 0
        ordered.forEach { target ->
            val key = downloadLogicalContentKey(parentMetaId, target.seasonNumber, target.episodeNumber)
            if (key in downloaded) {
                skipped++
                log.d { "batch: skip already-downloaded episode=${target.episodeLogLabel()}" }
                return@forEach
            }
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
                providerName = pattern.providerName.ifBlank { "تلقائي" },
                providerAddonId = pattern.providerAddonId,
                providerManifestUrl = null,
                qualityKey = pattern.qualityKey.ifBlank {
                    pattern.preferredQualityHeight?.let { "${it}p" } ?: "best"
                },
                batchId = batchId,
                queueSequence = sequence++,
                subtitleChoice = subtitleChoice,
                preferredQualityHeight = pattern.preferredQualityHeight,
            )
            queued++
        }
        log.d { "batch: queued=$queued skippedDownloaded=$skipped batchId=$batchId" }
        // Ask for notification permission when the queue is created so each
        // episode's completion/failure can alert; in-app toast covers denial.
        runCatching { EpisodeReleaseNotificationPlatform.requestAuthorization() }
        ensureBatchRunner()
        return BatchDownloadResult(
            started = 0,
            replaced = 0,
            awaitingSource = 0,
            queued = queued,
            skippedDownloaded = skipped,
        )
    }

    /** Manual provider+quality choice applied to every selected episode. */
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
        queueMode: DownloadQueueMode = DownloadQueueMode.OneAtATime,
        subtitleChoice: BatchSubtitleChoice = BatchSubtitleChoice.NONE,
    ): BatchDownloadResult = enqueueBatch(
        contentType = contentType,
        parentMetaId = parentMetaId,
        parentMetaType = parentMetaType,
        title = title,
        logo = logo,
        poster = poster,
        background = background,
        targets = targets,
        pattern = BatchSourcePattern(
            providerAddonId = selectedOption.providerAddonId,
            providerName = selectedOption.providerName,
            qualityKey = selectedOption.qualityKey,
            qualityHeight = selectedOption.downloadOptionQualityHeight(),
        ),
        subtitleChoice = subtitleChoice,
    )

    /** Automatic quality choice; still one episode at a time, in order. */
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
        subtitleChoice: BatchSubtitleChoice = BatchSubtitleChoice.NONE,
        onProgress: suspend (List<EpisodeAutoSelectStatus>) -> Unit = {},
    ): BatchDownloadResult {
        onProgress(
            targets.map {
                EpisodeAutoSelectStatus(target = it, state = ProviderSearchState.Searching)
            },
        )
        return enqueueBatch(
            contentType = contentType,
            parentMetaId = parentMetaId,
            parentMetaType = parentMetaType,
            title = title,
            logo = logo,
            poster = poster,
            background = background,
            targets = targets,
            pattern = BatchSourcePattern(
                preferredQualityHeight = settings.preferredQuality.resolution,
            ),
            subtitleChoice = subtitleChoice,
        )
    }

    /**
     * Starts (or keeps) the scheduled queue runner. Safe to call from load,
     * enqueue, terminal callbacks and UI: only one runner ever runs, and it
     * exits when the queue is empty or paused. Persisted jobs make the queue
     * survive an app restart; the next ensureLoaded()/screen visit resumes it.
     */
    fun ensureBatchRunner() {
        runnerWake.trySend(Unit)
        if (runnerJob?.isActive == true) return
        runnerJob = runnerScope.launch {
            runnerLock.withLock {
                runBatchQueue()
            }
        }
    }

    private suspend fun runBatchQueue() {
        val log = Logger.withTag("DownloadSources")
        while (true) {
            try {
                val state = DownloadsRepository.uiState.value
                if (state.batchQueuePaused) {
                    // User paused the queue: stay parked until resume signals.
                    _batchActivity.value = null
                    runnerWake.receive()
                    continue
                }
                val jobs = state.runnableBatchQueueJobs
                if (jobs.isEmpty()) {
                    _batchActivity.value = null
                    // A parked Waiting item (priority switch) still runs.
                    DownloadsRepository.promoteWaitingIfIdle()
                    if (DownloadsRepository.uiState.value.items
                            .none { it.status == DownloadStatus.Downloading }
                    ) {
                        runnerWake.receive()
                    } else {
                        withTimeoutOrNull(30_000L) { runnerWake.receive() }
                    }
                    continue
                }
                // Prepare every queued episode together, stopped, even
                // while the first one is downloading (Ali, 2026-12-23:
                // «يجهزهن سوه ويوكفهن ويكمل اول وحده وبالسره حتى كلهن
                // يظهر صورهن ومعلوماتهن»). Resolving a job enqueues it
                // as Waiting whenever a download is running or an earlier
                // episode is waiting, so exactly one transfer still runs
                // at a time, in queue order; the rest sit prepared below
                // with their artwork and info from the start.
                val now = DownloadsClock.nowEpochMs()
                val next = jobs.firstOrNull { it.nextAttemptAtEpochMs <= now }
                if (next == null) {
                    // Only attempted jobs in retry backoff reach here; fresh
                    // jobs are due immediately. A parked Waiting item runs
                    // meanwhile instead of the queue sitting idle.
                    DownloadsRepository.promoteWaitingIfIdle()
                    val waitMs = (jobs.minOf { it.nextAttemptAtEpochMs } - now)
                        .coerceIn(250L, 30_000L)
                    withTimeoutOrNull(waitMs) { runnerWake.receive() }
                    continue
                }
                processBatchJob(next)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // The runner must never die silently: one bad job/attempt
                // used to kill it and the whole queue sat "starting now"
                // forever. Log, surface, and keep going.
                log.w(error) { "batch-runner: iteration failed; continuing" }
                _batchActivity.value =
                    "صار خطأ بتجهيز الحلقة التالية؛ إعادة محاولة تلقائية…"
                withTimeoutOrNull(2_000L) { runnerWake.receive() }
            }
        }
    }

    /** Resolves source (with fallback) + subtitle for one queued episode. */
    private suspend fun processBatchJob(job: PendingEpisodeDownload): Boolean {
        val log = Logger.withTag("DownloadSources")
        val key = downloadLogicalContentKey(job.parentMetaId, job.seasonNumber, job.episodeNumber)
        if (key in DownloadsRepository.downloadedLogicalKeys()) {
            DownloadsRepository.removePendingSourceSearch(job.id)
            return true
        }
        val target = EpisodeDownloadTarget(
            videoId = job.videoId,
            parentMetaId = job.parentMetaId,
            parentMetaType = job.parentMetaType,
            seasonNumber = job.seasonNumber,
            episodeNumber = job.episodeNumber,
            title = job.episodeTitle,
            thumbnail = job.episodeThumbnail,
            overview = job.episodeOverview,
            searchTitle = job.title,
        )
        val pattern = BatchSourcePattern(
            providerAddonId = job.providerAddonId,
            providerName = job.providerName,
            qualityKey = job.qualityKey,
            qualityHeight = job.qualityKey.parseResolutionHeight(),
            preferredQualityHeight = job.preferredQualityHeight,
        )
        _batchActivity.value =
            "جارٍ تجهيز ${target.episodeLogLabel()} من ${job.providerName}…"
        val (started, failureReason) = tryRankedCandidates(
            contentType = job.contentType,
            parentMetaId = job.parentMetaId,
            parentMetaType = job.parentMetaType,
            title = job.title,
            logo = job.logo,
            poster = job.poster,
            background = job.background,
            target = target,
            pattern = pattern,
            subtitleChoice = job.subtitleChoice ?: BatchSubtitleChoice.NONE,
            batchId = job.batchId,
            queueSequence = job.queueSequence,
            fallbackAttemptCount = 0,
            excludedKeys = emptySet(),
            excludedUrls = emptySet(),
        )
        if (started) {
            _batchActivity.value = null
            DownloadsRepository.removePendingSourceSearch(job.id)
            return true
        }
        // Paused/cancelled from the details page while resolving: leave the
        // job exactly as the user left it, do not count an attempt.
        val currentJob = DownloadsRepository.pendingSourceSearch(job.id)
        if (currentJob == null || currentJob.paused) {
            _batchActivity.value = null
            return false
        }
        val attempts = job.attemptCount + 1
        log.w { "batch: episode=${target.episodeLogLabel()} no working source (attempt $attempts)" }
        if (attempts >= MAX_BATCH_JOB_ATTEMPTS) {
            // Leave it as a manual pending search with an Arabic reason; the
            // rest of the queue keeps going instead of hanging on it.
            DownloadsRepository.updatePendingSourceSearch(
                job.copy(
                    batchId = null,
                    attemptCount = attempts,
                    manualChoicePrompted = false,
                    lastError = failureReason
                        ?: "ما لكينا مصدر شغال لهذه الحلقة بعد $attempts محاولات. اختر مصدراً يدوياً أو أعد المحاولة لاحقاً.",
                    nextAttemptAtEpochMs = DownloadsClock.nowEpochMs() + 5L * 60L * 1_000L,
                    expiresAtEpochMs = DownloadsClock.nowEpochMs() + 24L * 60L * 60L * 1_000L,
                ),
            )
        } else {
            DownloadsRepository.updatePendingSourceSearch(
                job.copy(
                    attemptCount = attempts,
                    lastError = failureReason
                        ?: "المصدر المختار غير متاح حالياً؛ إعادة محاولة تلقائية بعد قليل، وباقي الحلقات تكمل بالترتيب.",
                    nextAttemptAtEpochMs = DownloadsClock.nowEpochMs() + attempts * 45_000L,
                ),
            )
        }
        return false
    }

    /**
     * Tries ranked matching sources for one episode until one resolves and
     * enqueues. Returns true when a download was started/queued.
     */
    private suspend fun tryRankedCandidates(
        contentType: String,
        parentMetaId: String,
        parentMetaType: String,
        title: String,
        logo: String?,
        poster: String?,
        background: String?,
        target: EpisodeDownloadTarget,
        pattern: BatchSourcePattern,
        subtitleChoice: BatchSubtitleChoice,
        batchId: String?,
        queueSequence: Long,
        fallbackAttemptCount: Int,
        excludedKeys: Set<String>,
        excludedUrls: Set<String>,
    ): Pair<Boolean, String?> {
        val log = Logger.withTag("DownloadSources")
        val options = try {
            DownloadSourceResolver.resolveOptions(contentType, target, onProgress = {})
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w(error) { "batch: source resolution failed episode=${target.episodeLogLabel()}" }
            emptyList()
        }
        val ranked = rankBatchSourceOptions(options, pattern, excludedKeys)
            .filter { option ->
                option.stream.playableDirectUrl == null ||
                    option.stream.playableDirectUrl !in excludedUrls
            }
        var lastReason: String? = when {
            options.isEmpty() -> "ما وصلت مصادر لهذه الحلقة حالياً؛ إعادة محاولة تلقائية بعد قليل."
            ranked.isEmpty() -> "المصادر المتوفرة ما تطابق اختيارك حالياً؛ إعادة محاولة تلقائية بعد قليل."
            else -> null
        }
        for (option in ranked.take(MAX_FALLBACK_CANDIDATES_PER_EPISODE)) {
            // Debrid/torrent resolution gets a hard timeout: a hung
            // StremThru/Torz resolve used to park the whole queue forever
            // behind a "starting now" label.
            val resolved = try {
                withTimeoutOrNull(CANDIDATE_RESOLVE_TIMEOUT_MS) {
                    resolveForDownload(option.stream, target.seasonNumber, target.episodeNumber)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "batch: candidate resolve failed ${option.providerName}" }
                null
            }
            if (resolved == null) {
                lastReason =
                    "تعذر تجهيز مصدر ${option.providerName} (مهلة أو رفض)؛ تجربة مصدر بديل…"
                continue
            }
            val (subtitle, includeStreamSubtitles) = resolveBatchSubtitle(
                choice = subtitleChoice,
                contentType = contentType,
                target = target,
                stream = resolved,
            )
            val result = enqueueResolved(
                contentType = contentType,
                parentMetaId = parentMetaId,
                parentMetaType = parentMetaType,
                title = title,
                logo = logo,
                poster = poster,
                background = background,
                target = target,
                stream = resolved,
                queueMode = DownloadQueueMode.OneAtATime,
                selectedExternalSubtitle = subtitle,
                batchId = batchId,
                queueSequence = queueSequence,
                sourceQualityKey = option.qualityKey,
                subtitleChoice = subtitleChoice,
                includeStreamSubtitles = includeStreamSubtitles,
                fallbackAttemptCount = fallbackAttemptCount,
            )
            if (result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Replaced) {
                log.d {
                    "batch: episode=${target.episodeLogLabel()} via ${option.providerName} " +
                        "${option.qualityKey} subtitle=${subtitleChoice.mode}"
                }
                return true to null
            }
            lastReason = when (result) {
                DownloadEnqueueResult.P2pDisabled ->
                    "هذا المصدر تورنت (P2P) وهو معطّل بالإعدادات؛ فعّله أو اختر مصدراً آخر."
                DownloadEnqueueResult.UnsupportedFormat ->
                    "صيغة هذا المصدر غير مدعومة للتحميل؛ تجربة مصدر بديل…"
                else -> "تعذر بدء التحميل من ${option.providerName}؛ تجربة مصدر بديل…"
            }
            log.w { "batch: enqueue rejected ${option.providerName} result=$result; trying next source" }
        }
        return false to lastReason
    }

    /**
     * Stall/failure fallback for an active batch item: next ranked matching
     * source for the same episode, same queue position and subtitle choice.
     * If none works the episode fails with an Arabic reason and the queue
     * moves to the next episode.
     */
    suspend fun fallbackAfterFailure(item: DownloadItem, reason: String) {
        val log = Logger.withTag("DownloadSources")
        val current = DownloadsRepository.uiState.value.items.firstOrNull { it.id == item.id }
        if (current == null || current.status == DownloadStatus.Completed ||
            current.status == DownloadStatus.Paused
        ) {
            ensureBatchRunner()
            return
        }
        val target = EpisodeDownloadTarget(
            videoId = item.videoId,
            parentMetaId = item.parentMetaId,
            parentMetaType = item.parentMetaType,
            seasonNumber = item.seasonNumber,
            episodeNumber = item.episodeNumber,
            title = item.episodeTitle,
            thumbnail = item.episodeThumbnail,
            overview = item.episodeOverview,
            searchTitle = item.title,
        )
        val pattern = BatchSourcePattern(
            providerAddonId = item.providerAddonId.orEmpty(),
            providerName = item.providerName,
            qualityKey = item.sourceQualityKey.orEmpty(),
            qualityHeight = item.sourceQualityKey.orEmpty().parseResolutionHeight(),
        )
        val (started, _) = tryRankedCandidates(
            contentType = item.contentType,
            parentMetaId = item.parentMetaId,
            parentMetaType = item.parentMetaType,
            title = item.title,
            logo = item.logo,
            poster = item.poster,
            background = item.background,
            target = target,
            pattern = pattern,
            subtitleChoice = item.subtitleChoice ?: BatchSubtitleChoice.NONE,
            batchId = item.batchId,
            queueSequence = item.queueSequence,
            fallbackAttemptCount = item.fallbackAttemptCount + 1,
            excludedKeys = emptySet(),
            excludedUrls = setOf(item.sourceUrl),
        )
        if (!started) {
            log.w { "batch: fallback exhausted episode=${target.episodeLogLabel()} reason=$reason" }
            DownloadsRepository.markItemFailed(
                item.id,
                arabicDownloadFailureReason(reason) +
                    " جرّبنا مصادر بديلة وما اشتغلت؛ القائمة تكمل للحلقة التالية.",
            )
        }
        ensureBatchRunner()
    }

    /**
     * Resolves this episode's subtitle for the batch choice. A subtitle
     * failure returns no subtitle and never loses the video download.
     * Returns the subtitle to save beside the video (same basename, handled
     * by DownloadSubtitles) and whether stream-carried subtitles are kept.
     */
    private suspend fun resolveBatchSubtitle(
        choice: BatchSubtitleChoice,
        contentType: String,
        target: EpisodeDownloadTarget,
        stream: StreamItem,
    ): Pair<StreamSubtitle?, Boolean> {
        val log = Logger.withTag("DownloadSources")
        return try {
            when (choice.mode) {
                BatchSubtitleMode.None -> null to false
                BatchSubtitleMode.SourceMatched -> {
                    val targets = favoriteSubtitleTargets()
                    val fromStream = stream.externalSubtitles
                        .sortedBy { subtitle ->
                            val rank = targets.indexOfFirst { targetLanguage ->
                                subtitle.language.equals(targetLanguage, ignoreCase = true) ||
                                    (targetLanguage == "ar" &&
                                        subtitle.language.lowercase() in setOf("ara", "arabic"))
                            }
                            if (rank < 0) Int.MAX_VALUE else rank
                        }
                        .firstOrNull { subtitle ->
                            targets.any { targetLanguage ->
                                subtitle.language.equals(targetLanguage, ignoreCase = true) ||
                                    (targetLanguage == "ar" &&
                                        subtitle.language.lowercase() in setOf("ara", "arabic"))
                            }
                        }
                    if (fromStream != null) return fromStream to false
                    // Cinemana source → Cinemana subtitle add-on, CEE → CEE.
                    val sourceId = normalizeSubtitleProviderAddonId(stream.addonId)
                    val requests = addonSubtitleRequests(contentType, target.videoId)
                        .filter { request ->
                            normalizeSubtitleProviderAddonId(request.addonId) == sourceId &&
                                sourceId in setOf(CINEMANA_SUBTITLE_ADDON_ID, CEE_SUBTITLE_ADDON_ID)
                        }
                    val fetched = if (requests.isEmpty()) {
                        emptyList()
                    } else {
                        loadAddonSubtitles(requests)
                    }
                    val picked = targets.firstNotNullOfOrNull { targetLanguage ->
                        fetched.firstOrNull { addonSubtitleMatchesLanguage(it, targetLanguage) }
                    }
                    picked?.toDownloadStreamSubtitle() to false
                }
                BatchSubtitleMode.ExternalAddon -> {
                    var accumulated: List<AddonSubtitle> = emptyList()
                    var picked: AddonSubtitle? = null
                    withTimeoutOrNull(SUBTITLE_RESOLVE_TIMEOUT_MS) {
                        SubtitleRepository.externalAddonSubtitles(contentType, target.videoId)
                            .first { batch ->
                                accumulated = accumulated + batch.subtitles
                                picked = pickBatchAddonSubtitle(accumulated, choice)
                                val exactAddon = normalizeSubtitleProviderAddonId(choice.addonId)
                                val exact = accumulated.any { subtitle ->
                                    normalizeSubtitleProviderAddonId(subtitle.addonId) == exactAddon &&
                                        choice.language != null &&
                                        addonSubtitleMatchesLanguage(subtitle, choice.language)
                                }
                                exact || batch.pendingAddons == 0
                            }
                    }
                    if (picked == null) {
                        log.w { "batch: no external subtitle for episode=${target.episodeLogLabel()}; video continues" }
                    }
                    picked?.toDownloadStreamSubtitle() to false
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w(error) { "batch: subtitle resolution failed; video continues without it" }
            null to false
        }
    }

    private fun favoriteSubtitleTargets(): List<String> {
        PlayerSettingsRepository.ensureLoaded()
        val settings = PlayerSettingsRepository.uiState.value
        return downloadSubtitleLanguageTargets(
            settings.preferredSubtitleLanguage,
            settings.secondaryPreferredSubtitleLanguage,
        )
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
        selectedExternalSubtitle: StreamSubtitle? = null,
        batchId: String? = null,
        queueSequence: Long? = null,
        sourceQualityKey: String? = null,
        subtitleChoice: BatchSubtitleChoice? = null,
        includeStreamSubtitles: Boolean = true,
        fallbackAttemptCount: Int = 0,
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
            selectedExternalSubtitle = selectedExternalSubtitle,
            subtitleSelectionMade = true,
            batchId = batchId,
            queueSequence = queueSequence,
            sourceQualityKey = sourceQualityKey,
            subtitleChoice = subtitleChoice,
            includeStreamSubtitles = includeStreamSubtitles,
            fallbackAttemptCount = fallbackAttemptCount,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        Logger.withTag("DownloadSources").w(error) {
            "enqueue: enqueue failed for episode=${target.episodeLogLabel()}"
        }
        DownloadEnqueueResult.MissingUrl
    }

    suspend fun retryPending(searchId: String): Boolean {
        val pending = DownloadsRepository.pendingSourceSearch(searchId) ?: return false
        if (pending.isBatchQueueJob) {
            // Batch jobs run through the ordered queue, not in parallel.
            DownloadsRepository.updatePendingSourceSearch(
                pending.copy(
                    attemptCount = 0,
                    paused = false,
                    nextAttemptAtEpochMs = DownloadsClock.nowEpochMs(),
                    lastError = null,
                ),
            )
            ensureBatchRunner()
            return true
        }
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
        val pattern = BatchSourcePattern(
            providerAddonId = pending.providerAddonId,
            providerName = pending.providerName,
            qualityKey = pending.qualityKey,
            qualityHeight = pending.qualityKey.parseResolutionHeight(),
            preferredQualityHeight = pending.preferredQualityHeight,
        )
        val (started, _) = tryRankedCandidates(
            contentType = pending.contentType,
            parentMetaId = pending.parentMetaId,
            parentMetaType = pending.parentMetaType,
            title = pending.title,
            logo = pending.logo,
            poster = pending.poster,
            background = pending.background,
            target = target,
            pattern = pattern,
            subtitleChoice = pending.subtitleChoice ?: BatchSubtitleChoice.NONE,
            batchId = null,
            queueSequence = pending.queueSequence,
            fallbackAttemptCount = 0,
            excludedKeys = emptySet(),
            excludedUrls = emptySet(),
        )
        return if (started) {
            DownloadsRepository.removePendingSourceSearch(pending.id)
            true
        } else {
            DownloadsRepository.updatePendingSourceSearch(
                pending.copy(
                    attemptCount = pending.attemptCount + 1,
                    nextAttemptAtEpochMs = now + sourceSearchRetryDelay(pending.attemptCount),
                    lastError = "ما لكينا مصدر شغال حالياً؛ إعادة محاولة لاحقاً.",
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

private const val MAX_BATCH_JOB_ATTEMPTS = 3
private const val MAX_FALLBACK_CANDIDATES_PER_EPISODE = 6
private const val SUBTITLE_RESOLVE_TIMEOUT_MS = 25_000L
private const val CANDIDATE_RESOLVE_TIMEOUT_MS = 20_000L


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
