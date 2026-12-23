package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioBottomSheetActionRow
import com.nuvio.app.core.ui.NuvioBottomSheetDivider
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.dismissNuvioBottomSheet
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.player.SubtitleRepository
import com.nuvio.app.features.player.addonSubtitleMatchesLanguage
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.downloads_subtitle_picker_none
import nuvio.composeapp.generated.resources.downloads_subtitle_picker_no_results
import nuvio.composeapp.generated.resources.downloads_subtitle_picker_searching
import nuvio.composeapp.generated.resources.downloads_subtitle_picker_title
import org.jetbrains.compose.resources.stringResource

/**
 * Explicit favorite subtitle languages for the download picker, in the order
 * chosen in Nuvio settings. Device/default/forced/none are not explicit
 * favorites; with no explicit favorite, Arabic only is offered.
 */
internal fun downloadSubtitleLanguageTargets(
    primary: String?,
    secondary: String?,
): List<String> {
    val explicit = listOf(primary, secondary)
        .mapNotNull { it?.trim()?.lowercase()?.takeIf { value -> value.isNotBlank() } }
        .filterNot { it in setOf("none", "forced", "device", "default", "und", "unknown") }
        .distinct()
    return explicit.ifEmpty { listOf("ar") }
}

/** Filter to the target languages, keep favorite order, drop exact duplicates. */
internal fun filterDownloadSubtitles(
    subtitles: List<AddonSubtitle>,
    targets: List<String>,
): List<AddonSubtitle> {
    val seen = mutableSetOf<String>()
    val matched = subtitles.mapNotNull { subtitle ->
        val rank = targets.indexOfFirst { target -> addonSubtitleMatchesLanguage(subtitle, target) }
        if (rank < 0) null else rank to subtitle
    }
    return matched
        .sortedBy { it.first }
        .map { it.second }
        .filter { subtitle ->
            seen.add("${subtitle.addonId.orEmpty()}|${subtitle.id}|${subtitle.url}")
        }
}

internal fun AddonSubtitle.toDownloadStreamSubtitle(): StreamSubtitle = StreamSubtitle(
    url = url,
    language = language,
    name = display,
    headers = headers,
)

/**
 * Opens immediately. The first row is always "download without external
 * subtitle"; external add-on results stream in below it as each add-on
 * returns, so a slow add-on never delays the picker or the video-only row.
 * Choosing a row reports the selection (null = video only) and cancels the
 * remaining subtitle requests by leaving composition. Dismissing cancels the
 * pending download entirely.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadSubtitlePickerSheet(
    type: String,
    videoId: String,
    primaryLanguage: String?,
    secondaryLanguage: String?,
    embeddedLanguages: List<String> = emptyList(),
    sourceMatchedAvailable: Boolean = false,
    onDismiss: () -> Unit,
    onSelected: (StreamSubtitle?) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()
    val targets = remember(primaryLanguage, secondaryLanguage) {
        downloadSubtitleLanguageTargets(primaryLanguage, secondaryLanguage)
    }
    var subtitles by remember(type, videoId) { mutableStateOf<List<AddonSubtitle>>(emptyList()) }
    var pendingAddons by remember(type, videoId) { mutableStateOf<Int?>(null) }
    var finished by remember(type, videoId) { mutableStateOf(false) }
    var addExternal by remember(type, videoId) { mutableStateOf(false) }
    var selected by remember(type, videoId) { mutableStateOf<AddonSubtitle?>(null) }

    LaunchedEffect(type, videoId, targets, addExternal) {
        if (!addExternal) return@LaunchedEffect
        SubtitleRepository.externalAddonSubtitles(type, videoId).collect { batch ->
            pendingAddons = batch.pendingAddons
            if (batch.subtitles.isNotEmpty()) {
                subtitles = filterDownloadSubtitles(subtitles + batch.subtitles, targets)
            }
            if (batch.pendingAddons == 0) finished = true
        }
    }
    LaunchedEffect(subtitles, addExternal) {
        if (addExternal && selected == null) selected = subtitles.firstOrNull()
    }

    fun choose(selectedSubtitle: StreamSubtitle?) {
        val selected = selectedSubtitle
        onSelected(selected)
        coroutineScope.launch {
            dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
        }
    }

    NuvioModalBottomSheet(
        onDismissRequest = {
            coroutineScope.launch {
                dismissNuvioBottomSheet(sheetState = sheetState, onDismiss = onDismiss)
            }
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = nuvioSafeBottomPadding(16.dp)),
        ) {
            Text(
                text = stringResource(Res.string.downloads_subtitle_picker_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            )
            EmbeddedSubtitleInfoLine(
                embeddedLanguages = embeddedLanguages,
                primaryLanguage = primaryLanguage,
                secondaryLanguage = secondaryLanguage,
                sourceMatchedAvailable = sourceMatchedAvailable,
                horizontalPadding = 16,
            )
            ExternalSubtitleCheckboxRow(
                checked = addExternal,
                onCheckedChange = { checked ->
                    addExternal = checked
                    if (!checked) selected = null
                },
                horizontalPadding = 16,
            )
            NuvioBottomSheetDivider()
            if (addExternal) {
                val pending = pendingAddons
                if (!finished) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NuvioLoadingIndicator(modifier = Modifier.height(24.dp))
                        Text(
                            text = stringResource(
                                Res.string.downloads_subtitle_picker_searching,
                                pending?.takeIf { it > 0 } ?: 0,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (subtitles.isEmpty()) {
                    Text(
                        text = stringResource(Res.string.downloads_subtitle_picker_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                if (subtitles.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                    ) {
                        items(
                            items = subtitles,
                            key = { subtitle ->
                                "${subtitle.addonId.orEmpty()}|${subtitle.id}|${subtitle.url}"
                            },
                        ) { subtitle ->
                            NuvioBottomSheetActionRow(
                                icon = Icons.Rounded.Subtitles,
                                title = subtitle.display,
                                selected = selected?.url == subtitle.url &&
                                    selected?.id == subtitle.id,
                                onClick = { selected = subtitle },
                            )
                            NuvioBottomSheetDivider()
                        }
                    }
                }
            }
            Button(
                onClick = {
                    choose(
                        if (addExternal) selected?.toDownloadStreamSubtitle() else null,
                    )
                },
                enabled = !addExternal || selected != null || (finished && subtitles.isEmpty()),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(text = "بدء التحميل")
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

/**
 * Batch subtitle step, shown BEFORE any download starts. First option is
 * always «بدون ترجمة خارجية»; then the source-matched subtitle when the
 * chosen provider is Cinemana/CEE (or the stream carries one); then external
 * add-on subtitles streaming in progressively, grouped by add-on + language
 * because the choice is re-resolved for every episode in the batch.
 */
