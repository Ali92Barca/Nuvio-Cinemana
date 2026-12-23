package com.nuvio.app.features.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.nuvioKeyboardFocusIndicator
import com.nuvio.app.features.settings.NuvioEnhancedBackupFileBridge
import com.nuvio.app.features.settings.NuvioEnhancedSettingsRepository
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.core.ui.NuvioModalBottomSheet
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.features.player.FullscreenPlayerDialog
import com.nuvio.app.features.player.LockPlayerToLandscape
import com.nuvio.app.features.player.PlayerScreen
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.nuvio_live_edit_catalogs
import nuvio.composeapp.generated.resources.nuvio_live_edit_catalogs_hint
import nuvio.composeapp.generated.resources.action_edit
import nuvio.composeapp.generated.resources.live_tv_add_source
import nuvio.composeapp.generated.resources.live_tv_all_channels
import nuvio.composeapp.generated.resources.live_tv_channel_count
import nuvio.composeapp.generated.resources.live_tv_channels
import nuvio.composeapp.generated.resources.live_tv_disconnect
import nuvio.composeapp.generated.resources.live_tv_empty_description
import nuvio.composeapp.generated.resources.live_tv_empty_title
import nuvio.composeapp.generated.resources.live_tv_favorite
import nuvio.composeapp.generated.resources.live_tv_favorites
import nuvio.composeapp.generated.resources.live_tv_guide_title
import nuvio.composeapp.generated.resources.live_tv_load
import nuvio.composeapp.generated.resources.live_tv_load_file
import nuvio.composeapp.generated.resources.live_tv_recent_channel_cta
import nuvio.composeapp.generated.resources.live_tv_recent_channel_title
import nuvio.composeapp.generated.resources.live_tv_refresh
import nuvio.composeapp.generated.resources.live_tv_search
import nuvio.composeapp.generated.resources.live_tv_choose_category
import nuvio.composeapp.generated.resources.live_tv_provider_settings_title
import nuvio.composeapp.generated.resources.live_tv_source_hint
import nuvio.composeapp.generated.resources.live_tv_source_title
import nuvio.composeapp.generated.resources.live_tv_stalker_mac_hint
import nuvio.composeapp.generated.resources.live_tv_stalker_password_hint
import nuvio.composeapp.generated.resources.live_tv_stalker_portal_hint
import nuvio.composeapp.generated.resources.live_tv_stalker_settings_description
import nuvio.composeapp.generated.resources.live_tv_stalker_settings_title
import nuvio.composeapp.generated.resources.live_tv_stalker_username_hint
import nuvio.composeapp.generated.resources.live_tv_source_m3u
import nuvio.composeapp.generated.resources.live_tv_source_stalker
import nuvio.composeapp.generated.resources.live_tv_source_xtream
import nuvio.composeapp.generated.resources.live_tv_settings
import nuvio.composeapp.generated.resources.live_tv_title
import nuvio.composeapp.generated.resources.live_tv_xtream_password_hint
import nuvio.composeapp.generated.resources.live_tv_xtream_server_hint
import nuvio.composeapp.generated.resources.live_tv_xtream_settings_description
import nuvio.composeapp.generated.resources.live_tv_xtream_username_hint
import org.jetbrains.compose.resources.stringResource
import nuvio.composeapp.generated.resources.live_tv_tab_all
import nuvio.composeapp.generated.resources.live_tv_tab_favorites
import nuvio.composeapp.generated.resources.live_tv_tab_recent
import nuvio.composeapp.generated.resources.live_tv_play_channel
import nuvio.composeapp.generated.resources.live_tv_add_favorite
import nuvio.composeapp.generated.resources.live_tv_remove_favorite
import nuvio.composeapp.generated.resources.live_tv_hide_channel
import nuvio.composeapp.generated.resources.live_tv_show_channel
import nuvio.composeapp.generated.resources.live_tv_reorder_channels
import nuvio.composeapp.generated.resources.live_tv_reorder_hint
import nuvio.composeapp.generated.resources.live_tv_done
import nuvio.composeapp.generated.resources.live_tv_loading_channels
import nuvio.composeapp.generated.resources.live_tv_no_favorites_yet
import nuvio.composeapp.generated.resources.live_tv_no_recent_yet
import nuvio.composeapp.generated.resources.live_tv_channel_options
import nuvio.composeapp.generated.resources.live_tv_playback_failed
import nuvio.composeapp.generated.resources.live_tv_lock_channel
import nuvio.composeapp.generated.resources.live_tv_unlock_channel
import nuvio.composeapp.generated.resources.live_tv_locked_channel
import nuvio.composeapp.generated.resources.live_tv_pin_create
import nuvio.composeapp.generated.resources.live_tv_pin_enter
import nuvio.composeapp.generated.resources.live_tv_pin_wrong
import nuvio.composeapp.generated.resources.live_tv_pin_hint
import nuvio.composeapp.generated.resources.action_ok

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LiveTvScreen(
    modifier: Modifier = Modifier,
    onChannelClick: ((LiveTvChannel) -> Unit)? = null,
) {
    // Ball-button warm buffer: alive (muted/filling) while navigating inside
    // Live TV, zeroed when this section leaves composition.
    com.nuvio.app.features.player.LiveExternalAudioSectionEffect()
    val uiState by remember {
        LiveTvRepository.ensureLoaded()
        LiveTvRepository.uiState
    }.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var sourceUrl by rememberSaveable { mutableStateOf(uiState.sourceUrl) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedGroup by rememberSaveable { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var showingGuide by rememberSaveable { mutableStateOf(false) }
    var editingSource by rememberSaveable {
        mutableStateOf(uiState.sourceUrl.isBlank() && !(
            uiState.sourceType == LiveTvSourceType.Xtream && uiState.xtreamSettings.isConfigured
        ))
    }
    var showingAdvancedSettings by rememberSaveable { mutableStateOf(false) }
    var settingsSourceTypeName by rememberSaveable { mutableStateOf(uiState.sourceType.name) }
    var stalkerPortalUrl by rememberSaveable { mutableStateOf(uiState.stalkerSettings.portalUrl) }
    var stalkerMacAddress by rememberSaveable { mutableStateOf(uiState.stalkerSettings.macAddress) }
    var stalkerUsername by rememberSaveable { mutableStateOf(uiState.stalkerSettings.username) }
    var stalkerPassword by rememberSaveable { mutableStateOf(uiState.stalkerSettings.password) }
    var xtreamServerUrl by rememberSaveable { mutableStateOf(uiState.xtreamSettings.serverUrl) }
    var xtreamUsername by rememberSaveable { mutableStateOf(uiState.xtreamSettings.username) }
    var xtreamPassword by rememberSaveable { mutableStateOf(uiState.xtreamSettings.password) }
    // Tab id: "all" / "favorites" / "recent" / a catalog id. Entry tab is All.
    var xtreamTabId by rememberSaveable { mutableStateOf("all") }
    var xtreamChannels by remember { mutableStateOf(emptyList<LiveTvChannel>()) }
    var xtreamCatalogStatus by remember { mutableStateOf<String?>(null) }
    var xtreamNextCatalogIndex by remember { mutableIntStateOf(0) }
    var xtreamLoadingMore by remember { mutableStateOf(false) }
    var visibleChannelCount by remember { mutableIntStateOf(LiveTvPageSize) }
    var editXtreamChannels by remember(xtreamTabId) { mutableStateOf(false) }
    var catalogVisibilityDraft by remember(uiState.xtreamSettings) { mutableStateOf<Set<String>?>(null) }
    var channelMenu by remember(xtreamTabId) { mutableStateOf<LiveTvChannel?>(null) }
    var playingChannel by remember { mutableStateOf<LiveTvChannel?>(null) }
    var favoritesVersion by remember { mutableIntStateOf(0) }
    var showLiveHeaderMenu by remember { mutableStateOf(false) }
    var lockedVersion by remember { mutableIntStateOf(0) }
    val xtreamAccountKey = remember(uiState.xtreamSettings) { LiveTvRepository.xtreamAccountKey() }
    val lockedChannelIds = remember(lockedVersion, xtreamAccountKey) {
        LiveTvRepository.lockedChannelIds()
    }
    var sessionUnlockedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // PIN dialog: (channel, action) where action = play / lock / unlock
    var pinRequest by remember { mutableStateOf<Pair<LiveTvChannel, String>?>(null) }
    var showCatalogEdit by remember { mutableStateOf(false) }
    var recentVersion by remember { mutableIntStateOf(0) }
    var draggingChannelId by remember { mutableStateOf<String?>(null) }
    val liveTvListState = rememberLazyListState()
    val playbackFailedText = stringResource(Res.string.live_tv_playback_failed)
    val catalogArrangement = rememberXtreamArrangement("catalog_order_$xtreamAccountKey")
    val channelArrangement = rememberXtreamArrangement("channels_${xtreamTabId}_$xtreamAccountKey")
    val orderedCatalogs by remember(catalogArrangement, uiState.xtreamCatalogs) {
        androidx.compose.runtime.derivedStateOf {
            catalogArrangement.ordered(uiState.xtreamCatalogs.entries.toList()) { it.key }
        }
    }
    val visibleCatalogs = remember(orderedCatalogs, uiState.hiddenXtreamCatalogs) {
        orderedCatalogs.filterNot { it.key in uiState.hiddenXtreamCatalogs }
    }
    val favoriteXtreamChannels = remember(favoritesVersion, uiState.favoriteUrls, uiState.channels, xtreamAccountKey) {
        LiveTvRepository.xtreamFavorites()
    }
    val recentXtreamChannels = remember(recentVersion, uiState.recentChannel, xtreamAccountKey) {
        LiveTvRepository.recentChannels()
    }
    val tabChannels = when (xtreamTabId) {
        "favorites" -> favoriteXtreamChannels
        "recent" -> recentXtreamChannels
        else -> xtreamChannels
    }
    // Not remember(): the arrangement draft is snapshot state, and reading it
    // here must recompose on every drag step / hide toggle.
    val orderedTabChannels = channelArrangement.ordered(tabChannels) { it.id }
    val visibleXtreamChannels = if (editXtreamChannels) orderedTabChannels
        else orderedTabChannels.filterNot { channelArrangement.hidden(it.id) }
    // Progressive reveal: only ~20 rows are composed at a time, in every tab.
    val pagedXtreamChannels = visibleXtreamChannels.take(visibleChannelCount)

    // Lazy: nothing is fetched until a tab needs it. All starts with the
    // first catalog only and pulls further catalogs as the user scrolls;
    // Favorites/Recent are local and never hit the network.
    val visibleCatalogIdsKey = visibleCatalogs.joinToString(",") { it.key }
    LaunchedEffect(xtreamTabId, visibleCatalogIdsKey, uiState.xtreamSettings, uiState.isLoaded) {
        visibleChannelCount = LiveTvPageSize
        editXtreamChannels = false
        xtreamCatalogStatus = null
        xtreamNextCatalogIndex = 0
        if (!uiState.isLoaded || uiState.sourceType != LiveTvSourceType.Xtream) {
            xtreamChannels = emptyList()
            return@LaunchedEffect
        }
        when {
            xtreamTabId == "favorites" || xtreamTabId == "recent" -> xtreamChannels = emptyList()
            xtreamTabId == "all" -> {
                xtreamChannels = emptyList()
                val firstCatalog = visibleCatalogs.firstOrNull()
                if (firstCatalog != null) {
                    xtreamCatalogStatus = "loading"
                    try {
                        xtreamChannels = LiveTvRepository.loadXtreamCatalog(firstCatalog.key)
                        xtreamNextCatalogIndex = 1
                        xtreamCatalogStatus = null
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        xtreamCatalogStatus = error.message ?: "Could not load channels."
                    }
                }
            }
            xtreamTabId in uiState.xtreamCatalogs -> {
                xtreamChannels = emptyList()
                xtreamCatalogStatus = "loading"
                try {
                    xtreamChannels = LiveTvRepository.loadXtreamCatalog(xtreamTabId)
                    xtreamCatalogStatus = if (xtreamChannels.isEmpty()) "No live channels in this catalog." else null
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    xtreamCatalogStatus = error.message ?: "Could not load this catalog."
                }
            }
            else -> xtreamChannels = emptyList()
        }
    }

    // Reveal the next ~20 as the end approaches; in All, fetch the next
    // catalog only when the already-loaded channels are nearly exhausted.
    val latestVisibleCount by rememberUpdatedState(visibleChannelCount)
    val latestLoadedCount by rememberUpdatedState(visibleXtreamChannels.size)
    val latestTabId by rememberUpdatedState(xtreamTabId)
    LaunchedEffect(liveTvListState) {
        snapshotFlow {
            val info = liveTvListState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (total == 0 || lastVisible < total - 6) return@collect
            if (latestVisibleCount < latestLoadedCount) {
                visibleChannelCount = latestVisibleCount + LiveTvPageSize
            } else if (latestTabId == "all" && !xtreamLoadingMore &&
                xtreamNextCatalogIndex in visibleCatalogs.indices
            ) {
                xtreamLoadingMore = true
                try {
                    val nextCatalog = visibleCatalogs[xtreamNextCatalogIndex]
                    val more = LiveTvRepository.loadXtreamCatalog(nextCatalog.key)
                    xtreamChannels = (xtreamChannels + more).distinctBy { it.id }
                    xtreamNextCatalogIndex += 1
                    visibleChannelCount = latestVisibleCount + LiveTvPageSize
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Keep what is already shown; scrolling again retries.
                } finally {
                    xtreamLoadingMore = false
                }
            }
        }
    }

    // Gentle auto-scroll while drag-reordering near the list edges.
    LaunchedEffect(draggingChannelId) {
        if (draggingChannelId == null) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(16L)
            val info = liveTvListState.layoutInfo
            val draggingItem = info.visibleItemsInfo.firstOrNull { it.key == draggingChannelId }
                ?: continue
            when {
                draggingItem.offset < 140 -> liveTvListState.scrollBy(-14f)
                draggingItem.offset + draggingItem.size > info.viewportEndOffset - 140 ->
                    liveTvListState.scrollBy(14f)
            }
        }
    }

    val playChannelNow: (LiveTvChannel) -> Unit = { channel ->
        scope.launch {
            try {
                val prepared = LiveTvRepository.prepareForPlayback(channel)
                if (prepared.streamUrl.isBlank()) {
                    NuvioToastController.show(playbackFailedText)
                    return@launch
                }
                LiveTvRepository.recordRecentChannel(prepared)
                recentVersion += 1
                val callback = onChannelClick
                if (callback != null) {
                    callback(prepared)
                } else {
                    // No host wiring: play right here so a tap always plays.
                    playingChannel = prepared
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                NuvioToastController.show(playbackFailedText)
            }
        }
    }

    val playChannel: (LiveTvChannel) -> Unit = { channel ->
        if (channel.id in lockedChannelIds && channel.id !in sessionUnlockedIds) {
            pinRequest = channel to "play"
        } else {
            playChannelNow(channel)
        }
    }

    pinRequest?.let { (channel, action) ->
        var pin by remember(channel.id, action) { mutableStateOf("") }
        var pinError by remember(channel.id, action) { mutableStateOf(false) }
        val creatingPin = action == "lock" && !LiveTvRepository.hasLockPin()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pinRequest = null },
            title = {
                Text(
                    stringResource(
                        if (creatingPin) Res.string.live_tv_pin_create
                        else Res.string.live_tv_pin_enter,
                    ),
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(channel.name, color = MaterialTheme.nuvio.colors.textMuted)
                    androidx.compose.material3.OutlinedTextField(
                        value = pin,
                        onValueChange = { value ->
                            pin = value.filter { it.isDigit() }.take(8)
                            pinError = false
                        },
                        label = { Text(stringResource(Res.string.live_tv_pin_hint)) },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword,
                        ),
                        isError = pinError,
                    )
                    if (pinError) {
                        Text(
                            stringResource(Res.string.live_tv_pin_wrong),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    enabled = pin.length >= 4,
                    onClick = {
                        when {
                            creatingPin -> {
                                LiveTvRepository.setLockPin(pin)
                                LiveTvRepository.setChannelLocked(channel.id, true)
                                lockedVersion += 1
                                pinRequest = null
                            }
                            LiveTvRepository.verifyLockPin(pin) -> {
                                when (action) {
                                    "play" -> {
                                        sessionUnlockedIds = sessionUnlockedIds + channel.id
                                        pinRequest = null
                                        playChannelNow(channel)
                                    }
                                    "lock" -> {
                                        LiveTvRepository.setChannelLocked(channel.id, true)
                                        lockedVersion += 1
                                        pinRequest = null
                                    }
                                    else -> {
                                        LiveTvRepository.setChannelLocked(channel.id, false)
                                        sessionUnlockedIds = sessionUnlockedIds - channel.id
                                        lockedVersion += 1
                                        pinRequest = null
                                    }
                                }
                            }
                            else -> pinError = true
                        }
                    },
                ) { Text(stringResource(Res.string.action_ok)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pinRequest = null }) {
                    Text(stringResource(Res.string.live_tv_done))
                }
            },
        )
    }

    if (showLiveHeaderMenu) {
        val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        NuvioModalBottomSheet(
            onDismissRequest = { showLiveHeaderMenu = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.live_tv_settings),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.nuvio.colors.textMuted,
                )
                if (uiState.sourceType == LiveTvSourceType.Xtream && uiState.isLoaded) {
                    LiveTvOptionCard(
                        icon = Icons.Rounded.DragHandle,
                        title = stringResource(Res.string.action_edit),
                        subtitle = stringResource(Res.string.live_tv_reorder_hint),
                        onClick = {
                            channelArrangement.begin()
                            editXtreamChannels = true
                            showLiveHeaderMenu = false
                        },
                    )
                }
                LiveTvOptionCard(
                    icon = Icons.Rounded.Settings,
                    title = stringResource(Res.string.live_tv_provider_settings_title),
                    onClick = {
                        settingsSourceTypeName = uiState.sourceType.name
                        showingAdvancedSettings = true
                        showLiveHeaderMenu = false
                    },
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    if (showCatalogEdit) {
        val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        NuvioModalBottomSheet(
            onDismissRequest = { showCatalogEdit = false },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.nuvio_live_edit_catalogs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.nuvio.colors.textPrimary,
                )
                Text(
                    text = stringResource(Res.string.nuvio_live_edit_catalogs_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.nuvio.colors.textSecondary,
                )
                val catalogIds = orderedCatalogs.map { it.key }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lazyItems(items = orderedCatalogs, key = { it.key }) { catalog ->
                        val index = catalogIds.indexOf(catalog.key)
                        XtreamArrangementRow(
                            name = catalog.value,
                            visible = catalog.key !in uiState.hiddenXtreamCatalogs,
                            index = index,
                            size = orderedCatalogs.size,
                            onVisibility = { visible ->
                                val hidden = if (visible) uiState.hiddenXtreamCatalogs - catalog.key else uiState.hiddenXtreamCatalogs + catalog.key
                                LiveTvRepository.saveXtreamCatalogVisibility(hidden)
                                if (!visible && xtreamTabId == catalog.key) xtreamTabId = "all"
                            },
                            onMove = { offset -> catalogArrangement.moveAndSave(catalogIds, index, offset) },
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    channelMenu?.let { channel ->
        val isFavorite = channel.streamUrl in uiState.favoriteUrls
        val isHidden = channelArrangement.hidden(channel.id)
        val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        NuvioModalBottomSheet(
            onDismissRequest = { channelMenu = null },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(Res.string.live_tv_channel_options),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.nuvio.colors.textMuted,
                )
                LiveTvChannelRow(
                    channel = channel,
                    programme = channel.tvgId?.let(uiState.currentProgrammes::get),
                    isFavorite = isFavorite,
                    onFavoriteClick = {
                        LiveTvRepository.toggleXtreamFavorite(channel)
                        favoritesVersion += 1
                    },
                    onClick = {
                        channelMenu = null
                        playChannel(channel)
                    },
                )
                LiveTvOptionCard(
                    icon = Icons.Rounded.PlayArrow,
                    title = stringResource(Res.string.live_tv_play_channel),
                    onClick = {
                        channelMenu = null
                        playChannel(channel)
                    },
                )
                LiveTvOptionCard(
                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    title = stringResource(
                        if (isFavorite) Res.string.live_tv_remove_favorite else Res.string.live_tv_add_favorite,
                    ),
                    onClick = {
                        LiveTvRepository.toggleXtreamFavorite(channel)
                        favoritesVersion += 1
                        channelMenu = null
                    },
                )
                LiveTvOptionCard(
                    icon = if (isHidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                    title = stringResource(
                        if (isHidden) Res.string.live_tv_show_channel else Res.string.live_tv_hide_channel,
                    ),
                    onClick = {
                        channelArrangement.setVisibleAndSave(channel.id, isHidden)
                        channelMenu = null
                    },
                )
                LiveTvOptionCard(
                    icon = if (channel.id in lockedChannelIds) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                    title = stringResource(
                        if (channel.id in lockedChannelIds) Res.string.live_tv_unlock_channel
                        else Res.string.live_tv_lock_channel,
                    ),
                    subtitle = if (channel.id in lockedChannelIds) {
                        stringResource(Res.string.live_tv_locked_channel)
                    } else {
                        null
                    },
                    onClick = {
                        pinRequest = channel to if (channel.id in lockedChannelIds) "unlock" else "lock"
                        channelMenu = null
                    },
                )
                LiveTvOptionCard(
                    icon = Icons.Rounded.DragHandle,
                    title = stringResource(Res.string.live_tv_reorder_channels),
                    subtitle = stringResource(Res.string.live_tv_reorder_hint),
                    onClick = {
                        channelArrangement.begin()
                        editXtreamChannels = true
                        channelMenu = null
                    },
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }

    var fileImportError by rememberSaveable { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        LiveTvRepository.setEpgLoadingActive(true)
        onDispose { LiveTvRepository.setEpgLoadingActive(false) }
    }

    LaunchedEffect(uiState.sourceUrl) {
        if (sourceUrl.isBlank()) sourceUrl = uiState.sourceUrl
    }
    LaunchedEffect(uiState.stalkerSettings) {
        if (stalkerPortalUrl.isBlank()) stalkerPortalUrl = uiState.stalkerSettings.portalUrl
        if (stalkerMacAddress.isBlank()) stalkerMacAddress = uiState.stalkerSettings.macAddress
        if (stalkerUsername.isBlank()) stalkerUsername = uiState.stalkerSettings.username
        if (stalkerPassword.isBlank()) stalkerPassword = uiState.stalkerSettings.password
    }
    LaunchedEffect(uiState.xtreamSettings) {
        if (xtreamServerUrl.isBlank()) xtreamServerUrl = uiState.xtreamSettings.serverUrl
        if (xtreamUsername.isBlank()) xtreamUsername = uiState.xtreamSettings.username
        if (xtreamPassword.isBlank()) xtreamPassword = uiState.xtreamSettings.password
    }
    LaunchedEffect(Unit) {
        if (!uiState.isLoaded && !uiState.isLoading) {
            when {
                uiState.sourceType == LiveTvSourceType.Xtream && uiState.xtreamSettings.isConfigured ->
                    LiveTvRepository.loadXtream(uiState.xtreamSettings, refresh = false)
                uiState.sourceType == LiveTvSourceType.Stalker && uiState.stalkerSettings.isConfigured ->
                    LiveTvRepository.loadStalker(uiState.stalkerSettings)
                LiveTvStorage.loadLocalPlaylistData().orEmpty().isNotBlank() ->
                    LiveTvRepository.loadStoredLocalPlaylist()
                uiState.sourceUrl.isNotBlank() ->
                    LiveTvRepository.load(uiState.sourceUrl)
            }
        }
    }

    val groups = remember(uiState.channels) {
        uiState.channels
            .filterNot { isLikelyCategoryHeading(it.name) }
            .map { it.group }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
    }
    val recentChannel = remember(uiState.recentChannel, uiState.channels) {
        uiState.recentChannel?.let { recent ->
            val currentMatch = uiState.channels.firstOrNull { it.streamUrl == recent.streamUrl }
            if (currentMatch != null) {
                recent.copy(
                    name = currentMatch.name,
                    logoUrl = currentMatch.logoUrl ?: recent.logoUrl,
                    group = currentMatch.group,
                    tvgId = currentMatch.tvgId ?: recent.tvgId,
                )
            } else {
                recent
            }
        }
    }
    val visibleChannels = remember(uiState.channels, uiState.favoriteUrls, query, selectedGroup, favoritesOnly) {
        uiState.channels.filterNot { isLikelyCategoryHeading(it.name) }.filter { channel ->
            (selectedGroup.isBlank() || channel.group == selectedGroup) &&
                (!favoritesOnly || channel.streamUrl in uiState.favoriteUrls) &&
                (query.isBlank() || channel.name.contains(query, ignoreCase = true))
        }
    }
    val loadSource: () -> Unit = {
        scope.launch {
            fileImportError = null
            if (sourceUrl.trim().startsWith("magnet:", ignoreCase = true)) {
                LiveTvIncomingSourceRepository.submitText(sourceUrl)
                editingSource = false
            } else if (LiveTvRepository.load(sourceUrl).isSuccess) {
                onLiveTvServerAdded()
                editingSource = false
                showingAdvancedSettings = false
                selectedGroup = ""
                favoritesOnly = false
            }
        }
        Unit
    }
    val chooseLocalPlaylistFile: () -> Unit = {
        fileImportError = null
        NuvioEnhancedBackupFileBridge.importBackup { result ->
            result
                .onSuccess { payload ->
                    scope.launch {
                        if (LiveTvRepository.loadLocalPlaylist("Selected M3U file", payload).isSuccess) {
                            onLiveTvServerAdded()
                            editingSource = false
                            showingAdvancedSettings = false
                            sourceUrl = LiveTvRepository.uiState.value.sourceUrl
                            selectedGroup = ""
                            favoritesOnly = false
                        }
                    }
                }
                .onFailure { error ->
                    fileImportError = error.message ?: "M3U file could not be read."
                }
        }
        Unit
    }
    val loadStalkerSource: () -> Unit = {
        scope.launch {
            val settings = LiveTvStalkerSettings(
                portalUrl = stalkerPortalUrl,
                macAddress = stalkerMacAddress,
                username = stalkerUsername,
                password = stalkerPassword,
            )
            if (LiveTvRepository.loadStalker(settings).isSuccess) {
                onLiveTvServerAdded()
                showingAdvancedSettings = false
                editingSource = false
                selectedGroup = ""
                favoritesOnly = false
            }
        }
        Unit
    }
    val loadXtreamSource: () -> Unit = {
        scope.launch {
            val settings = LiveTvXtreamSettings(
                serverUrl = xtreamServerUrl,
                username = xtreamUsername,
                password = xtreamPassword,
            )
            if (LiveTvRepository.loadXtream(settings).isSuccess) {
                onLiveTvServerAdded()
                showingAdvancedSettings = false
                editingSource = false
                selectedGroup = ""
                favoritesOnly = false
            }
        }
        Unit
    }
    playingChannel?.let { channel ->
        PlatformBackHandler(enabled = true) { playingChannel = null }
        LockPlayerToLandscape()
        FullscreenPlayerDialog(onDismiss = { playingChannel = null }) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            PlayerScreen(
                profileId = ProfileRepository.activeProfileId,
                title = channel.name,
                sourceUrl = channel.streamUrl,
                sourceHeaders = channel.headers,
                streamType = channel.streamType,
                providerName = "Live TV",
                streamTitle = channel.name,
                streamSubtitle = channel.group.takeIf { it.isNotBlank() },
                logo = channel.logoUrl,
                contentType = "live-tv",
                videoId = channel.id,
                parentMetaId = channel.id.ifBlank { channel.streamUrl },
                parentMetaType = "live-tv",
                providerAddonId = "live-tv",
                onBack = { playingChannel = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
        }
        return
    }

    PlatformBackHandler(
        enabled = (showingAdvancedSettings || editingSource) &&
            (uiState.xtreamSettings.isConfigured || uiState.channels.isNotEmpty() ||
                uiState.stalkerSettings.isConfigured),
    ) {
        catalogArrangement.cancel()
        catalogVisibilityDraft = null
        showingAdvancedSettings = false
        editingSource = false
    }

    if (showingGuide) {
        LiveTvFavoritesGuide(
            channels = if (uiState.sourceType == LiveTvSourceType.Xtream) LiveTvRepository.xtreamFavorites()
                else uiState.channels,
            favoriteUrls = uiState.favoriteUrls,
            programmesByChannel = uiState.programmesByChannel,
            isEpgLoading = uiState.isEpgLoading,
            onChannelClick = playChannel,
            onBack = { showingGuide = false },
            modifier = modifier,
        )
        return
    }

    NuvioScreen(
        modifier = modifier,
        horizontalPadding = 16.dp,
        listState = liveTvListState,
    ) {
        if (showingAdvancedSettings) {
            item {
                NuvioScreenHeader(
                    title = stringResource(Res.string.live_tv_provider_settings_title),
                    includeStatusBarPadding = false,
                    onBack = {
                        catalogArrangement.cancel()
                        catalogVisibilityDraft = null
                        showingAdvancedSettings = false
                    },
                )
            }
            item {
                LiveTvSourceTypeSelector(
                    selectedSourceType = LiveTvSourceType.entries.firstOrNull {
                        it.name == settingsSourceTypeName
                    } ?: LiveTvSourceType.M3u,
                    onSelected = { sourceType ->
                        if (
                            sourceType == LiveTvSourceType.M3u &&
                            uiState.sourceType != LiveTvSourceType.M3u &&
                            sourceUrl == uiState.sourceUrl
                        ) {
                            sourceUrl = ""
                        }
                        settingsSourceTypeName = sourceType.name
                    },
                )
            }
            when (LiveTvSourceType.entries.firstOrNull { it.name == settingsSourceTypeName }) {
                LiveTvSourceType.M3u, null -> item {
                    LiveTvSourceCard(
                        sourceUrl = sourceUrl,
                        isLoading = uiState.isLoading,
                        errorMessage = uiState.errorMessage,
                        fileImportError = fileImportError,
                        hasConnectedSource = uiState.sourceType == LiveTvSourceType.M3u && uiState.channels.isNotEmpty(),
                        onSourceUrlChange = { sourceUrl = it },
                        onLoad = loadSource,
                        onChooseFile = chooseLocalPlaylistFile,
                        onDisconnect = {
                            LiveTvRepository.disconnect()
                            fileImportError = null
                            sourceUrl = ""
                            editingSource = true
                            showingAdvancedSettings = false
                            favoritesOnly = false
                            selectedGroup = ""
                        },
                    )
                }

                LiveTvSourceType.Stalker -> item {
                    LiveTvStalkerSettingsCard(
                        portalUrl = stalkerPortalUrl,
                        macAddress = stalkerMacAddress,
                        username = stalkerUsername,
                        password = stalkerPassword,
                        isLoading = uiState.isLoading,
                        errorMessage = uiState.errorMessage,
                        hasConnectedSource = uiState.sourceType == LiveTvSourceType.Stalker && uiState.channels.isNotEmpty(),
                        onPortalUrlChange = { stalkerPortalUrl = it },
                        onMacAddressChange = { stalkerMacAddress = it },
                        onUsernameChange = { stalkerUsername = it },
                        onPasswordChange = { stalkerPassword = it },
                        onLoad = loadStalkerSource,
                        onDisconnect = {
                            LiveTvRepository.disconnect()
                            editingSource = true
                            showingAdvancedSettings = false
                            favoritesOnly = false
                            selectedGroup = ""
                        },
                    )
                }

                LiveTvSourceType.Xtream -> item {
                    LiveTvXtreamSettingsCard(
                        serverUrl = xtreamServerUrl,
                        username = xtreamUsername,
                        password = xtreamPassword,
                        isLoading = uiState.isLoading,
                        errorMessage = uiState.errorMessage,
                        hasConnectedSource = uiState.sourceType == LiveTvSourceType.Xtream && uiState.isLoaded,
                        onServerUrlChange = { xtreamServerUrl = it },
                        onUsernameChange = { xtreamUsername = it },
                        onPasswordChange = { xtreamPassword = it },
                        onLoad = loadXtreamSource,
                        onDisconnect = {
                            LiveTvRepository.disconnect()
                            editingSource = true
                            showingAdvancedSettings = false
                            favoritesOnly = false
                            selectedGroup = ""
                        },
                    )
                }
            }
            if (!com.nuvio.app.isIos) {
                item {
                    com.nuvio.app.features.player.LiveExternalAudioSettings()
                }
            }
            if (uiState.sourceType == LiveTvSourceType.Xtream && uiState.xtreamCatalogs.isNotEmpty()) {
                item {
                    NuvioSectionLabel(text = "Visible catalogs")
                    val draft = catalogVisibilityDraft
                    if (draft == null) {
                        androidx.compose.material3.TextButton(onClick = {
                            catalogArrangement.begin()
                            catalogVisibilityDraft = uiState.hiddenXtreamCatalogs
                        }) { Text("Reorder or hide catalogs") }
                    } else {
                        XtreamArrangeActions(
                            onSave = {
                                LiveTvRepository.saveXtreamCatalogVisibility(draft)
                                if (xtreamTabId in draft) xtreamTabId = "all"
                                catalogArrangement.save()
                                catalogVisibilityDraft = null
                            },
                            onCancel = {
                                catalogArrangement.cancel()
                                catalogVisibilityDraft = null
                            },
                        )
                    }
                }
                items(count = orderedCatalogs.size, key = { orderedCatalogs[it].key }) { index ->
                    val (id, name) = orderedCatalogs[index]
                    val draft = catalogVisibilityDraft
                    if (draft == null) {
                        Text(name, color = MaterialTheme.nuvio.colors.textPrimary)
                    } else {
                        XtreamArrangementRow(
                            name, id !in draft, index, orderedCatalogs.size,
                            onVisibility = { visible ->
                                catalogVisibilityDraft = if (visible) draft - id else draft + id
                            },
                            onMove = { catalogArrangement.move(orderedCatalogs.map { it.key }, index, it) },
                        )
                    }
                }
            }
            return@NuvioScreen
        }

        item {
            NuvioScreenHeader(
                title = stringResource(Res.string.live_tv_title),
                includeStatusBarPadding = false,
                actions = {
                    NuvioIconActionButton(
                        icon = Icons.Rounded.Settings,
                        contentDescription = stringResource(Res.string.live_tv_settings),
                        onClick = { showLiveHeaderMenu = true },
                    )
                    if (uiState.isLoaded) {
                        NuvioIconActionButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = stringResource(Res.string.live_tv_refresh),
                            onClick = {
                                scope.launch {
                                    when {
                                        uiState.sourceType == LiveTvSourceType.Xtream ->
                                            LiveTvRepository.loadXtream(uiState.xtreamSettings)
                                        uiState.sourceType == LiveTvSourceType.Stalker ->
                                            LiveTvRepository.loadStalker(uiState.stalkerSettings)
                                        LiveTvStorage.loadLocalPlaylistData().orEmpty().isNotBlank() ->
                                            LiveTvRepository.loadStoredLocalPlaylist()
                                        else ->
                                            LiveTvRepository.load(uiState.sourceUrl)
                                    }
                                }
                            },
                        )
                        NuvioIconActionButton(
                            icon = Icons.Rounded.AddLink,
                            contentDescription = stringResource(Res.string.live_tv_add_source),
                            onClick = {
                                if (uiState.sourceType == LiveTvSourceType.Xtream) {
                                    settingsSourceTypeName = LiveTvSourceType.Xtream.name
                                    showingAdvancedSettings = true
                                } else {
                                    editingSource = !editingSource
                                }
                            },
                        )
                    }
                },
            )
        }

        val restoringXtream = uiState.sourceType == LiveTvSourceType.Xtream && uiState.xtreamSettings.isConfigured
        if (editingSource || (uiState.sourceUrl.isBlank() && !restoringXtream)) {
            item {
                LiveTvSourceCard(
                    sourceUrl = sourceUrl,
                    isLoading = uiState.isLoading,
                    errorMessage = uiState.errorMessage,
                    fileImportError = fileImportError,
                    hasConnectedSource = uiState.isLoaded,
                    onSourceUrlChange = { sourceUrl = it },
                    onLoad = loadSource,
                    onChooseFile = chooseLocalPlaylistFile,
                    onDisconnect = {
                        LiveTvRepository.disconnect()
                        fileImportError = null
                        sourceUrl = ""
                        editingSource = true
                        favoritesOnly = false
                        selectedGroup = ""
                    },
                )
            }
        }

        if (recentChannel != null && uiState.sourceType != LiveTvSourceType.Xtream) {
            item {
                LiveTvRecentChannelCard(
                    channel = recentChannel,
                    onClick = {
                        playChannel(
                            uiState.channels.firstOrNull { it.streamUrl == recentChannel.streamUrl }
                                ?: LiveTvChannel(
                                    id = recentChannel.streamUrl,
                                    name = recentChannel.name,
                                    streamUrl = recentChannel.streamUrl,
                                    tvgId = recentChannel.tvgId,
                                    logoUrl = recentChannel.logoUrl,
                                    group = recentChannel.group,
                                ),
                        )
                    },
                )
            }
        }

        if (uiState.sourceType == LiveTvSourceType.Xtream && uiState.isLoaded) {
            // Sticky horizontal catalog tabs: All, Favorites, Recently used,
            // then the account catalogs. Swipe sideways to browse them; they
            // stay pinned while the channel list scrolls far down.
            stickyHeader(key = "live-tv-tabs") {
                val tokens = MaterialTheme.nuvio
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .background(tokens.colors.background)
                        // Sticky header sticks to the very top edge, so
                        // respect the status-bar inset explicitly: tabs sit
                        // below the clock/notifications, never under them.
                        .statusBarsPadding()
                        .padding(vertical = 8.dp),
                ) {
                    val allTabLabel = stringResource(Res.string.live_tv_tab_all)
                    val favoritesTabLabel = stringResource(Res.string.live_tv_tab_favorites)
                    val recentTabLabel = stringResource(Res.string.live_tv_tab_recent)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        lazyItems(
                            items = listOf(
                                Triple("all", allTabLabel, Icons.Rounded.Tv),
                                Triple("favorites", favoritesTabLabel, Icons.Rounded.Star),
                                Triple("recent", recentTabLabel, Icons.Rounded.History),
                            ),
                            key = { it.first },
                        ) { (tabId, label, icon) ->
                            LiveTvTabChip(
                                label = label,
                                icon = icon,
                                selected = xtreamTabId == tabId,
                                onClick = { xtreamTabId = tabId },
                            )
                        }
                        lazyItems(items = visibleCatalogs, key = { it.key }) { catalog ->
                            LiveTvTabChip(
                                label = catalog.value,
                                icon = null,
                                selected = xtreamTabId == catalog.key,
                                onClick = { xtreamTabId = catalog.key },
                                onLongClick = { showCatalogEdit = true },
                            )
                        }
                    }
                }
            }

            if (editXtreamChannels) {
                item(key = "live-tv-reorder-banner") {
                    val tokens = MaterialTheme.nuvio
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = tokens.colors.surface,
                        shape = tokens.shapes.compactCard,
                        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.accent),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DragHandle,
                                contentDescription = null,
                                tint = tokens.colors.accent,
                            )
                            Text(
                                text = stringResource(Res.string.live_tv_reorder_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.textPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    channelArrangement.save()
                                    editXtreamChannels = false
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = tokens.colors.accent,
                                )
                                Text(stringResource(Res.string.live_tv_done))
                            }
                        }
                    }
                }
            }

            when {
                xtreamCatalogStatus == "loading" && pagedXtreamChannels.isEmpty() -> item(key = "live-tv-loading") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.nuvio.colors.accent)
                        Spacer(modifier = Modifier.size(12.dp))
                        Text(
                            text = stringResource(Res.string.live_tv_loading_channels),
                            color = MaterialTheme.nuvio.colors.textPrimary,
                        )
                    }
                }
                xtreamCatalogStatus != null && xtreamCatalogStatus != "loading" &&
                    pagedXtreamChannels.isEmpty() -> item(key = "live-tv-status") {
                    Text(
                        text = xtreamCatalogStatus.orEmpty(),
                        color = MaterialTheme.nuvio.colors.textPrimary,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
                pagedXtreamChannels.isEmpty() -> item(key = "live-tv-empty-tab") {
                    Text(
                        text = stringResource(
                            when (xtreamTabId) {
                                "favorites" -> Res.string.live_tv_no_favorites_yet
                                "recent" -> Res.string.live_tv_no_recent_yet
                                else -> Res.string.live_tv_no_recent_yet
                            },
                        ),
                        color = MaterialTheme.nuvio.colors.textMuted,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }

            items(count = pagedXtreamChannels.size, key = { index -> pagedXtreamChannels[index].id }) { index ->
                val channel = pagedXtreamChannels[index]
                if (editXtreamChannels) {
                    XtreamArrangementRow(
                        name = channel.name,
                        visible = !channelArrangement.hidden(channel.id),
                        index = index,
                        size = visibleXtreamChannels.size,
                        onVisibility = { channelArrangement.setVisible(channel.id, it) },
                        onMove = { offset ->
                            channelArrangement.move(visibleXtreamChannels.map { it.id }, index, offset)
                        },
                        onDraggingChanged = { dragging ->
                            draggingChannelId = if (dragging) channel.id else null
                        },
                        modifier = Modifier.animateItem(),
                    )
                } else {
                    // Normal mode: long-press only opens the options sheet.
                    // Drag-reorder lives exclusively in reorder/hide mode so
                    // scrolling the channel list is never blocked.
                    LiveTvChannelRow(
                        channel = channel,
                        programme = channel.tvgId?.let(uiState.currentProgrammes::get),
                        isFavorite = channel.streamUrl in uiState.favoriteUrls,
                        onFavoriteClick = {
                            LiveTvRepository.toggleXtreamFavorite(channel)
                            favoritesVersion += 1
                        },
                        onClick = { playChannel(channel) },
                        onLongClick = { channelMenu = channel },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            if (xtreamLoadingMore || visibleChannelCount < visibleXtreamChannels.size) {
                item(key = "live-tv-loading-more") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.nuvio.colors.accent,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            return@NuvioScreen
        }

        if (uiState.channels.isNotEmpty()) {
            item {
                NuvioInputField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(Res.string.live_tv_search),
                    trailingContent = {
                        if (query.isBlank()) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MaterialTheme.nuvio.colors.textMuted,
                            )
                        } else {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.nuvio.colors.textMuted,
                                )
                            }
                        }
                    },
                )
            }

            item {
                LiveTvFilterRow(
                    groups = groups,
                    selectedGroup = selectedGroup,
                    favoritesOnly = favoritesOnly,
                    allLabel = stringResource(Res.string.live_tv_all_channels),
                    favoritesLabel = stringResource(Res.string.live_tv_favorites),
                    categoryLabel = stringResource(Res.string.live_tv_choose_category),
                    onAllSelected = {
                        favoritesOnly = false
                        selectedGroup = ""
                    },
                    onFavoritesSelected = {
                        favoritesOnly = true
                        selectedGroup = ""
                    },
                    onGroupSelected = {
                        favoritesOnly = false
                        selectedGroup = it
                    },
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NuvioSectionLabel(text = stringResource(Res.string.live_tv_channels))
                    Text(
                        text = stringResource(Res.string.live_tv_channel_count, visibleChannels.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.nuvio.colors.textMuted,
                    )
                }
            }

            items(
                count = visibleChannels.size,
                key = { index -> visibleChannels[index].id },
            ) { index ->
                LiveTvChannelRow(
                    channel = visibleChannels[index],
                    programme = visibleChannels[index].tvgId?.let(uiState.currentProgrammes::get),
                    isFavorite = visibleChannels[index].streamUrl in uiState.favoriteUrls,
                    onFavoriteClick = { LiveTvRepository.toggleFavorite(visibleChannels[index]) },
                    onClick = { playChannel(visibleChannels[index]) },
                )
            }
        } else if (!uiState.isLoading && !editingSource) {
            item {
                LiveTvEmptyState(onAddSource = { editingSource = true })
            }
        }
    }
}

@Composable
private fun LiveTvRecentChannelCard(
    channel: LiveTvRecentChannel,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .nuvioKeyboardFocusIndicator(tokens.shapes.card),
        onClick = onClick,
        color = tokens.colors.surface,
        shape = tokens.shapes.card,
        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(tokens.spacing.cardPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(tokens.colors.overlaySelected)
                    .border(
                        width = NuvioTokens.Border.thin,
                        color = tokens.colors.borderSubtle,
                        shape = RoundedCornerShape(16.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (!channel.logoUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = channel.logoUrl,
                        contentDescription = channel.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(7.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = stringResource(Res.string.live_tv_recent_channel_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.colors.textMuted,
                )
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.group.isNotBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(tokens.colors.accent),
                        )
                        Text(
                            text = channel.group,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

            }

            Surface(
                color = tokens.colors.overlaySelected,
                shape = tokens.shapes.chip,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                    )
                    Text(
                        text = stringResource(Res.string.live_tv_recent_channel_cta),
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LiveTvSourceCard(
    sourceUrl: String,
    isLoading: Boolean,
    errorMessage: String?,
    fileImportError: String?,
    hasConnectedSource: Boolean,
    onSourceUrlChange: (String) -> Unit,
    onLoad: () -> Unit,
    onChooseFile: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = tokens.colors.surface,
        shape = tokens.shapes.card,
    ) {
        Column(
            modifier = Modifier.padding(tokens.spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
            ) {
                Box(
                    modifier = Modifier
                        .size(NuvioTokens.Space.s48)
                        .clip(tokens.shapes.compactCard)
                        .background(tokens.colors.overlaySelected),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AddLink,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                    )
                }
                Column {
                    Text(
                        text = stringResource(Res.string.live_tv_source_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(Res.string.live_tv_empty_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
            }
            NuvioInputField(
                value = sourceUrl,
                onValueChange = onSourceUrlChange,
                placeholder = stringResource(Res.string.live_tv_source_hint),
            )
            (errorMessage ?: fileImportError)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.danger,
                )
            }
            NuvioPrimaryButton(
                text = stringResource(Res.string.live_tv_load),
                enabled = sourceUrl.isNotBlank() && !isLoading,
                onClick = onLoad,
            )
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading,
                onClick = onChooseFile,
            ) {
                Text(text = stringResource(Res.string.live_tv_load_file))
            }
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(NuvioTokens.Icon.md)
                        .align(Alignment.CenterHorizontally),
                    color = tokens.colors.accent,
                    strokeWidth = 2.dp,
                )
            }
            if (hasConnectedSource) {
                Text(
                    text = stringResource(Res.string.live_tv_disconnect),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clickable(onClick = onDisconnect)
                        .padding(8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.danger,
                )
            }
        }
    }
}

@Composable
internal fun LiveTvStalkerSettingsCard(
    portalUrl: String,
    macAddress: String,
    username: String,
    password: String,
    isLoading: Boolean,
    errorMessage: String?,
    hasConnectedSource: Boolean,
    onPortalUrlChange: (String) -> Unit,
    onMacAddressChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onLoad: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = tokens.colors.surface,
        shape = tokens.shapes.card,
        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(tokens.spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
            ) {
                Box(
                    modifier = Modifier
                        .size(NuvioTokens.Space.s48)
                        .clip(tokens.shapes.compactCard)
                        .background(tokens.colors.overlaySelected),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                    )
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.live_tv_source_stalker),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(Res.string.live_tv_stalker_settings_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
            }

            NuvioInputField(
                value = portalUrl,
                onValueChange = onPortalUrlChange,
                placeholder = stringResource(Res.string.live_tv_stalker_portal_hint),
            )
            NuvioInputField(
                value = macAddress,
                onValueChange = onMacAddressChange,
                placeholder = stringResource(Res.string.live_tv_stalker_mac_hint),
            )
            NuvioInputField(
                value = username,
                onValueChange = onUsernameChange,
                placeholder = stringResource(Res.string.live_tv_stalker_username_hint),
            )
            NuvioInputField(
                value = password,
                onValueChange = onPasswordChange,
                placeholder = stringResource(Res.string.live_tv_stalker_password_hint),
            )

            errorMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.danger,
                )
            }
            NuvioPrimaryButton(
                text = stringResource(Res.string.live_tv_load),
                enabled = portalUrl.isNotBlank() && macAddress.isNotBlank() && !isLoading,
                onClick = onLoad,
            )
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(NuvioTokens.Icon.md)
                        .align(Alignment.CenterHorizontally),
                    color = tokens.colors.accent,
                    strokeWidth = 2.dp,
                )
            }
            if (hasConnectedSource) {
                Text(
                    text = stringResource(Res.string.live_tv_disconnect),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clickable(onClick = onDisconnect)
                        .padding(8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.danger,
                )
            }
        }
    }
}

@Composable
internal fun LiveTvXtreamSettingsCard(
    serverUrl: String,
    username: String,
    password: String,
    isLoading: Boolean,
    errorMessage: String?,
    hasConnectedSource: Boolean,
    onServerUrlChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onLoad: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = tokens.colors.surface,
        shape = tokens.shapes.card,
        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.borderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(tokens.spacing.cardPadding),
            verticalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTokens.Space.s12),
            ) {
                Box(
                    modifier = Modifier
                        .size(NuvioTokens.Space.s48)
                        .clip(tokens.shapes.compactCard)
                        .background(tokens.colors.overlaySelected),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = tokens.colors.accent,
                    )
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.live_tv_source_xtream),
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.colors.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(Res.string.live_tv_xtream_settings_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
            }

            NuvioInputField(
                value = serverUrl,
                onValueChange = onServerUrlChange,
                placeholder = stringResource(Res.string.live_tv_xtream_server_hint),
            )
            NuvioInputField(
                value = username,
                onValueChange = onUsernameChange,
                placeholder = stringResource(Res.string.live_tv_xtream_username_hint),
            )
            NuvioInputField(
                value = password,
                onValueChange = onPasswordChange,
                placeholder = stringResource(Res.string.live_tv_xtream_password_hint),
            )

            errorMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.danger,
                )
            }
            NuvioPrimaryButton(
                text = stringResource(Res.string.live_tv_load),
                enabled = serverUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank() && !isLoading,
                onClick = onLoad,
            )
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(NuvioTokens.Icon.md)
                        .align(Alignment.CenterHorizontally),
                    color = tokens.colors.accent,
                    strokeWidth = 2.dp,
                )
            }
            if (hasConnectedSource) {
                Text(
                    text = stringResource(Res.string.live_tv_disconnect),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clickable(onClick = onDisconnect)
                        .padding(8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.danger,
                )
            }
        }
    }
}

