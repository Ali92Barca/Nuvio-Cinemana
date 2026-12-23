package com.nuvio.app.features.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import nuvio.composeapp.generated.resources.downloads_file_unavailable
import com.nuvio.app.core.ui.NuvioActionLabel
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_delete
import nuvio.composeapp.generated.resources.action_delete_confirm_message
import nuvio.composeapp.generated.resources.compose_settings_root_downloads_title
import nuvio.composeapp.generated.resources.downloads_delete_message
import nuvio.composeapp.generated.resources.downloads_delete_title
import nuvio.composeapp.generated.resources.downloads_empty_message
import nuvio.composeapp.generated.resources.downloads_empty_title
import nuvio.composeapp.generated.resources.downloads_episodes
import nuvio.composeapp.generated.resources.downloads_open_directory
import nuvio.composeapp.generated.resources.downloads_open_directory_failed
import nuvio.composeapp.generated.resources.downloads_section_downloaded
import nuvio.composeapp.generated.resources.downloads_show_downloads
import nuvio.composeapp.generated.resources.downloads_titles
import nuvio.composeapp.generated.resources.downloads_watched_count
import nuvio.composeapp.generated.resources.downloads_pending_cancelled
import nuvio.composeapp.generated.resources.downloads_awaiting_source
import nuvio.composeapp.generated.resources.downloads_pending_episode_count
import nuvio.composeapp.generated.resources.episodes_season
import nuvio.composeapp.generated.resources.episodes_specials
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun DownloadsScreen(
    onBack: () -> Unit,
    onOpenDownload: (DownloadItem) -> Unit,
    onOpenDetails: (DownloadItem) -> Unit,
    initialShowId: String? = null,
    isRootTab: Boolean = false,
    onNavigateToShow: ((showId: String, title: String) -> Unit)? = null,
    onBackFromShow: (() -> Unit)? = null,
) {
    val downloadState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchProgressState by remember {
        WatchProgressRepository.ensureLoaded()
        WatchProgressRepository.uiState
    }.collectAsStateWithLifecycle()
    val watchedState by remember {
        WatchedRepository.ensureLoaded()
        WatchedRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(downloadState.completedItems.size) {
        DownloadsRepository.markCompletedSeen()
    }
    // Resume the persisted scheduled queue whenever downloads are opened.
    LaunchedEffect(Unit) {
        EpisodeDownloadCoordinator.ensureBatchRunner()
    }

    val completedFiles = remember(downloadState.items) { downloadState.completedItems }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var unavailableIds by remember(completedFiles) { mutableStateOf(emptySet<String>()) }
    val unavailableMessage = stringResource(Res.string.downloads_file_unavailable)
    LaunchedEffect(lifecycle, completedFiles) {
        if (completedFiles.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                unavailableIds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    completedFiles.filter { item ->
                        DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName) == null
                    }.mapTo(mutableSetOf()) { it.id }
                }
                kotlinx.coroutines.delay(2_000)
            }
        }
    }
    val uiState = remember(downloadState, unavailableIds, unavailableMessage) {
        if (unavailableIds.isEmpty()) downloadState else downloadState.copy(
            items = downloadState.items.map { item ->
                if (item.id in unavailableIds) item.copy(errorMessage = unavailableMessage) else item
            },
        )
    }

    var selectedShowId by rememberSaveable(initialShowId) { mutableStateOf(initialShowId) }
    var queueDetailsShowId by rememberSaveable { mutableStateOf<String?>(null) }
    val batchActivity by EpisodeDownloadCoordinator.batchActivity.collectAsStateWithLifecycle()
    var actionsItemId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteItemId by rememberSaveable { mutableStateOf<String?>(null) }
    val speeds = rememberDownloadSpeeds(uiState.items)
    val watchStatusOf = remember(watchProgressState, watchedState) {
        { item: DownloadItem -> item.watchStatus(watchProgressState) }
    }
    com.nuvio.app.core.ui.PlatformBackHandler(enabled = isRootTab && selectedShowId != null) { selectedShowId = null }
    PlatformBackHandler(enabled = queueDetailsShowId != null) { queueDetailsShowId = null }
    val openDownloadsDirectoryFailedText = stringResource(Res.string.downloads_open_directory_failed)
    val pendingCancelledText = stringResource(Res.string.downloads_pending_cancelled)
    val scope = rememberCoroutineScope()
    val pendingGroups = remember(uiState.pendingSourceSearches) {
        uiState.activeSourceSearches.groupByShow()
    }
    var pendingChoiceGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissedPromptKeys by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val pendingChoiceGroup = remember(pendingChoiceGroupId, pendingGroups) {
        pendingGroups.firstOrNull { it.parentMetaId == pendingChoiceGroupId }
    }
    LaunchedEffect(pendingGroups, pendingChoiceGroupId, dismissedPromptKeys) {
        if (pendingChoiceGroupId != null) return@LaunchedEffect
        val group = pendingGroups.firstOrNull { group ->
            group.searches.any { it.manualChoicePrompted && !it.isBatchQueueJob } &&
                group.parentMetaId !in dismissedPromptKeys
        }
        pendingChoiceGroupId = group?.parentMetaId
    }
    val selectedShowTitle = remember(selectedShowId, uiState.items) {
        selectedShowId?.let { showId ->
            uiState.items.firstOrNull { it.isEpisode && it.parentMetaId == showId }?.title
        }
    }
    val onOpenActions: (DownloadItem) -> Unit = { actionsItemId = it.id }

    PlatformBackHandler(enabled = selectedShowId != null && onBackFromShow == null) {
        selectedShowId = null
    }

    NuvioScreen {
        stickyHeader {
            NuvioScreenHeader(
                title = when {
                    queueDetailsShowId != null -> "قائمة التحميل"
                    selectedShowId == null ->
                        stringResource(Res.string.compose_settings_root_downloads_title)
                    else -> selectedShowTitle
                        ?: stringResource(Res.string.downloads_show_downloads)
                },
                onBack = if (isRootTab && selectedShowId == null &&
                    queueDetailsShowId == null
                ) {
                    null
                } else {
                    ({
                        when {
                            queueDetailsShowId != null -> queueDetailsShowId = null
                            selectedShowId != null ->
                                onBackFromShow?.invoke() ?: run { selectedShowId = null }
                            else -> onBack()
                        }
                    })
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (!DownloadsPlatformDownloader.openDownloadsDirectory()) {
                                NuvioToastController.show(openDownloadsDirectoryFailedText)
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = stringResource(Res.string.downloads_open_directory),
                        )
                    }
                },
            )
        }

        val showId = selectedShowId
        val queueShowId = queueDetailsShowId
        if (queueShowId != null) {
            downloadsQueueDetailsContent(
                showId = queueShowId,
                items = uiState.items,
                pendingJobs = uiState.batchQueueJobs
                    .filter { it.parentMetaId == queueShowId },
                batchQueuePaused = uiState.batchQueuePaused,
                batchActivity = batchActivity,
                speeds = speeds,
            )
        } else if (showId == null) {
            downloadsRootContent(
                items = uiState.items,
                pendingGroups = pendingGroups,
                onOpenPending = { group -> pendingChoiceGroupId = group.parentMetaId },
                onContinueSearching = { group ->
                    scope.launch {
                        kotlinx.coroutines.coroutineScope {
                            group.searches.map { search ->
                                async { EpisodeDownloadCoordinator.retryPending(search.id) }
                            }.forEach { it.await() }
                        }
                    }
                },
                onCancelPending = { group ->
                    group.searches.forEach { DownloadsRepository.removePendingSourceSearch(it.id) }
                    NuvioToastController.show(pendingCancelledText)
                },
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                batchQueuePaused = uiState.batchQueuePaused,
                batchActivity = batchActivity,
                onOpenQueue = { group -> queueDetailsShowId = group.parentMetaId },
                onPlay = onOpenDownload,
                onOpenShow = { item ->
                    onNavigateToShow?.invoke(item.parentMetaId, item.title) ?: run { selectedShowId = item.parentMetaId }
                },
                onOpenActions = onOpenActions,
            )
        } else {
            downloadsShowContent(
                episodes = uiState.items
                    .filter { it.isEpisode && it.parentMetaId == showId }
                    .sortedForSeriesDownloads(),
                allItems = uiState.items,
                speeds = speeds,
                watchStatusOf = watchStatusOf,
                onPlay = onOpenDownload,
                onOpenActions = onOpenActions,
            )
        }
    }

    val actionsItem = actionsItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    DownloadActionSheet(
        item = actionsItem,
        watchStatus = actionsItem?.let(watchStatusOf) ?: DownloadWatchStatus(),
        onDismiss = { actionsItemId = null },
        onPlay = { actionsItem?.let(onOpenDownload) },
        onToggleTransfer = { actionsItem?.toggleTransfer() },
        onOpenDetails = { actionsItem?.let(onOpenDetails) },
        onDelete = { deleteItemId = actionsItem?.id },
    )

    val deleteItem = deleteItemId?.let { id -> uiState.items.firstOrNull { it.id == id } }
    if (deleteItem != null) {
        DeleteDownloadDialog(
            item = deleteItem,
            onConfirm = {
                DownloadsRepository.cancelDownload(deleteItem.id)
                deleteItemId = null
            },
            onDismiss = { deleteItemId = null },
        )
    }

    pendingChoiceGroup?.let { group ->
        PendingSourceChoiceSheet(
            group = group,
            onDismiss = {
                pendingChoiceGroupId = null
                dismissedPromptKeys = (dismissedPromptKeys + group.parentMetaId).distinct()
            },
        )
    }
}

