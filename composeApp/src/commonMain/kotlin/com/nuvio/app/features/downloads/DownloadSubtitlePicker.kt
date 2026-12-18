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

    LaunchedEffect(type, videoId, targets) {
        SubtitleRepository.externalAddonSubtitles(type, videoId).collect { batch ->
            pendingAddons = batch.pendingAddons
            if (batch.subtitles.isNotEmpty()) {
                subtitles = filterDownloadSubtitles(subtitles + batch.subtitles, targets)
            }
            if (batch.pendingAddons == 0) finished = true
        }
    }

    fun choose(selected: StreamSubtitle?) {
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
            NuvioBottomSheetDivider()
            // Pinned first and available immediately, while add-ons load below.
            NuvioBottomSheetActionRow(
                icon = Icons.Rounded.Download,
                title = stringResource(Res.string.downloads_subtitle_picker_none),
                onClick = { choose(null) },
            )
            NuvioBottomSheetDivider()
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
                        text = if (pending != null && pending > 0) {
                            stringResource(Res.string.downloads_subtitle_picker_searching, pending)
                        } else {
                            stringResource(Res.string.downloads_subtitle_picker_searching, 0)
                        },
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
                            onClick = { choose(subtitle.toDownloadStreamSubtitle()) },
                        )
                        NuvioBottomSheetDivider()
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