@Composable
internal fun LiveTvSourceTypeSelector(
    selectedSourceType: LiveTvSourceType,
    onSelected: (LiveTvSourceType) -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val sourceTypes = listOf(
            LiveTvSourceType.M3u to stringResource(Res.string.live_tv_source_m3u),
            LiveTvSourceType.Stalker to stringResource(Res.string.live_tv_source_stalker),
            LiveTvSourceType.Xtream to stringResource(Res.string.live_tv_source_xtream),
        )
        sourceTypes.forEach { (sourceType, label) ->
            val selected = sourceType == selectedSourceType
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .nuvioKeyboardFocusIndicator(tokens.shapes.chip),
                onClick = { onSelected(sourceType) },
                color = if (selected) tokens.colors.overlaySelected else tokens.colors.surfaceCard,
                contentColor = if (selected) tokens.colors.textPrimary else tokens.colors.textMuted,
                shape = tokens.shapes.chip,
                border = BorderStroke(
                    NuvioTokens.Border.thin,
                    if (selected) tokens.colors.accent.copy(alpha = 0.52f) else tokens.colors.borderSubtle,
                ),
            ) {
                Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LiveTvChannelRow(
    channel: LiveTvChannel,
    programme: LiveTvProgramme?,
    isFavorite: Boolean,
    onFavoriteClick: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick),
        color = tokens.colors.surface,
        shape = tokens.shapes.compactCard,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(tokens.colors.surfaceCard),
                contentAlignment = Alignment.Center,
            ) {
                if (!channel.logoUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = channel.logoUrl,
                        contentDescription = channel.name,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = tokens.colors.textMuted,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.colors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.group.isNotBlank()) {
                    Text(
                        text = channel.group,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (programme != null) {
                    Text(
                        text = buildString {
                            append(programme.title)
                            append("  •  ")
                            append(LiveTvClock.formatLocalTime(programme.startEpochMs))
                            append(" - ")
                            append(LiveTvClock.formatLocalTime(programme.stopEpochMs))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onFavoriteClick,
                modifier = Modifier.nuvioKeyboardFocusIndicator(tokens.shapes.avatar),
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = stringResource(Res.string.live_tv_favorite),
                    tint = if (isFavorite) tokens.colors.warning else tokens.colors.textMuted,
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(tokens.shapes.avatar)
                    .background(tokens.colors.overlaySelected),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = tokens.colors.accent,
                )
            }
        }
    }
}

@Composable
private fun LiveTvEmptyState(onAddSource: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 56.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Tv,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = tokens.colors.textMuted,
        )
        Text(
            text = stringResource(Res.string.live_tv_empty_title),
            style = MaterialTheme.typography.titleLarge,
            color = tokens.colors.textPrimary,
        )
        Text(
            text = stringResource(Res.string.live_tv_empty_description),
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
        )
        Spacer(modifier = Modifier.height(4.dp))
        NuvioPrimaryButton(
            text = stringResource(Res.string.live_tv_add_source),
            modifier = Modifier.fillMaxWidth(0.72f),
            onClick = onAddSource,
        )
    }
}


private const val LiveTvPageSize = 20

@Composable
private fun LiveTvTabChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
        color = if (selected) tokens.colors.accent else tokens.colors.surface,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            NuvioTokens.Border.thin,
            if (selected) tokens.colors.accent else tokens.colors.borderSubtle,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) tokens.colors.onAccent else tokens.colors.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) tokens.colors.onAccent else tokens.colors.textPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun LiveTvOptionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = tokens.colors.surface,
        shape = tokens.shapes.compactCard,
        border = BorderStroke(NuvioTokens.Border.thin, tokens.colors.borderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(tokens.colors.overlaySelected),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tokens.colors.accent,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.textPrimary,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
            }
        }
    }
}


/** Adding a Live TV server shows the Live TV button in the navigation bar. */
internal fun onLiveTvServerAdded() {
    NuvioEnhancedSettingsRepository.setLiveTvEnabled(true)
    ThemeSettingsRepository.setLiveNavEnabled(true)
}