private fun LazyListScope.downloadsRootContent(
    items: List<DownloadItem>,
    pendingGroups: List<PendingShowGroup> = emptyList(),
    batchQueuePaused: Boolean = false,
    batchActivity: String? = null,
    onOpenQueue: (PendingShowGroup) -> Unit = {},
    onOpenPending: (PendingShowGroup) -> Unit = {},
    onContinueSearching: (PendingShowGroup) -> Unit = {},
    onCancelPending: (PendingShowGroup) -> Unit = {},
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenShow: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (items.isEmpty() && pendingGroups.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(
                title = stringResource(Res.string.downloads_empty_title),
                message = stringResource(Res.string.downloads_empty_message),
            )
        }
        return
    }

    val activeItems = items.filter { it.status != DownloadStatus.Completed }
    val entries = items.downloadedEntries()
    // Every queued episode belongs below, in «التحميلات الجارية والقائمة»,
    // from queue creation (Ali: «اريد تلقائي ينزلن جوه مثل حلقة 38») —
    // never stuck in the upper waiting section until resume is pressed.
    val queuedJobs = pendingGroups
        .flatMap { it.searches }
        .filter { it.isBatchQueueJob }
        .sortedBy { it.queueSequence }

    if (pendingGroups.isNotEmpty()) {
        item(key = "pending_header") {
            SectionHeader(
                title = if (pendingGroups.any { group ->
                        group.searches.any { it.isBatchQueueJob }
                    }
                ) {
                    "قائمة التحميل بالترتيب"
                } else {
                    stringResource(Res.string.downloads_awaiting_source)
                },
            )
        }
        items(items = pendingGroups, key = { "pending:${it.parentMetaId}" }) { group ->
            PendingShowRow(
                group = group,
                batchQueuePaused = batchQueuePaused,
                batchActivity = batchActivity,
                hasActiveDownload = items.any { it.status == DownloadStatus.Downloading },
                onOpenQueue = { onOpenQueue(group) },
                onChooseSources = { onOpenPending(group) },
                onContinueSearching = { onContinueSearching(group) },
                onCancel = { onCancelPending(group) },
            )
        }
    }

    if (items.isNotEmpty()) item(key = "summary") {
        val titleCount = items.distinctBy { it.parentMetaId }.size
        SummaryText(
            listOf(
                pluralStringResource(Res.plurals.downloads_titles, titleCount, titleCount),
                formatBytes(items.sumOf { it.sizeOnDiskBytes }),
            ),
        )
    }

    if (activeItems.isNotEmpty() || queuedJobs.isNotEmpty()) {
        item(key = "active_header") {
            val hasDownloading = activeItems.any { it.status == DownloadStatus.Downloading }
            val hasPaused = activeItems.any { it.status == DownloadStatus.Paused }
            SectionHeader(
                title = "التحميلات الجارية والقائمة",
                actionText = when {
                    batchQueuePaused -> "استئناف القائمة"
                    hasDownloading || activeItems.any { it.status == DownloadStatus.Waiting } ||
                        queuedJobs.isNotEmpty() ->
                        "إيقاف القائمة مؤقتاً"
                    hasPaused -> "استئناف القائمة"
                    else -> null
                },
                onAction = {
                    if (batchQueuePaused || hasPaused && !hasDownloading) {
                        DownloadsRepository.resumeBatchQueue()
                    } else {
                        DownloadsRepository.pauseBatchQueue()
                    }
                },
            )
        }
        if (activeItems.any { it.status == DownloadStatus.Failed }) {
            item(key = "retry_failed_only") {
                PendingRowAction(
                    label = "إعادة محاولة الفاشلة فقط",
                    onClick = { DownloadsRepository.retryFailedDownloads() },
                )
            }
        }
        items(items = activeItems, key = { it.id }) { item ->
            ActiveDownloadRow(
                item = item,
                speedBytesPerSecond = speeds[item.id],
                inShowPage = false,
                onToggle = item::toggleTransfer,
                onOpenActions = { onOpenActions(item) },
                queuePosition = batchQueuePosition(
                    items.map { BatchQueueEntry(it.id, it.status, it.queueSequence) },
                    item.id,
                ),
            )
        }

        // Queued episodes sit here automatically from creation, below the
        // running download — no resume press needed to move them down.
        items(items = queuedJobs, key = { "queued-job:${it.id}" }) { job ->
            val episode = listOfNotNull(
                job.seasonNumber?.let { season ->
                    job.episodeNumber?.let { episode -> "S$season E$episode" }
                },
                job.episodeTitle,
            ).joinToString(" • ").ifBlank { job.title }
            val status = when {
                job.paused || batchQueuePaused ->
                    "متوقفة مؤقتاً • ${job.providerName} • ${job.qualityKey}"
                job.lastError != null -> job.lastError
                batchActivity != null &&
                    job.id == queuedJobs.firstOrNull { !it.paused }?.id -> batchActivity
                else -> "في قائمة الانتظار • ${job.providerName} • ${job.qualityKey}"
            }
            QueueEpisodeRow(
                title = job.title,
                status = "$episode\n$status",
                imageUrl = job.landscapeArtwork(),
                actions = buildList {
                    if (!job.paused) {
                        add("إيقاف مؤقت" to {
                            DownloadsRepository.pausePendingQueueJob(job.id)
                        })
                    }
                    add("استئناف" to {
                        DownloadsRepository.prioritizePendingQueueJob(job.id)
                    })
                    add("إلغاء" to {
                        DownloadsRepository.removePendingSourceSearch(job.id)
                    })
                },
            )
        }
    }

    if (entries.isNotEmpty()) {
        item(key = "downloaded_header") {
            SectionHeader(title = stringResource(Res.string.downloads_section_downloaded))
        }
        items(items = entries, key = { it.key }) { entry ->
            when (entry) {
                is DownloadedEntry.Movie -> DownloadedMovieRow(
                    item = entry.item,
                    watchStatus = watchStatusOf(entry.item),
                    onPlay = { onPlay(entry.item) },
                    onOpenActions = { onOpenActions(entry.item) },
                )
                is DownloadedEntry.Show -> DownloadedShowRow(
                    cover = entry.episodes.first(),
                    episodeCount = entry.episodes.size,
                    sizeBytes = entry.episodes.sumOf { it.sizeOnDiskBytes },
                    downloadingCount = entry.downloadingCount,
                    onOpen = { onOpenShow(entry.episodes.first()) },
                )
            }
        }
    }
}

