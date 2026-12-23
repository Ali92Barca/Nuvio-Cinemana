package com.nuvio.app.features.details.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import coil3.compose.AsyncImage
import co.touchlab.kermit.Logger
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.metaVideoSeasonEpisodeComparator
import com.nuvio.app.features.downloads.BatchDownloadResult
import com.nuvio.app.features.downloads.BatchEpisodeCandidate
import com.nuvio.app.features.downloads.BatchSelectionPreset
import com.nuvio.app.features.downloads.BatchSubtitleChoice
import com.nuvio.app.features.downloads.BatchSubtitleChoiceContent
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.batchSelection
import com.nuvio.app.features.downloads.downloadSourceDetailLines
import com.nuvio.app.features.downloads.parseEpisodeRange
import com.nuvio.app.features.downloads.streamEmbeddedSubtitleLanguages
import com.nuvio.app.features.downloads.streamHasArabicSubtitle
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.normalizeSubtitleProviderAddonId
import com.nuvio.app.features.streams.StreamBadgePlacement
import com.nuvio.app.features.streams.StreamCard
import com.nuvio.app.features.watched.WatchedRepository
import com.nuvio.app.features.downloads.DownloadPreferredQuality
import com.nuvio.app.features.downloads.DownloadSourceOption
import com.nuvio.app.features.downloads.DownloadSourceResolver
import com.nuvio.app.features.downloads.EpisodeAutoSelectStatus
import com.nuvio.app.features.downloads.EpisodeDownloadCoordinator
import com.nuvio.app.features.downloads.EpisodeDownloadSettings
import com.nuvio.app.features.downloads.EpisodeDownloadSettingsStorage
import com.nuvio.app.features.downloads.EpisodeDownloadTarget
import com.nuvio.app.features.downloads.ProviderSearchState
import com.nuvio.app.features.downloads.ProviderSearchStatus
import com.nuvio.app.features.downloads.batchSourceKey
import com.nuvio.app.features.downloads.downloadOptionQualityHeight
import com.nuvio.app.features.downloads.toDownloadOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class EpisodeDownloadStep {
    Start,
    Episodes,
    Sources,
    Subtitles,
    AutoSelecting,
    Complete,
}

private const val SHEET_ANIMATION_MS = 240

