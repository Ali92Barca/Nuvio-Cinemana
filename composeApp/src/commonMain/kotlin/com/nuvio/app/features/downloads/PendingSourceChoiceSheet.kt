package com.nuvio.app.features.downloads

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.normalizeSubtitleProviderAddonId
import com.nuvio.app.features.streams.StreamBadgePlacement
import com.nuvio.app.features.streams.StreamCard
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingSourceChoiceSheet(
    group: PendingShowGroup,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var options by remember(group.parentMetaId) { mutableStateOf<List<DownloadSourceOption>>(emptyList()) }
    var selectedOption by remember(group.parentMetaId) { mutableStateOf<DownloadSourceOption?>(null) }
    var isLoadingOptions by remember(group.parentMetaId) { mutableStateOf(true) }
    var isSubmitting by remember(group.parentMetaId) { mutableStateOf(false) }
    var isComplete by remember(group.parentMetaId) { mutableStateOf(false) }
    var showSubtitleStep by remember(group.parentMetaId) { mutableStateOf(false) }
    var subtitleChoice by remember(group.parentMetaId) {
        mutableStateOf(
            group.searches.firstOrNull()?.subtitleChoice ?: BatchSubtitleChoice.NONE,
        )
    }
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsState()
    var result by remember(group.parentMetaId) { mutableStateOf<BatchDownloadResult?>(null) }

    val firstSearch = group.searches.firstOrNull()

    fun target(search: PendingEpisodeDownload) = EpisodeDownloadTarget(
        videoId = search.videoId,
        parentMetaId = search.parentMetaId,
        parentMetaType = search.parentMetaType,
        seasonNumber = search.seasonNumber,
        episodeNumber = search.episodeNumber,
        title = search.episodeTitle,
        thumbnail = search.episodeThumbnail,
        overview = search.episodeOverview,
        searchTitle = search.title,
    )

    LaunchedEffect(group.parentMetaId) {
        val first = firstSearch ?: return@LaunchedEffect
        try {
            // Full options of the first waiting episode; the chosen
            // provider+quality is then applied per episode with fallback to
            // the next matching source, so it need not exist for every one.
            options = DownloadSourceResolver.options(group.contentType, target(first))
        } finally {
            isLoadingOptions = false
        }
    }

    NuvioModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        fullHeight = true,
    ) {
        if (isComplete) {
            PendingChoiceComplete(
                result = result,
                onDone = onDismiss,
            )
            return@NuvioModalBottomSheet
        }

        if (showSubtitleStep) {
            Column(modifier = Modifier.fillMaxSize()) {
                val first = firstSearch
                if (first != null) {
                    BatchSubtitleChoiceContent(
                        type = group.contentType,
                        videoId = first.videoId,
                        primaryLanguage = playerSettings.preferredSubtitleLanguage,
                        secondaryLanguage = playerSettings.secondaryPreferredSubtitleLanguage,
                        sourceProviderName = selectedOption?.providerName,
                        sourceMatchedAvailable = normalizeSubtitleProviderAddonId(
                            selectedOption?.providerAddonId,
                        ) in setOf("org.nuvio.cinemana.builtin", "org.nuvio.cee") ||
                            selectedOption?.stream?.externalSubtitles?.isNotEmpty() == true,
                        selectedChoice = subtitleChoice,
                        onChoiceSelected = { subtitleChoice = it },
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PendingSecondaryButton(
                        text = "رجوع",
                        modifier = Modifier.weight(0.8f),
                        enabled = !isSubmitting,
                        onClick = { showSubtitleStep = false },
                    )
                    NuvioPrimaryButton(
                        text = "بدء التحميل",
                        modifier = Modifier.weight(1.2f),
                        enabled = selectedOption != null && !isSubmitting,
                        onClick = {
                            val option = selectedOption ?: return@NuvioPrimaryButton
                            isSubmitting = true
                            scope.launch {
                                try {
                                    result = EpisodeDownloadCoordinator.enqueue(
                                        contentType = group.contentType,
                                        parentMetaId = group.parentMetaId,
                                        parentMetaType = group.parentMetaType,
                                        title = group.title,
                                        logo = group.logo,
                                        poster = group.poster,
                                        background = group.background,
                                        targets = group.searches.map(::target),
                                        selectedOption = option,
                                        removeResolvedPending = true,
                                        subtitleChoice = subtitleChoice,
                                    )
                                    isComplete = true
                                } finally {
                                    isSubmitting = false
                                }
                            }
                        },
                    )
                }
            }
            return@NuvioModalBottomSheet
        }

        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "اختيار مصدر للحلقات المنتظرة",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${group.searches.size} حلقة بانتظار مصدر. اختر المصدر والجودة مرة واحدة ويُطبَّق على كل حلقة بالترتيب مع مصدر بديل عند الحاجة.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "pending-show-title") {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }

                items(group.searches, key = { it.id }) { search ->
                    PendingEpisodeRow(search = search)
                }

                item(key = "pending-source-label") {
                    Text(
                        text = "اختيار المصدر والجودة",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }

                if (isLoadingOptions) {
                    item(key = "pending-sources-loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "جاري البحث عن المصادر…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (options.isEmpty()) {
                    item(key = "pending-sources-empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "ما لكينا مصادر متوافقة.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = options,
                        key = { index, option -> "$index-${option.batchSourceKey()}" },
                    ) { _, option ->
                        PendingSourceOptionCard(
                            option = option,
                            selected = option == selectedOption,
                            onClick = { selectedOption = option },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PendingSecondaryButton(
                    text = "متابعة البحث",
                    modifier = Modifier.weight(0.9f),
                    enabled = !isSubmitting,
                    onClick = {
                        isSubmitting = true
                        scope.launch {
                            try {
                                coroutineScope {
                                    group.searches.map { search ->
                                        async { EpisodeDownloadCoordinator.retryPending(search.id) }
                                    }.forEach { it.await() }
                                }
                            } finally {
                                isSubmitting = false
                                onDismiss()
                            }
                        }
                    },
                )
                NuvioPrimaryButton(
                    text = "متابعة للترجمة",
                    modifier = Modifier.weight(1.1f),
                    enabled = selectedOption != null && !isSubmitting,
                    onClick = { showSubtitleStep = true },
                )
            }

            PendingSecondaryButton(
                text = "إلغاء",
                enabled = !isSubmitting,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                onClick = onDismiss,
            )
        }
    }
}

@Composable
private fun PendingEpisodeRow(search: PendingEpisodeDownload) {
    val episodeCode = localizedSeasonEpisodeCode(search.seasonNumber, search.episodeNumber)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = listOfNotNull(episodeCode, search.episodeTitle)
                        .joinToString(" - ")
                        .ifBlank { search.episodeTitle ?: search.title },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${search.providerName} • ${search.qualityKey}" +
                        (search.lastError?.let { "\n$it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PendingSourceOptionCard(
    option: DownloadSourceOption,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val color by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        animationSpec = tween(180),
        label = "pending_source_selected",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(16.dp),
        color = color,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            // Same full-description card as the source list, no truncation.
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
private fun PendingChoiceComplete(
    result: BatchDownloadResult?,
    onDone: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "انضافت لقائمة التحميل",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        result?.let { summary ->
            Text(
                text = "${summary.queued + summary.started + summary.replaced} في القائمة • حلقة واحدة في كل مرة بالترتيب" +
                    if (summary.skippedDownloaded > 0) {
                        " • تخطّينا ${summary.skippedDownloaded} محمّلة سابقاً"
                    } else {
                        ""
                    },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NuvioPrimaryButton(text = "تم", onClick = onDone)
    }
}

@Composable
private fun PendingSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = if (enabled) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