private fun LazyListScope.downloadsShowContent(
    episodes: List<DownloadItem>,
    allItems: List<DownloadItem> = episodes,
    speeds: Map<String, Long>,
    watchStatusOf: (DownloadItem) -> DownloadWatchStatus,
    onPlay: (DownloadItem) -> Unit,
    onOpenActions: (DownloadItem) -> Unit,
) {
    if (episodes.isEmpty()) {
        item(key = "empty") {
            DownloadsEmptyState(title = stringResource(Res.string.downloads_empty_title))
        }
        return
    }

    item(key = "summary") {
        val watchedCount = episodes.count { watchStatusOf(it).isWatched }
        SummaryText(
            listOfNotNull(
                pluralStringResource(Res.plurals.downloads_episodes, episodes.size, episodes.size),
                formatBytes(episodes.sumOf { it.sizeOnDiskBytes }),
                stringResource(Res.string.downloads_watched_count, watchedCount).takeIf { watchedCount > 0 },
            ),
        )
    }

    episodes
        .groupBy { it.seasonNumber ?: 0 }
        .toList()
        .sortedBy { (season, _) -> season }
        .forEach { (season, seasonEpisodes) ->
            item(key = "season_$season") {
                SectionHeader(
                    title = if (season == 0) {
                        stringResource(Res.string.episodes_specials)
                    } else {
                        stringResource(Res.string.episodes_season, season)
                    },
                    detail = listOf(
                        pluralStringResource(Res.plurals.downloads_episodes, seasonEpisodes.size, seasonEpisodes.size),
                        formatBytes(seasonEpisodes.sumOf { it.sizeOnDiskBytes }),
                    ).joinToString(DownloadTextSeparator),
                )
            }
            items(items = seasonEpisodes, key = { it.id }) { item ->
                if (item.status == DownloadStatus.Completed) {
                    DownloadedEpisodeRow(
                        item = item,
                        watchStatus = watchStatusOf(item),
                        onPlay = { onPlay(item) },
                        onOpenActions = { onOpenActions(item) },
                    )
                } else {
                    ActiveDownloadRow(
                        item = item,
                        speedBytesPerSecond = speeds[item.id],
                        inShowPage = true,
                        onToggle = item::toggleTransfer,
                        onOpenActions = { onOpenActions(item) },
                        queuePosition = batchQueuePosition(
                            allItems.map {
                                BatchQueueEntry(it.id, it.status, it.queueSequence)
                            },
                            item.id,
                        ),
                    )
                }
            }
        }
}