@Composable
fun EpisodeDownloadFlowSheet(
    meta: MetaDetails,
    defaultEpisode: MetaVideo?,
    initialEpisodes: List<MetaVideo> = emptyList(),
    showStartPrompt: Boolean = true,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val isMovie = meta.type == "movie"
    val movieVideo = remember(meta) {
        meta.videos.firstOrNull { it.season == null && it.episode == null }
    }
    val candidates = remember(meta.videos) {
        meta.videos
            .filter { it.available && (it.season != null || it.episode != null) }
            .sortedWith(metaVideoSeasonEpisodeComparator)
    }
    var selectedEpisodes by remember(meta.id) {
        mutableStateOf(initialEpisodes.toSet())
    }
    var step by remember(meta.id, showStartPrompt, isMovie) {
        mutableStateOf(
            when {
                isMovie -> EpisodeDownloadStep.Sources
                !showStartPrompt -> EpisodeDownloadStep.Episodes
                else -> EpisodeDownloadStep.Start
            },
        )
    }
    var options by remember(meta.id) { mutableStateOf<List<DownloadSourceOption>>(emptyList()) }
    var selectedOption by remember(meta.id) { mutableStateOf<DownloadSourceOption?>(null) }
    var isLoadingSources by remember(meta.id) { mutableStateOf(false) }
    var providerStatuses by remember(meta.id) { mutableStateOf<List<ProviderSearchStatus>>(emptyList()) }
    var result by remember(meta.id) { mutableStateOf<BatchDownloadResult?>(null) }
    var settings by remember(meta.id) {
        mutableStateOf(EpisodeDownloadSettingsStorage.load())
    }
    var showSettings by remember(meta.id) { mutableStateOf(false) }
    var episodeAutoStatuses by remember(meta.id) { mutableStateOf<List<EpisodeAutoSelectStatus>>(emptyList()) }
    var autoJob by remember(meta.id) { mutableStateOf<Job?>(null) }
    var sourceLoadJob by remember(meta.id) { mutableStateOf<Job?>(null) }
    var manualEnqueueJob by remember(meta.id) { mutableStateOf<Job?>(null) }
    var isEnqueuing by remember(meta.id) { mutableStateOf(false) }
    var subtitleChoice by remember(meta.id) { mutableStateOf(BatchSubtitleChoice.NONE) }
    var subtitleForAuto by remember(meta.id) { mutableStateOf(false) }
    val downloadsState by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsState()
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsState()
    // Already-downloaded episodes are skipped automatically everywhere.
    val downloadedEpisodeKeys = remember(downloadsState.items, meta.id) {
        downloadsState.items
            .filter {
                it.parentMetaId == meta.id &&
                    it.status == com.nuvio.app.features.downloads.DownloadStatus.Completed
            }
            .mapTo(mutableSetOf()) { "${it.seasonNumber}|${it.episodeNumber}" }
    }
    val watchedEpisodeKeys = remember(meta.id, candidates) {
        candidates.filter { episode ->
            WatchedRepository.isWatched(meta.id, meta.type, episode.season, episode.episode)
        }.mapTo(mutableSetOf()) { "${it.season}|${it.episode}" }
    }
    LaunchedEffect(downloadedEpisodeKeys) {
        selectedEpisodes = selectedEpisodes.filterNot {
            "${it.season}|${it.episode}" in downloadedEpisodeKeys
        }.toSet()
    }

    // Automatic mode is a simple binary that follows the settings toggle: when enabled it
    // applies to any non-empty episode selection, so the buttons/states stay consistent.
    val useAutoSelect = !isMovie && settings.autoSelect && selectedEpisodes.isNotEmpty()
    val log = Logger.withTag("EpisodeDownloadFlow")

    fun target(video: MetaVideo) = EpisodeDownloadTarget(
        videoId = video.id,
        parentMetaId = meta.id,
        parentMetaType = meta.type,
        seasonNumber = video.season,
        episodeNumber = video.episode,
        title = video.title,
        thumbnail = video.thumbnail,
        overview = video.overview,
        embeddedStreams = video.streams,
    )

    fun movieTarget() = EpisodeDownloadTarget(
        videoId = meta.id,
        parentMetaId = meta.id,
        parentMetaType = meta.type,
        seasonNumber = null,
        episodeNumber = null,
        title = meta.name,
        thumbnail = meta.poster,
        overview = meta.description,
        embeddedStreams = movieVideo?.streams.orEmpty(),
    )

    fun loadSources() {
        if (isLoadingSources) return
        val targets = if (isMovie) {
            listOf(movieTarget())
        } else {
            selectedEpisodes.sortedWith(metaVideoSeasonEpisodeComparator).map(::target)
        }
        if (targets.isEmpty()) return
        isLoadingSources = true
        options = emptyList()
        providerStatuses = emptyList()
        selectedOption = null
        showSettings = false
        step = EpisodeDownloadStep.Sources
        log.d { "loadSources: start targets=${targets.size} isMovie=$isMovie" }
        sourceLoadJob = scope.launch {
            try {
                // Resolve the source list for each selected episode independently: if the
                // first episode has no compatible sources, try the next one instead of
                // failing the whole flow. Options stream in progressively via onFound so
                // the user can start picking/downloading while the search continues.
                var runningCount = 0
                for (target in targets) {
                    runningCount++
                    val resolved = try {
                        DownloadSourceResolver.resolveOptions(
                            contentType = meta.type,
                            target = target,
                            onProgress = { statuses -> providerStatuses = statuses },
                            onFound = { found ->
                                val merged = (options + found).toDownloadOptions()
                                options = merged
                                log.d {
                                    "loadSources: progressive options=${merged.size} " +
                                        "(+${found.size} from ${target.title ?: target.videoId}) " +
                                        "running=$runningCount/${targets.size}"
                                }
                            },
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        log.w(error) {
                            "loadSources: source resolution failed for ${target.title ?: target.videoId}"
                        }
                        emptyList()
                    }
                    if (resolved.isNotEmpty()) {
                        options = (options + resolved).toDownloadOptions()
                        break
                    }
                }
                log.d {
                    "loadSources: done targets=${targets.size} options=${options.size} " +
                        "providers=${providerStatuses.size}"
                }
            } finally {
                isLoadingSources = false
                sourceLoadJob = null
            }
        }
    }

    fun startAutoDownload() {
        // Subtitle choice comes before anything downloads.
        if (selectedEpisodes.isEmpty() && !isMovie) return
        subtitleForAuto = true
        showSettings = false
        step = EpisodeDownloadStep.Subtitles
    }

    /** Enqueues the scheduled one-at-a-time batch after subtitle choice. */
    fun startBatch() {
        if (isEnqueuing) return
        val targets = if (isMovie) {
            listOf(movieTarget())
        } else {
            selectedEpisodes
                .sortedWith(metaVideoSeasonEpisodeComparator)
                .map(::target)
        }
        if (targets.isEmpty()) return
        isEnqueuing = true
        manualEnqueueJob = scope.launch {
            try {
                result = if (subtitleForAuto) {
                    EpisodeDownloadCoordinator.enqueueAuto(
                        contentType = meta.type,
                        parentMetaId = meta.id,
                        parentMetaType = meta.type,
                        title = meta.name,
                        logo = meta.logo,
                        poster = meta.poster,
                        background = meta.background,
                        targets = targets,
                        settings = settings,
                        subtitleChoice = subtitleChoice,
                        onProgress = { statuses -> episodeAutoStatuses = statuses },
                    )
                } else {
                    val option = selectedOption
                        ?: throw IllegalStateException("no source selected")
                    EpisodeDownloadCoordinator.enqueue(
                        contentType = meta.type,
                        parentMetaId = meta.id,
                        parentMetaType = meta.type,
                        title = meta.name,
                        logo = meta.logo,
                        poster = meta.poster,
                        background = meta.background,
                        targets = targets,
                        selectedOption = option,
                        subtitleChoice = subtitleChoice,
                    )
                }
                step = EpisodeDownloadStep.Complete
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w(error) { "startBatch: enqueue failed" }
                result = BatchDownloadResult(started = 0, replaced = 0, awaitingSource = targets.size)
                step = EpisodeDownloadStep.Complete
            } finally {
                isEnqueuing = false
                manualEnqueueJob = null
            }
        }
    }

    fun cancelAutoSelecting() {
        autoJob?.cancel()
        autoJob = null
        episodeAutoStatuses = emptyList()
        step = if (isMovie) EpisodeDownloadStep.Sources else EpisodeDownloadStep.Episodes
    }

    // The sheet animates in/out: open slides up, dismiss slides back down before the parent
    // actually removes it from composition.
    var sheetVisible by remember(meta.id) { mutableStateOf(false) }
    var dismissing by remember(meta.id) { mutableStateOf(false) }
    var dismissCompleted by remember(meta.id) { mutableStateOf(false) }

    fun completeDismiss() {
        if (dismissCompleted) return
        dismissCompleted = true
        onDismiss()
    }

    fun dismissSheet() {
        if (dismissing) return
        dismissing = true
        sheetVisible = false
        scope.launch {
            delay(SHEET_ANIMATION_MS.toLong() + 40L)
            completeDismiss()
        }
    }

    LaunchedEffect(meta.id) {
        log.d {
            "sheet: opened metaId=${meta.id} type=${meta.type} isMovie=$isMovie " +
                "showStartPrompt=$showStartPrompt episodes=${initialEpisodes.size}"
        }
        sheetVisible = true
        if (isMovie) loadSources()
    }

    DisposableEffect(meta.id, isMovie) {
        onDispose {
            autoJob?.cancel()
            sourceLoadJob?.cancel()
            manualEnqueueJob?.cancel()
            if (dismissing) completeDismiss()
            log.d { "sheet: dismissed metaId=${meta.id} step=$step options=${options.size}" }
        }
    }

    val sheetClickIntercept = remember { MutableInteractionSource() }

    key(meta.id, isMovie, showStartPrompt) {
        Box(modifier = Modifier.fillMaxSize().zIndex(4f)) {
            AnimatedVisibility(
                visible = sheetVisible,
                enter = fadeIn(animationSpec = tween(SHEET_ANIMATION_MS)),
                exit = fadeOut(animationSpec = tween(SHEET_ANIMATION_MS / 2)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(onClick = ::dismissSheet),
                )
            }
            AnimatedVisibility(
                visible = sheetVisible,
                enter = slideInVertically(
                    animationSpec = tween(SHEET_ANIMATION_MS),
                    initialOffsetY = { it },
                ) + fadeIn(animationSpec = tween(SHEET_ANIMATION_MS)),
                exit = slideOutVertically(
                    animationSpec = tween(SHEET_ANIMATION_MS),
                    targetOffsetY = { it },
                ) + fadeOut(animationSpec = tween(SHEET_ANIMATION_MS / 2)),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = 700.dp)
                        .navigationBarsPadding()
                        .clickable(
                            interactionSource = sheetClickIntercept,
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.nuvio.colors.surfaceSheet,
                ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 10.dp, bottom = 6.dp)
                        .size(width = 54.dp, height = 5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.nuvio.colors.borderDefault),
                )
                if (showSettings && (step == EpisodeDownloadStep.Episodes || step == EpisodeDownloadStep.Sources)) {
                    DownloadSettingsPanel(
                        settings = settings,
                        onSettingsChange = { updated ->
                            settings = updated
                            EpisodeDownloadSettingsStorage.save(updated)
                        },
                    )
                }
                AnimatedContent(
                    targetState = step,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "episode_download_flow",
                ) { currentStep ->
                    when (currentStep) {
                        EpisodeDownloadStep.Start -> {
                            val downloadTarget = defaultEpisode ?: candidates.firstOrNull()
                            EpisodeDownloadStart(
                                episode = downloadTarget,
                                onDownloadDefault = {
                                    val target = downloadTarget ?: return@EpisodeDownloadStart
                                    selectedEpisodes = setOf(target)
                                    loadSources()
                                },
                                onSelectByMe = { step = EpisodeDownloadStep.Episodes },
                                onDismiss = ::dismissSheet,
                            )
                        }

                        EpisodeDownloadStep.Episodes -> {
                            EpisodeDownloadPicker(
                                episodes = candidates,
                                selectedEpisodes = selectedEpisodes,
                                fallbackArtwork = meta.background ?: meta.poster,
                                downloadedEpisodeKeys = downloadedEpisodeKeys,
                                watchedEpisodeKeys = watchedEpisodeKeys,
                                onToggle = { episode ->
                                    if ("${episode.season}|${episode.episode}" in downloadedEpisodeKeys) {
                                        return@EpisodeDownloadPicker
                                    }
                                    selectedEpisodes = if (episode in selectedEpisodes) {
                                        selectedEpisodes - episode
                                    } else {
                                        selectedEpisodes + episode
                                    }
                                },
                                onSelectSeason = { season ->
                                    selectedEpisodes = selectedEpisodes + candidates.filter {
                                        it.season == season &&
                                            "${it.season}|${it.episode}" !in downloadedEpisodeKeys
                                    }
                                },
                                onApplySelection = { selected -> selectedEpisodes = selected },
                                onClear = { selectedEpisodes = emptySet() },
                                onContinue = {
                                    if (useAutoSelect) {
                                        startAutoDownload()
                                    } else {
                                        loadSources()
                                    }
                                },
                                onDismiss = ::dismissSheet,
                                useAutoSelect = useAutoSelect,
                                onSettingsToggle = { showSettings = !showSettings },
                            )
                        }

                        EpisodeDownloadStep.Sources -> EpisodeDownloadSourcePicker(
                            options = options,
                            selectedOption = selectedOption,
                            isLoading = isLoadingSources,
                            providerStatuses = providerStatuses,
                            message = if (isMovie) {
                                "سيُستخدم هذا المصدر والجودة لهذا الفيلم."
                            } else {
                                "اختر مرة واحدة ويُطبَّق على كل حلقة بالترتيب، حلقة واحدة في كل مرة. إذا تعذر مصدر حلقة، ننتقل تلقائياً للمصدر المطابق التالي."
                            },
                            emptyMessage = if (isMovie) {
                                "ما لكينا مصادر متوافقة لهذا الفيلم."
                            } else {
                                "ما لكينا مصادر متوافقة للحلقات المحددة."
                            },
                            showBack = !isMovie,
                            useAutoSelect = useAutoSelect,
                            showAutomaticAction = settings.autoSelect,
                            isSubmitting = isEnqueuing,
                            showSettingsButton = !isMovie && selectedEpisodes.isNotEmpty(),
                            onSettingsToggle = { showSettings = !showSettings },
                            onSelect = { option -> if (!isEnqueuing) selectedOption = option },
                            onDownload = {
                                // Subtitle step before download starts.
                                if (!isEnqueuing && selectedOption != null) {
                                    subtitleForAuto = false
                                    step = EpisodeDownloadStep.Subtitles
                                }
                            },
                            onAutomaticDownload = { if (!isEnqueuing) startAutoDownload() },
                            onBack = {
                                if (!isMovie) {
                                    sourceLoadJob?.cancel()
                                    sourceLoadJob = null
                                    isLoadingSources = false
                                    selectedOption = null
                                    showSettings = false
                                    step = if (showStartPrompt) EpisodeDownloadStep.Start else EpisodeDownloadStep.Episodes
                                }
                            },
                        )

                        EpisodeDownloadStep.Subtitles -> {
                            val representative = if (isMovie) {
                                movieTarget()
                            } else {
                                selectedEpisodes
                                    .sortedWith(metaVideoSeasonEpisodeComparator)
                                    .firstOrNull()
                                    ?.let(::target)
                            }
                            val providerId = normalizeSubtitleProviderAddonId(
                                selectedOption?.providerAddonId,
                            )
                            val sourceMatchedAvailable = subtitleForAuto ||
                                providerId in setOf(
                                    "org.nuvio.cinemana.builtin",
                                    "org.nuvio.cee",
                                ) ||
                                selectedOption?.stream?.externalSubtitles?.isNotEmpty() == true
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (representative != null) {
                                    BatchSubtitleChoiceContent(
                                        type = meta.type,
                                        videoId = representative.videoId,
                                        primaryLanguage = playerSettings.preferredSubtitleLanguage,
                                        secondaryLanguage = playerSettings.secondaryPreferredSubtitleLanguage,
                                        sourceProviderName = selectedOption?.providerName,
                                        sourceMatchedAvailable = sourceMatchedAvailable,
                                        embeddedLanguages = selectedOption?.stream
                                            ?.let(::streamEmbeddedSubtitleLanguages)
                                            .orEmpty(),
                                        sourceKnown = !subtitleForAuto &&
                                            selectedOption != null,
                                        selectedChoice = subtitleChoice,
                                        onChoiceSelected = { subtitleChoice = it },
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SecondaryDownloadButton(
                                        text = "رجوع",
                                        modifier = Modifier.weight(0.8f),
                                        enabled = !isEnqueuing,
                                        onClick = {
                                            step = if (subtitleForAuto && !isMovie) {
                                                EpisodeDownloadStep.Episodes
                                            } else {
                                                EpisodeDownloadStep.Sources
                                            }
                                        },
                                    )
                                    DownloadPrimaryButton(
                                        text = "بدء التحميل",
                                        modifier = Modifier.weight(1.2f),
                                        enabled = !isEnqueuing && representative != null,
                                        isLoading = isEnqueuing,
                                        onClick = { startBatch() },
                                    )
                                }
                            }
                        }

                        EpisodeDownloadStep.AutoSelecting -> EpisodeDownloadAutoSelecting(
                            statuses = episodeAutoStatuses,
                            onCancel = { cancelAutoSelecting() },
                        )

                        EpisodeDownloadStep.Complete -> EpisodeDownloadComplete(
                            result = result,
                            isMovie = isMovie,
                            onDone = ::dismissSheet,
                        )
                    }
                }
            }
        }
        }
        }
    }
    PlatformBackHandler(enabled = true, onBack = ::dismissSheet)
}
}

