package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.livetv.LiveTvSourceCard
import com.nuvio.app.features.livetv.LiveTvSourceType
import com.nuvio.app.features.livetv.LiveTvSourceTypeSelector
import com.nuvio.app.features.livetv.LiveTvStalkerSettings
import com.nuvio.app.features.livetv.LiveTvStalkerSettingsCard
import com.nuvio.app.features.livetv.LiveTvXtreamSettings
import com.nuvio.app.features.livetv.LiveTvXtreamSettingsCard
import com.nuvio.app.isIos
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.live_tv_title
import nuvio.composeapp.generated.resources.nuvio_enhanced_live_tv_desc
import nuvio.composeapp.generated.resources.nuvio_enhanced_live_tv_title
import nuvio.composeapp.generated.resources.nuvio_enhanced_nav_bar_show_live
import nuvio.composeapp.generated.resources.nuvio_enhanced_nav_bar_tab_description
import org.jetbrains.compose.resources.stringResource

/**
 * Live TV settings restored to the main Settings list (Ali, 2026-12-23:
 * between Watch Party and Appearance), reusing the exact Enhanced/Live TV
 * source cards (M3U / Stalker / Xtream) and toggles. Adding a server
 * successfully turns the Live TV navigation-bar button on.
 */
internal fun LazyListScope.liveTvSettingsContent(isTablet: Boolean) {
    item {
        val enhancedSettings by remember {
            NuvioEnhancedSettingsRepository.ensureLoaded()
            NuvioEnhancedSettingsRepository.uiState
        }.collectAsStateWithLifecycle()
        val liveNavEnabled by ThemeSettingsRepository.liveNavEnabled.collectAsStateWithLifecycle()
        SettingsSection(
            title = stringResource(Res.string.live_tv_title),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.nuvio_enhanced_live_tv_title),
                    description = stringResource(Res.string.nuvio_enhanced_live_tv_desc),
                    checked = enhancedSettings.liveTvEnabled,
                    isTablet = isTablet,
                    onCheckedChange = NuvioEnhancedSettingsRepository::setLiveTvEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsSwitchRow(
                    title = stringResource(Res.string.nuvio_enhanced_nav_bar_show_live),
                    description = stringResource(Res.string.nuvio_enhanced_nav_bar_tab_description),
                    checked = liveNavEnabled,
                    isTablet = isTablet,
                    onCheckedChange = ThemeSettingsRepository::setLiveNavEnabled,
                )
            }
        }
    }

    item {
        val uiState by remember {
            LiveTvRepository.ensureLoaded()
            LiveTvRepository.uiState
        }.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        var sourceTypeName by rememberSaveable { mutableStateOf(uiState.sourceType.name) }
        var sourceUrl by rememberSaveable { mutableStateOf(uiState.sourceUrl) }
        var stalkerPortalUrl by rememberSaveable { mutableStateOf(uiState.stalkerSettings.portalUrl) }
        var stalkerMacAddress by rememberSaveable { mutableStateOf(uiState.stalkerSettings.macAddress) }
        var stalkerUsername by rememberSaveable { mutableStateOf(uiState.stalkerSettings.username) }
        var stalkerPassword by rememberSaveable { mutableStateOf(uiState.stalkerSettings.password) }
        var xtreamServerUrl by rememberSaveable { mutableStateOf(uiState.xtreamSettings.serverUrl) }
        var xtreamUsername by rememberSaveable { mutableStateOf(uiState.xtreamSettings.username) }
        var xtreamPassword by rememberSaveable { mutableStateOf(uiState.xtreamSettings.password) }
        var fileImportError by rememberSaveable { mutableStateOf<String?>(null) }
        var addedMessage by rememberSaveable { mutableStateOf<String?>(null) }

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

        fun onServerAdded() {
            // Adding a server shows the Live TV button in the navigation bar.
            NuvioEnhancedSettingsRepository.setLiveTvEnabled(true)
            ThemeSettingsRepository.setLiveNavEnabled(true)
            addedMessage = "تمت إضافة السيرفر، وظهر زر Live TV بشريط التنقل."
        }

        val sourceType = LiveTvSourceType.entries.firstOrNull { it.name == sourceTypeName }
            ?: LiveTvSourceType.M3u
        SettingsSection(
            title = "السيرفرات والمصادر",
            isTablet = isTablet,
        ) {
            LiveTvSourceTypeSelector(
                selectedSourceType = sourceType,
                onSelected = { sourceTypeName = it.name },
            )
            when (sourceType) {
                LiveTvSourceType.M3u -> LiveTvSourceCard(
                    sourceUrl = sourceUrl,
                    isLoading = uiState.isLoading,
                    errorMessage = uiState.errorMessage,
                    fileImportError = fileImportError,
                    hasConnectedSource = uiState.sourceType == LiveTvSourceType.M3u &&
                        uiState.channels.isNotEmpty(),
                    onSourceUrlChange = { sourceUrl = it },
                    onLoad = {
                        scope.launch {
                            fileImportError = null
                            if (LiveTvRepository.load(sourceUrl).isSuccess) onServerAdded()
                        }
                    },
                    onChooseFile = {
                        fileImportError = null
                        NuvioEnhancedBackupFileBridge.importBackup { result ->
                            result
                                .onSuccess { payload ->
                                    scope.launch {
                                        if (LiveTvRepository.loadLocalPlaylist(
                                                "Selected M3U file",
                                                payload,
                                            ).isSuccess
                                        ) {
                                            sourceUrl = LiveTvRepository.uiState.value.sourceUrl
                                            onServerAdded()
                                        }
                                    }
                                }
                                .onFailure { error ->
                                    fileImportError = error.message ?: "M3U file could not be read."
                                }
                        }
                    },
                    onDisconnect = {
                        LiveTvRepository.disconnect()
                        fileImportError = null
                        sourceUrl = ""
                        addedMessage = null
                    },
                )

                LiveTvSourceType.Stalker -> LiveTvStalkerSettingsCard(
                    portalUrl = stalkerPortalUrl,
                    macAddress = stalkerMacAddress,
                    username = stalkerUsername,
                    password = stalkerPassword,
                    isLoading = uiState.isLoading,
                    errorMessage = uiState.errorMessage,
                    hasConnectedSource = uiState.sourceType == LiveTvSourceType.Stalker &&
                        uiState.channels.isNotEmpty(),
                    onPortalUrlChange = { stalkerPortalUrl = it },
                    onMacAddressChange = { stalkerMacAddress = it },
                    onUsernameChange = { stalkerUsername = it },
                    onPasswordChange = { stalkerPassword = it },
                    onLoad = {
                        scope.launch {
                            val settings = LiveTvStalkerSettings(
                                portalUrl = stalkerPortalUrl,
                                macAddress = stalkerMacAddress,
                                username = stalkerUsername,
                                password = stalkerPassword,
                            )
                            if (LiveTvRepository.loadStalker(settings).isSuccess) onServerAdded()
                        }
                    },
                    onDisconnect = {
                        LiveTvRepository.disconnect()
                        addedMessage = null
                    },
                )

                LiveTvSourceType.Xtream -> LiveTvXtreamSettingsCard(
                    serverUrl = xtreamServerUrl,
                    username = xtreamUsername,
                    password = xtreamPassword,
                    isLoading = uiState.isLoading,
                    errorMessage = uiState.errorMessage,
                    hasConnectedSource = uiState.sourceType == LiveTvSourceType.Xtream &&
                        uiState.isLoaded,
                    onServerUrlChange = { xtreamServerUrl = it },
                    onUsernameChange = { xtreamUsername = it },
                    onPasswordChange = { xtreamPassword = it },
                    onLoad = {
                        scope.launch {
                            val settings = LiveTvXtreamSettings(
                                serverUrl = xtreamServerUrl,
                                username = xtreamUsername,
                                password = xtreamPassword,
                            )
                            if (LiveTvRepository.loadXtream(settings).isSuccess) onServerAdded()
                        }
                    },
                    onDisconnect = {
                        LiveTvRepository.disconnect()
                        addedMessage = null
                    },
                )
            }
            addedMessage?.let { message ->
                Text(
                    text = message,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }

    if (!isIos) {
        item {
            com.nuvio.app.features.player.LiveExternalAudioSettings()
        }
    }
}