@Composable
private fun SummaryText(parts: List<String>) {
    Text(
        text = parts.joinToString(DownloadTextSeparator),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textSecondary,
    )
}

@Composable
private fun SectionHeader(
    title: String,
    detail: String? = null,
    actionText: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTokens.Space.s8),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NuvioSectionLabel(text = title)
        when {
            actionText != null -> NuvioActionLabel(text = actionText, onClick = onAction)
            detail != null -> Text(
                text = detail,
                style = MaterialTheme.nuvioTypeScale.bodySm,
                color = MaterialTheme.nuvio.colors.textMuted,
            )
        }
    }
}

@Composable
private fun DownloadsEmptyState(
    title: String,
    message: String? = null,
) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTokens.Space.s24, vertical = NuvioTokens.Space.s64),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s8),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = NuvioTokens.Space.s8)
                .size(NuvioTokens.Space.s64)
                .clip(tokens.shapes.avatar)
                .background(tokens.colors.surfaceCard),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = tokens.colors.textMuted,
                modifier = Modifier.size(NuvioTokens.Icon.xl),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = tokens.colors.textPrimary,
            textAlign = TextAlign.Center,
        )
        if (message != null) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textMuted,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DeleteDownloadDialog(
    item: DownloadItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val name = listOfNotNull(item.title, item.episodeCode()).joinToString(" ")
    val sizeBytes = item.sizeOnDiskBytes
    NuvioStatusModal(
        title = stringResource(Res.string.downloads_delete_title, name),
        message = if (sizeBytes > 0L) {
            stringResource(Res.string.downloads_delete_message, formatBytes(sizeBytes))
        } else {
            stringResource(Res.string.action_delete_confirm_message)
        },
        isVisible = true,
        destructive = true,
        confirmText = stringResource(Res.string.action_delete),
        dismissText = stringResource(Res.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

private sealed interface DownloadedEntry {
    val key: String
    val addedAtEpochMs: Long

    data class Movie(val item: DownloadItem) : DownloadedEntry {
        override val key: String get() = item.id
        override val addedAtEpochMs: Long get() = item.createdAtEpochMs
    }

    data class Show(
        val episodes: List<DownloadItem>,
        val downloadingCount: Int,
    ) : DownloadedEntry {
        override val key: String get() = "show:${episodes.first().parentMetaId}"
        override val addedAtEpochMs: Long get() = episodes.maxOf { it.createdAtEpochMs }
    }
}

private fun List<DownloadItem>.downloadedEntries(): List<DownloadedEntry> {
    val completed = filter { it.status == DownloadStatus.Completed }
    val downloadingByShow = filter { it.isEpisode && it.status != DownloadStatus.Completed }
        .groupingBy { it.parentMetaId }
        .eachCount()
    val movies = completed
        .filterNot { it.isEpisode }
        .map { DownloadedEntry.Movie(it) }
    val shows = completed
        .filter { it.isEpisode }
        .groupBy { it.parentMetaId }
        .map { (showId, episodes) ->
            DownloadedEntry.Show(
                episodes = episodes.sortedForSeriesDownloads(),
                downloadingCount = downloadingByShow[showId] ?: 0,
            )
        }
    return (movies + shows).sortedByDescending { it.addedAtEpochMs }
}

private fun DownloadItem.toggleTransfer() {
    when (status) {
        DownloadStatus.Downloading -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Waiting -> DownloadsRepository.pauseDownload(id)
        DownloadStatus.Paused -> DownloadsRepository.resumeDownload(id)
        DownloadStatus.Failed -> DownloadsRepository.retryDownload(id)
        DownloadStatus.Completed -> DownloadsRepository.retryDownload(id)
    }
}

@Composable
private fun PendingShowRow(
    group: PendingShowGroup,
    batchQueuePaused: Boolean = false,
    batchActivity: String? = null,
    hasActiveDownload: Boolean = false,
    onOpenQueue: () -> Unit = {},
    onChooseSources: () -> Unit,
    onContinueSearching: () -> Unit,
    onCancel: () -> Unit,
) {
    val first = group.searches.firstOrNull()
    val isBatchQueue = group.searches.any { it.isBatchQueueJob }
    val batchJobs = group.searches.filter { it.isBatchQueueJob }
    val queueStateLabel = if (!isBatchQueue) {
        null
    } else {
        batchQueueStateLabel(
            queuePaused = batchQueuePaused,
            hasDownloading = hasActiveDownload,
            runnableJobs = batchJobs.count { !it.paused },
            pausedJobs = batchJobs.count { it.paused },
            nextAttemptAtEpochMs = batchJobs.filterNot { it.paused }
                .minOfOrNull { it.nextAttemptAtEpochMs },
            nowEpochMs = DownloadsClock.nowEpochMs(),
            activityLabel = batchActivity,
            lastError = batchJobs.firstOrNull { it.lastError != null }?.lastError,
        )
    }
    val episodeCountLabel = if (isBatchQueue) {
        "${group.searches.size} حلقة في قائمة الانتظار • تُحمَّل واحدة في كل مرة بالترتيب"
    } else {
        stringResource(Res.string.downloads_pending_episode_count, group.searches.size)
    }
    val providerQuality = first?.let {
        "${it.providerName} • ${it.qualityKey}" +
            (it.lastError?.let { error -> "\n$error" } ?: "")
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isBatchQueue) {
                    Modifier.clickable(onClick = onOpenQueue)
                } else {
                    Modifier
                },
            ),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = group.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = episodeCountLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            providerQuality?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            queueStateLabel?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (isBatchQueue) {
                    PendingRowAction(label = "تفاصيل القائمة", onClick = onOpenQueue)
                }
                if (!isBatchQueue) {
                    PendingRowAction(
                        label = "اختيار المصادر",
                        onClick = onChooseSources,
                    )
                }
                if (!isBatchQueue || batchQueuePaused) {
                    PendingRowAction(
                        label = if (isBatchQueue) "استئناف القائمة" else "متابعة البحث",
                        onClick = if (isBatchQueue) {
                            { DownloadsRepository.resumeBatchQueue() }
                        } else {
                            onContinueSearching
                        },
                    )
                }
                PendingRowAction(
                    label = if (isBatchQueue) "إلغاء القائمة" else "إلغاء الانتظار",
                    color = MaterialTheme.colorScheme.error,
                    onClick = onCancel,
                )
            }
        }
    }
}