@Composable
private fun EpisodeDownloadLoading() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CircularProgressIndicator()
        Text(
            text = "جاري البحث عن المصادر…",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProviderSearchPanel(
    statuses: List<ProviderSearchStatus>,
    isLoading: Boolean,
    emptyMessage: String? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
        if (isLoading) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "جاري البحث عن المصادر…",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(modifier = Modifier.weight(1f))
                val resolved = statuses.count { it.state != ProviderSearchState.Searching }
                if (resolved > 0) {
                    Text(
                        text = "$resolved/${statuses.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (!emptyMessage.isNullOrBlank()) {
            Text(
                text = emptyMessage,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            itemsIndexed(statuses, key = { index, status -> "provider-$index-${status.providerAddonId}" }) { _, status ->
                ProviderStatusRow(status = status)
            }
        }
    }
}

@Composable
private fun ProviderStatusRow(status: ProviderSearchStatus) {
    val stateColor = when (status.state) {
        ProviderSearchState.Searching -> MaterialTheme.colorScheme.primary
        ProviderSearchState.Found -> MaterialTheme.colorScheme.primary
        ProviderSearchState.NoSources -> MaterialTheme.colorScheme.onSurfaceVariant
        ProviderSearchState.Failed -> MaterialTheme.colorScheme.error
    }
    val statusText = when (status.state) {
        ProviderSearchState.Searching -> "جاري البحث…"
        ProviderSearchState.Found -> "وجدنا ${status.sourceCount} مصدر"
        ProviderSearchState.NoSources -> "لا توجد مصادر"
        ProviderSearchState.Failed -> "فشل البحث"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (status.state) {
                ProviderSearchState.Searching -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                ProviderSearchState.Found -> Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = stateColor,
                    modifier = Modifier.size(18.dp),
                )
                ProviderSearchState.NoSources, ProviderSearchState.Failed -> Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = stateColor,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = status.providerName,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = stateColor,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun EpisodeDownloadStart(
    episode: MetaVideo?,
    onDownloadDefault: () -> Unit,
    onSelectByMe: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = episode?.title.orEmpty().ifBlank { "اختيار الحلقات" }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "تحميل الحلقات",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "تحميل $title أو اختيار حلقات بنفسك؟ التحميل الجماعي يمشي حلقة واحدة في كل مرة بالترتيب.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        episode?.let {
            EpisodeDownloadCard(
                episode = it,
                fallbackArtwork = null,
                selected = true,
                onClick = onDownloadDefault,
            )
        }
        NuvioPrimaryButton(
            text = "متابعة للترجمة",
            enabled = episode != null,
            onClick = onDownloadDefault,
        )
        SecondaryDownloadButton(
            text = "أختار بنفسي",
            onClick = onSelectByMe,
        )
        SecondaryDownloadButton(
            text = "إلغاء",
            onClick = onDismiss,
        )
    }
}

@Composable
private fun EpisodeDownloadPicker(
    episodes: List<MetaVideo>,
    selectedEpisodes: Set<MetaVideo>,
    fallbackArtwork: String?,
    downloadedEpisodeKeys: Set<String>,
    watchedEpisodeKeys: Set<String>,
    onToggle: (MetaVideo) -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onApplySelection: (Set<MetaVideo>) -> Unit,
    onClear: () -> Unit,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    useAutoSelect: Boolean,
    onSettingsToggle: () -> Unit,
) {
    val grouped = remember(episodes) { episodes.groupBy(MetaVideo::season) }
    var rangeSeason by remember(episodes) {
        mutableStateOf(episodes.firstOrNull()?.season)
    }
    var rangeFrom by remember { mutableStateOf("") }
    var rangeTo by remember { mutableStateOf("") }
    var rangeError by remember { mutableStateOf<String?>(null) }

    fun candidates() = episodes.map { episode ->
        BatchEpisodeCandidate(
            seasonNumber = episode.season,
            episodeNumber = episode.episode,
            watched = "${episode.season}|${episode.episode}" in watchedEpisodeKeys,
            downloaded = "${episode.season}|${episode.episode}" in downloadedEpisodeKeys,
        )
    }

    fun applyPreset(preset: BatchSelectionPreset, season: Int? = null, range: IntRange? = null) {
        val indices = batchSelection(candidates(), preset, season, range)
        onApplySelection(indices.mapTo(mutableSetOf()) { episodes[it] })
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "اختيار الحلقات",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (episodes.size > 1) {
                    Surface(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onSettingsToggle),
                        shape = RoundedCornerShape(12.dp),
                        color = if (useAutoSelect) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "إعدادات التحميل",
                                tint = if (useAutoSelect) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Text(
                text = "${selectedEpisodes.size} حلقة محددة" +
                    if (downloadedEpisodeKeys.isNotEmpty()) {
                        " • المحمّلة سابقاً تُتخطى تلقائياً"
                    } else {
                        ""
                    },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QualityFilterChip(
                    label = "كل الحلقات",
                    selected = false,
                    onClick = { applyPreset(BatchSelectionPreset.All) },
                )
                QualityFilterChip(
                    label = "غير المشاهدة فقط",
                    selected = false,
                    onClick = { applyPreset(BatchSelectionPreset.UnwatchedOnly) },
                )
                QualityFilterChip(
                    label = "غير المحمّلة فقط",
                    selected = false,
                    onClick = { applyPreset(BatchSelectionPreset.NotDownloadedOnly) },
                )
                grouped.keys.sortedBy { it ?: 0 }.forEach { season ->
                    QualityFilterChip(
                        label = if (season == null || season == 0) {
                            "الحلقات الخاصة"
                        } else {
                            "الموسم $season"
                        },
                        selected = rangeSeason == season,
                        onClick = {
                            rangeSeason = season
                            applyPreset(BatchSelectionPreset.Season, season = season)
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = rangeFrom,
                    onValueChange = { rangeFrom = it.filter(Char::isDigit); rangeError = null },
                    label = { Text("من حلقة") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = rangeTo,
                    onValueChange = { rangeTo = it.filter(Char::isDigit); rangeError = null },
                    label = { Text("إلى حلقة") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                QualityFilterChip(
                    label = "تحديد النطاق",
                    selected = false,
                    onClick = {
                        val range = parseEpisodeRange(
                            listOf(rangeFrom, rangeTo)
                                .filter { it.isNotBlank() }
                                .joinToString("-"),
                        )
                        if (range == null) {
                            rangeError = "اكتب رقم بداية ونهاية صحيحين للنطاق."
                        } else {
                            rangeError = null
                            applyPreset(
                                BatchSelectionPreset.Range,
                                season = rangeSeason,
                                range = range,
                            )
                        }
                    },
                )
            }
            rangeError?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            grouped.forEach { (season, seasonEpisodes) ->
                item(key = "download-season-$season") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (season == null || season == 0) {
                                "الحلقات الخاصة"
                            } else {
                                "الموسم $season"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "تحديد الموسم كله",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectSeason(season) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
                itemsIndexed(seasonEpisodes, key = { index, episode -> "download-$index-${episode.id}-${episode.season}-${episode.episode}" }) { _, episode ->
                    val key = "${episode.season}|${episode.episode}"
                    EpisodeDownloadCard(
                        episode = episode,
                        fallbackArtwork = fallbackArtwork,
                        selected = episode in selectedEpisodes,
                        downloaded = key in downloadedEpisodeKeys,
                        watched = key in watchedEpisodeKeys,
                        modifier = Modifier.padding(horizontal = 20.dp),
                        onClick = { onToggle(episode) },
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SecondaryDownloadButton(
                text = "مسح التحديد",
                modifier = Modifier.weight(0.9f),
                onClick = onClear,
            )
            if (useAutoSelect) {
                AutomaticDownloadButton(
                    text = "تلقائي",
                    modifier = Modifier.weight(1.4f),
                    enabled = selectedEpisodes.isNotEmpty(),
                    onClick = onContinue,
                )
            } else {
                NuvioPrimaryButton(
                    text = "متابعة",
                    modifier = Modifier.weight(1.4f),
                    enabled = selectedEpisodes.isNotEmpty(),
                    onClick = onContinue,
                )
            }
        }
        SecondaryDownloadButton(
            text = "إلغاء",
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            onClick = onDismiss,
        )
    }
}

@Composable
private fun QualityFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@Composable
private fun EpisodeDownloadSourcePicker(
    options: List<DownloadSourceOption>,
    selectedOption: DownloadSourceOption?,
    isLoading: Boolean,
    providerStatuses: List<ProviderSearchStatus>,
    message: String,
    emptyMessage: String,
    showBack: Boolean,
    useAutoSelect: Boolean,
    showAutomaticAction: Boolean,
    isSubmitting: Boolean,
    showSettingsButton: Boolean,
    onSettingsToggle: () -> Unit,
    onSelect: (DownloadSourceOption) -> Unit,
    onDownload: () -> Unit,
    onAutomaticDownload: () -> Unit,
    onBack: () -> Unit,
) {
    var qualityFilter by remember { mutableStateOf<Int?>(null) }
    val qualityHeights = remember(options) {
        options.map { it.downloadOptionQualityHeight() }.filter { it > 0 }.distinct().sortedDescending()
    }
    val filteredOptions = remember(options, qualityFilter) {
        if (qualityFilter == null) {
            options
        } else {
            options.filter { it.downloadOptionQualityHeight() == qualityFilter }
        }
    }
    LaunchedEffect(qualityHeights) {
        if (qualityFilter != null && qualityFilter !in qualityHeights) {
            qualityFilter = null
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "اختيار المصدر والجودة",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (showSettingsButton) {
                    Surface(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onSettingsToggle),
                        shape = RoundedCornerShape(12.dp),
                        color = if (useAutoSelect) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "إعدادات التحميل",
                                tint = if (useAutoSelect) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Text(
                text = message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (qualityHeights.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QualityFilterChip(
                        label = "الكل",
                        selected = qualityFilter == null,
                        onClick = { qualityFilter = null },
                    )
                    qualityHeights.forEach { height ->
                        QualityFilterChip(
                            label = if (height >= 2160) "4K" else "${height}p",
                            selected = qualityFilter == height,
                            onClick = { qualityFilter = height },
                        )
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
        ) {
            when {
                // Manual mode: options appear progressively while providers are still
                // searching, so the user can pick/download immediately.
                options.isNotEmpty() -> {
                    if (filteredOptions.isEmpty()) {
                        item(key = "filter-empty") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "لا توجد مصادر بهذه الجودة.",
                                    modifier = Modifier.padding(horizontal = 32.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(
                            filteredOptions,
                            // batchSourceKey (description/url/hash included) is
                            // unique; provider+quality+label repeats across
                            // variants and crashed the sheet on "التالي".
                            key = { index, option -> "$index-${option.batchSourceKey()}" },
                        ) { _, option ->
                            SourceOptionCard(
                                option = option,
                                selected = option == selectedOption,
                                onClick = { if (!isSubmitting) onSelect(option) },
                            )
                        }
                    }
                    if (isLoading) {
                        item(key = "still-searching") {
                            StillSearchingFooter(
                                resolved = options.size,
                                total = providerStatuses.size,
                            )
                        }
                    }
                }
                providerStatuses.isNotEmpty() -> item(key = "provider-panel") {
                    ProviderSearchPanel(
                        statuses = providerStatuses,
                        isLoading = isLoading,
                        emptyMessage = if (!isLoading) emptyMessage else null,
                    )
                }
                isLoading -> item(key = "loading") { EpisodeDownloadLoading() }
                else -> item(key = "empty") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = emptyMessage,
                            modifier = Modifier.padding(horizontal = 32.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showBack) {
                SecondaryDownloadButton(
                    text = "رجوع",
                    modifier = Modifier.weight(0.8f),
                    enabled = !isSubmitting,
                    onClick = onBack,
                )
            }
            if (showAutomaticAction) {
                AutomaticDownloadButton(
                    text = "تلقائي",
                    modifier = Modifier.weight(1f),
                    enabled = !isSubmitting,
                    onClick = onAutomaticDownload,
                )
            }
            if (!useAutoSelect) {
                DownloadPrimaryButton(
                    text = "تحميل هذه الحلقة",
                    modifier = Modifier.weight(1.2f),
                    enabled = selectedOption != null && !isSubmitting,
                    isLoading = isSubmitting,
                    onClick = onDownload,
                )
            }
        }
    }
}

@Composable
private fun EpisodeDownloadComplete(
    result: BatchDownloadResult?,
    isMovie: Boolean,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val queued = (result?.queued ?: 0) + (result?.started ?: 0) + (result?.replaced ?: 0)
        val nothingFound = result == null || (queued == 0 && result.awaitingSource == 0)
        if (nothingFound) {
            Text(
                text = "ما بدأ أي تحميل",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = if (isMovie) {
                    "ما لكينا مصادر متوافقة لهذا الفيلم، أو إنه محمّل سابقاً."
                } else {
                    "ما لكينا مصادر متوافقة، أو الحلقات المحددة محمّلة سابقاً وتُخطّيت."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = "انضافت لقائمة التحميل",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            result?.let { summary ->
                Text(
                    text = buildString {
                        append("${summary.queued + summary.started + summary.replaced} في القائمة")
                        append(" • تُحمَّل حلقة واحدة في كل مرة بالترتيب وتبدأ التالية تلقائياً")
                        if (summary.skippedDownloaded > 0) {
                            append(" • تخطّينا ${summary.skippedDownloaded} محمّلة سابقاً")
                        }
                        if (summary.awaitingSource > 0) {
                            append(" • ${summary.awaitingSource} بانتظار مصدر")
                        }
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "القائمة محفوظة حتى لو أغلقت التطبيق، وتكمل من مكانها عند فتحه. تكدر توقفها أو تكملها أو تعيد الفاشلة فقط من صفحة التحميلات.",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        NuvioPrimaryButton(text = "تم", onClick = onDone)
    }
}

@Composable
private fun EpisodeDownloadCard(
    episode: MetaVideo,
    fallbackArtwork: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloaded: Boolean = false,
    watched: Boolean = false,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = tween(180),
        label = "episode_download_selected",
    )
    val artwork = episode.thumbnail ?: episode.seasonPoster ?: fallbackArtwork
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = !downloaded, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(width = 124.dp, height = 70.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center,
            ) {
                if (!artwork.isNullOrBlank()) {
                    AsyncImage(
                        model = artwork,
                        contentDescription = episode.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = localizedSeasonEpisodeCode(episode.season, episode.episode).orEmpty(),
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                )
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (downloaded || watched) {
                    Text(
                        text = listOfNotNull(
                            "محمّلة سابقاً — تُتخطى".takeIf { downloaded },
                            "مشاهدة".takeIf { watched },
                        ).joinToString(" • "),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (selected) {
                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(7.dp).size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SourceOptionCard(
    option: DownloadSourceOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val color by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "download_source_selected",
    )
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        shape = RoundedCornerShape(16.dp),
        color = color,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            // Same card as the source list: full name + full description
            // (wrapping, no truncation) + badges + file size + provider.
            StreamCard(
                stream = option.stream,
                enabled = true,
                appendInstantServiceToDefaultName = false,
                showFileSizeBadges = true,
                showAddonLogo = true,
                badgePlacement = StreamBadgePlacement.BOTTOM,
                onClick = onClick,
                outlined = selected,
            )
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${option.providerName} • ${option.qualityLabel}",
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "محدد",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (streamHasArabicSubtitle(option.stream)) {
                    Text(
                        text = "توجد ترجمة عربية مع هذا المصدر",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                downloadSourceDetailLines(option).forEach { line ->
                    Text(
                        text = line,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberDownloadPress(): Pair<MutableInteractionSource, Float> {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "download_press_scale",
    )
    return interactionSource to scale
}

@Composable
private fun StillSearchingFooter(
    resolved: Int,
    total: Int,
) {
    val transition = rememberInfiniteTransition(label = "still_searching")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "still_searching_alpha",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .graphicsLayer { this.alpha = alpha },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
        )
        Text(
            text = "جاري البحث عن المصادر…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (total > 0) {
            Text(
                text = "$resolved/$total",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
) {
    val (interactionSource, pressScale) = rememberDownloadPress()
    Box(
        modifier = modifier.graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
        },
        contentAlignment = Alignment.Center,
    ) {
        NuvioPrimaryButton(
            text = text,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            enabled = enabled,
        )
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                strokeWidth = 2.dp,
            )
        }
    }
}

@Composable
private fun SecondaryDownloadButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val (interactionSource, pressScale) = rememberDownloadPress()
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(18.dp))
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clickable(enabled = enabled, interactionSource = interactionSource, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = if (enabled) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun AutomaticDownloadButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val glowColor: Color? = null
    val containerBrush = SolidColor(MaterialTheme.colorScheme.primary)
    val contentColor = Color(0xFF111111)
    val shape = RoundedCornerShape(18.dp)
    val (interactionSource, pressScale) = rememberDownloadPress()
    Surface(
        modifier = modifier
            .height(52.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .then(
                if (enabled && glowColor != null) {
                    Modifier.shadow(
                        elevation = 12.dp,
                        shape = shape,
                        ambientColor = glowColor,
                        spotColor = glowColor,
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        shape = shape,
        color = Color.Transparent,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(containerBrush),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                color = if (enabled) contentColor else contentColor.copy(alpha = 0.5f),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun DownloadSettingsPanel(
    settings: EpisodeDownloadSettings,
    onSettingsChange: (EpisodeDownloadSettings) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "إعدادات التحميل",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSettingsChange(settings.copy(autoSelect = !settings.autoSelect)) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "اختيار تلقائي",
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "يختار أفضل مصدر لكل حلقة حسب الجودة المفضلة، حلقة واحدة في كل مرة بالترتيب.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            DownloadToggle(
                enabled = settings.autoSelect,
                onToggle = { onSettingsChange(settings.copy(autoSelect = !settings.autoSelect)) },
            )
        }
        Text(
            text = "الجودة المفضلة",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DownloadSettingsChip(
                text = "الأفضل",
                selected = settings.preferredQuality == DownloadPreferredQuality.Best,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Best)) },
            )
            DownloadSettingsChip(
                text = "4K",
                selected = settings.preferredQuality == DownloadPreferredQuality.Q2160,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Q2160)) },
            )
            DownloadSettingsChip(
                text = "1080p",
                selected = settings.preferredQuality == DownloadPreferredQuality.Q1080,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Q1080)) },
            )
            DownloadSettingsChip(
                text = "720p",
                selected = settings.preferredQuality == DownloadPreferredQuality.Q720,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Q720)) },
            )
            DownloadSettingsChip(
                text = "480p",
                selected = settings.preferredQuality == DownloadPreferredQuality.Q480,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Q480)) },
            )
            DownloadSettingsChip(
                text = "360p",
                selected = settings.preferredQuality == DownloadPreferredQuality.Q360,
                onClick = { onSettingsChange(settings.copy(preferredQuality = DownloadPreferredQuality.Q360)) },
            )
        }
        Text(
            text = "طريقة التحميل الجماعي",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "حلقة واحدة في كل مرة وبالترتيب، والتالية تبدأ تلقائياً. القائمة محفوظة بعد إغلاق التطبيق.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun DownloadToggle(
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val trackColor by animateColorAsState(
        targetValue = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = tween(180),
        label = "download_settings_toggle",
    )
    Surface(
        modifier = Modifier
            .size(width = 48.dp, height = 28.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onToggle),
        shape = RoundedCornerShape(50),
        color = trackColor,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = if (enabled) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .padding(3.dp)
                    .size(22.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.onPrimary),
            )
        }
    }
}

@Composable
private fun DownloadSettingsChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = tween(180),
        label = "download_settings_chip",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(180),
        label = "download_settings_chip_content",
    )
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick),
        shape = RoundedCornerShape(50),
        color = containerColor,
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun EpisodeDownloadAutoSelecting(
    statuses: List<EpisodeAutoSelectStatus>,
    onCancel: () -> Unit,
) {
    val anySearching = statuses.any { it.state == ProviderSearchState.Searching }
    val anyFound = statuses.any { it.state == ProviderSearchState.Found }
    val allTerminal = statuses.isNotEmpty() && !anySearching
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "جاري تجهيز القائمة…",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "تُحمَّل الحلقات حلقة واحدة في كل مرة بالترتيب.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (allTerminal && !anyFound) {
            Text(
                text = "ما لكينا مصادر متوافقة.",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            modifier = Modifier.heightIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(statuses, key = { index, status -> "auto-$index-${status.target.videoId}" }) { _, status ->
                EpisodeAutoSelectCard(status = status)
            }
        }
        SecondaryDownloadButton(
            text = "إلغاء",
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp, top = 8.dp),
            onClick = onCancel,
        )
    }
}

@Composable
private fun EpisodeAutoSelectCard(
    status: EpisodeAutoSelectStatus,
) {
    val backgroundColor by animateColorAsState(
        targetValue = when (status.state) {
            ProviderSearchState.Searching -> MaterialTheme.colorScheme.surfaceContainerHigh
            ProviderSearchState.Found -> MaterialTheme.colorScheme.primaryContainer
            ProviderSearchState.NoSources -> MaterialTheme.colorScheme.surfaceContainerHigh
            ProviderSearchState.Failed -> MaterialTheme.colorScheme.errorContainer
        },
        animationSpec = tween(300),
        label = "episode_auto_select_card",
    )
    val code = localizedSeasonEpisodeCode(status.target.seasonNumber, status.target.episodeNumber).orEmpty()
    val header = buildString {
        if (code.isNotBlank()) append(code).append("  ")
        append(status.target.title.orEmpty())
    }.ifBlank { status.target.videoId }
    val statusLabel = when (status.state) {
        ProviderSearchState.Searching -> "في قائمة الانتظار…"
        ProviderSearchState.Found -> status.qualityLabel.orEmpty().ifBlank { "وجدنا مصدراً" }
        ProviderSearchState.NoSources -> "لا توجد مصادر"
        ProviderSearchState.Failed -> "فشل البحث"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        color = backgroundColor,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (status.state) {
                ProviderSearchState.Searching -> CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
                ProviderSearchState.Found -> Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                ProviderSearchState.NoSources -> Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                ProviderSearchState.Failed -> Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = header,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLabel,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