@Composable
internal fun BatchSubtitleChoiceContent(
    type: String,
    videoId: String,
    primaryLanguage: String?,
    secondaryLanguage: String?,
    sourceProviderName: String?,
    sourceMatchedAvailable: Boolean,
    embeddedLanguages: List<String> = emptyList(),
    sourceKnown: Boolean = true,
    selectedChoice: BatchSubtitleChoice,
    onChoiceSelected: (BatchSubtitleChoice) -> Unit,
    modifier: Modifier = Modifier,
) {
    val targets = remember(primaryLanguage, secondaryLanguage) {
        downloadSubtitleLanguageTargets(primaryLanguage, secondaryLanguage)
    }
    var subtitles by remember(type, videoId) { mutableStateOf<List<AddonSubtitle>>(emptyList()) }
    var pendingAddons by remember(type, videoId) { mutableStateOf<Int?>(null) }
    var finished by remember(type, videoId) { mutableStateOf(false) }
    var addExternal by remember(type, videoId) {
        mutableStateOf(selectedChoice.mode != BatchSubtitleMode.None)
    }

    LaunchedEffect(type, videoId, targets, addExternal) {
        if (!addExternal) return@LaunchedEffect
        SubtitleRepository.externalAddonSubtitles(type, videoId).collect { batch ->
            pendingAddons = batch.pendingAddons
            if (batch.subtitles.isNotEmpty()) {
                subtitles = filterDownloadSubtitles(subtitles + batch.subtitles, targets)
            }
            if (batch.pendingAddons == 0) finished = true
        }
    }

    // One row per add-on + language: that pair is what gets applied to
    // every episode, not this episode's specific subtitle file.
    val groupedChoices = remember(subtitles) {
        subtitles
            .groupBy { subtitle ->
                "${subtitle.addonId.orEmpty()}|${subtitle.language.lowercase()}"
            }
            .values
            .map { group -> group.first() }
    }

    LaunchedEffect(groupedChoices, addExternal, selectedChoice.mode) {
        if (addExternal && selectedChoice.mode == BatchSubtitleMode.None &&
            !sourceMatchedAvailable
        ) {
            groupedChoices.firstOrNull()?.let { subtitle ->
                onChoiceSelected(
                    BatchSubtitleChoice(
                        mode = BatchSubtitleMode.ExternalAddon,
                        addonId = subtitle.addonId,
                        addonName = subtitle.addonName,
                        language = subtitle.language,
                        displayName = subtitle.display,
                    ),
                )
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "اختيار الترجمة",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        )
        Text(
            text = "اختر مرة واحدة ويُطبَّق على كل حلقة. الترجمة تُحفظ بجانب الفيديو بنفس الاسم، وفشلها ما يضيّع الفيديو.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
        )
        EmbeddedSubtitleInfoLine(
            embeddedLanguages = embeddedLanguages,
            primaryLanguage = primaryLanguage,
            secondaryLanguage = secondaryLanguage,
            sourceMatchedAvailable = sourceMatchedAvailable,
            sourceKnown = sourceKnown,
            horizontalPadding = 20,
        )
        ExternalSubtitleCheckboxRow(
            checked = addExternal,
            onCheckedChange = { checked ->
                addExternal = checked
                if (!checked) {
                    onChoiceSelected(BatchSubtitleChoice.NONE)
                } else if (sourceMatchedAvailable &&
                    selectedChoice.mode == BatchSubtitleMode.None
                ) {
                    onChoiceSelected(
                        BatchSubtitleChoice(
                            mode = BatchSubtitleMode.SourceMatched,
                            language = targets.firstOrNull() ?: "ar",
                            displayName = sourceProviderName,
                        ),
                    )
                }
            },
            horizontalPadding = 20,
        )
        if (addExternal) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
        ) {
            if (sourceMatchedAvailable) {
                item(key = "batch-subtitle-source") {
                    BatchSubtitleChoiceRow(
                        title = "ترجمة عربية من نفس المصدر" +
                            (sourceProviderName?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""),
                        subtitle = "ترجمة المصدر نفسه لكل حلقة (Cinemana ← Cinemana، CEE ← CEE)",
                        selected = selectedChoice.mode == BatchSubtitleMode.SourceMatched,
                        onClick = {
                            onChoiceSelected(
                                BatchSubtitleChoice(
                                    mode = BatchSubtitleMode.SourceMatched,
                                    language = targets.firstOrNull() ?: "ar",
                                    displayName = sourceProviderName,
                                ),
                            )
                        },
                    )
                }
            }
            if (!finished) {
                item(key = "batch-subtitle-searching") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NuvioLoadingIndicator(modifier = Modifier.height(24.dp))
                        Text(
                            text = "جاري البحث بإضافات الترجمة الخارجية…" +
                                (pendingAddons?.takeIf { it > 0 }?.let { " (باقي $it)" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (groupedChoices.isEmpty()) {
                item(key = "batch-subtitle-empty") {
                    Text(
                        text = "ما لكينا ترجمة خارجية بلغاتك المفضلة لهذه الحلقة.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
            items(
                items = groupedChoices,
                key = { subtitle ->
                    "batch-subtitle-${subtitle.addonId.orEmpty()}|${subtitle.language.lowercase()}"
                },
            ) { subtitle ->
                val choice = BatchSubtitleChoice(
                    mode = BatchSubtitleMode.ExternalAddon,
                    addonId = subtitle.addonId,
                    addonName = subtitle.addonName,
                    language = subtitle.language,
                    displayName = subtitle.display,
                )
                BatchSubtitleChoiceRow(
                    title = subtitle.display,
                    subtitle = "ترجمة خارجية من ${subtitle.addonName ?: "إضافة"} — تُجلب لكل حلقة بلغتها",
                    selected = selectedChoice.mode == BatchSubtitleMode.ExternalAddon &&
                        selectedChoice.addonId == subtitle.addonId &&
                        selectedChoice.language.equals(subtitle.language, ignoreCase = true),
                    onClick = { onChoiceSelected(choice) },
                )
            }
        }
        }
    }
}

@Composable
private fun BatchSubtitleChoiceRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    NuvioBottomSheetActionRow(
        icon = Icons.Rounded.Subtitles,
        title = title,
        selected = selected,
        onClick = onClick,
    )
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
    )
    NuvioBottomSheetDivider()
}


/** Top info line: embedded subtitle carried by the chosen source. */
@Composable
private fun EmbeddedSubtitleInfoLine(
    embeddedLanguages: List<String>,
    primaryLanguage: String?,
    secondaryLanguage: String?,
    sourceMatchedAvailable: Boolean,
    sourceKnown: Boolean = true,
    horizontalPadding: Int,
) {
    Text(
        text = embeddedSubtitleInfoText(
            embeddedLanguages = embeddedLanguages,
            primaryLanguage = primaryLanguage,
            secondaryLanguage = secondaryLanguage,
            sourceMatchedAvailable = sourceMatchedAvailable,
            sourceKnown = sourceKnown,
        ),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding.dp, vertical = 8.dp),
    )
}

/** «إضافة ترجمة خارجية» checkbox: checked shows the external options below. */
@Composable
private fun ExternalSubtitleCheckboxRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    horizontalPadding: Int,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(
            text = "إضافة ترجمة خارجية",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