@Composable
private fun PendingRowAction(
    label: String,
    onClick: () -> Unit,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = color,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    )
}


/**
 * One queued episode as a plain row with its artwork and info, like the
 * running download row — no card (Ali, 2026-12-23: cancel the waiting
 * episode card below; the queue card stays on top and the running/waiting
 * episodes sit under it with their images and info).
 */
@Composable
private fun QueueEpisodeRow(
    title: String,
    status: String,
    imageUrl: String? = null,
    statusColor: androidx.compose.ui.graphics.Color? = null,
    actions: List<Pair<String, () -> Unit>>,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        DownloadThumbnail(imageUrl = imageUrl)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            if (actions.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    actions.forEach { (label, onClick) ->
                        PendingRowAction(
                            label = label,
                            color = if (label == "إلغاء") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            onClick = onClick,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Queue details page: every queued episode with its state/progress and
 * per-episode pause / cancel / resume (resume switches priority to that
 * episode), plus pause-all / resume-all. One concurrent download, partial
 * files kept and resumed from where they stopped.
 */
private fun LazyListScope.downloadsQueueDetailsContent(
    showId: String,
    items: List<DownloadItem>,
    pendingJobs: List<PendingEpisodeDownload>,
    batchQueuePaused: Boolean,
    batchActivity: String?,
    speeds: Map<String, Long>,
) {
    val activeItems = items.filter {
        it.parentMetaId == showId && it.status != DownloadStatus.Completed
    }.sortedBy { it.queueSequence }
    val showTitle = pendingJobs.firstOrNull()?.title
        ?: activeItems.firstOrNull()?.title
        ?: items.firstOrNull { it.parentMetaId == showId }?.title
        ?: ""
    item(key = "queue_title") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = showTitle,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = batchQueueStateLabel(
                    queuePaused = batchQueuePaused,
                    hasDownloading = items.any { it.status == DownloadStatus.Downloading },
                    runnableJobs = pendingJobs.count { !it.paused },
                    pausedJobs = pendingJobs.count { it.paused },
                    nextAttemptAtEpochMs = pendingJobs.filterNot { it.paused }
                        .minOfOrNull { it.nextAttemptAtEpochMs },
                    nowEpochMs = DownloadsClock.nowEpochMs(),
                    activityLabel = batchActivity,
                    lastError = pendingJobs.firstOrNull { it.lastError != null }?.lastError,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                PendingRowAction(
                    label = "إيقاف الكل",
                    onClick = { DownloadsRepository.pauseAllDownloads() },
                )
                PendingRowAction(
                    label = "استئناف الكل",
                    onClick = { DownloadsRepository.resumeAllDownloads() },
                )
            }
        }
    }
    if (activeItems.isEmpty() && pendingJobs.isEmpty()) {
        item(key = "queue_empty") {
            DownloadsEmptyState(
                title = "القائمة فارغة",
                message = "كل الحلقات اكتملت أو انلغت.",
            )
        }
        return
    }
    items(items = activeItems, key = { "queue-item:${it.id}" }) { item ->
        val total = item.totalBytes?.takeIf { it > 0L }
            ?: item.expectedBytes?.takeIf { it > 0L }
        val percent = total?.let {
            " • ${(item.downloadedBytes * 100L / it).coerceIn(0L, 100L)}%"
        } ?: ""
        val speed = speeds[item.id]?.takeIf { it > 0L }
            ?.let { " • ${formatBytes(it)}/ث" } ?: ""
        val status = when (item.status) {
            DownloadStatus.Downloading ->
                "جاري التحميل$percent • ${formatBytes(item.downloadedBytes)}$speed"
            DownloadStatus.Waiting ->
                "في قائمة الانتظار$percent • ${formatBytes(item.downloadedBytes)} محفوظة وتكمل من وين وقفت"
            DownloadStatus.Paused ->
                "متوقف مؤقتاً$percent • ${formatBytes(item.downloadedBytes)} محفوظة وتكمل من وين وقفت"
            DownloadStatus.Failed -> item.errorMessage ?: "فشل التحميل"
            DownloadStatus.Completed -> "اكتمل"
        }
        QueueEpisodeRow(
            title = item.title,
            status = item.episodeDisplayTitle() + "\n" + status,
            imageUrl = item.landscapeArtwork(),
            statusColor = if (item.status == DownloadStatus.Failed) {
                MaterialTheme.colorScheme.error
            } else {
                null
            },
            actions = buildList {
                if (item.status == DownloadStatus.Downloading ||
                    item.status == DownloadStatus.Waiting
                ) {
                    add("إيقاف مؤقت" to { DownloadsRepository.pauseDownload(item.id) })
                }
                if (item.status == DownloadStatus.Paused ||
                    item.status == DownloadStatus.Failed ||
                    item.status == DownloadStatus.Waiting
                ) {
                    add("استئناف" to { DownloadsRepository.prioritizeDownload(item.id) })
                }
                add("إلغاء" to { DownloadsRepository.cancelDownload(item.id) })
            },
        )
    }
    items(items = pendingJobs, key = { "queue-job:${it.id}" }) { job ->
        val episode = listOfNotNull(
            job.seasonNumber?.let { season ->
                job.episodeNumber?.let { episode -> "S$season E$episode" }
            },
            job.episodeTitle,
        ).joinToString(" • ").ifBlank { job.title }
        val status = when {
            job.paused -> "متوقفة مؤقتاً • ${job.providerName} • ${job.qualityKey}"
            job.lastError != null -> job.lastError
            batchActivity != null &&
                job.id == pendingJobs.firstOrNull { !it.paused }?.id -> batchActivity
            else -> "في قائمة الانتظار • ${job.providerName} • ${job.qualityKey} • تبدأ تلقائياً بالترتيب"
        }
        QueueEpisodeRow(
            title = job.title,
            status = "$episode\n$status",
            imageUrl = job.landscapeArtwork(),
            actions = buildList {
                if (!job.paused) {
                    add(
                        "إيقاف مؤقت" to {
                            DownloadsRepository.pausePendingQueueJob(job.id)
                        },
                    )
                }
                add(
                    "استئناف" to {
                        DownloadsRepository.prioritizePendingQueueJob(job.id)
                    },
                )
                add(
                    "إلغاء" to {
                        DownloadsRepository.removePendingSourceSearch(job.id)
                    },
                )
            },
        )
    }
}
