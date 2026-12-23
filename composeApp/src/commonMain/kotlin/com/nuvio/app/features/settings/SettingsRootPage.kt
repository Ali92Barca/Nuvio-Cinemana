package com.nuvio.app.features.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.settingsRootContent(
    isTablet: Boolean,
    onPageClick: (SettingsPage) -> Unit,
    onSwitchProfileClick: (() -> Unit)? = null,
    onWatchPartyClick: (() -> Unit)? = null,
    onLiveTvClick: (() -> Unit)? = null,
    onFriendsClick: (() -> Unit)? = null,
    category: SettingsCategory? = null,
) {
    // Live TV / Friends destinations and the Friends nav toggle moved out
    // of Settings root: Live and Friends are reached from the navigation
    // bar (visibility in Enhanced -> Navigation Bar), so no rows here.
    SettingsCategory.entries.filter { category == null || it == category }.forEach { group ->
        item(key = group.name) {
            SettingsGroup(isTablet = isTablet) {
                when (group) {
                    SettingsCategory.You -> {
                        SettingsPageRow(
                            page = SettingsPage.Account,
                            description = Res.string.compose_settings_root_account_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(SettingsPage.Profile.titleRes),
                            description = stringResource(Res.string.profile_insights_section_overview),
                            icon = SettingsPage.Profile.icon,
                            isTablet = isTablet,
                            onClick = { onPageClick(SettingsPage.Profile) },
                        )
                        if (onSwitchProfileClick != null) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.compose_settings_root_switch_profile_title),
                                description = stringResource(Res.string.compose_settings_root_switch_profile_description),
                                icon = Icons.Default.People,
                                isTablet = isTablet,
                                onClick = onSwitchProfileClick,
                            )
                        }
                        if (onWatchPartyClick != null) {
                            SettingsGroupDivider(isTablet = isTablet)
                            SettingsNavigationRow(
                                title = stringResource(Res.string.party_title),
                                description = stringResource(Res.string.party_settings_description),
                                icon = Icons.Rounded.Groups,
                                isTablet = isTablet,
                                onClick = onWatchPartyClick,
                            )
                        }
                        // Live TV settings between Watch Party and Appearance
                        // (Ali, 2026-12-23): servers/sources inside; adding a
                        // server shows the Live TV navigation-bar button.
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(SettingsPage.LiveTv.titleRes),
                            description = stringResource(Res.string.nuvio_enhanced_live_tv_desc),
                            icon = Icons.Rounded.Tv,
                            isTablet = isTablet,
                            onClick = { onPageClick(SettingsPage.LiveTv) },
                        )
                    }
                    SettingsCategory.Look -> {
                        SettingsPageRow(
                            page = SettingsPage.Appearance,
                            description = Res.string.settings_appearance_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Layout,
                            description = Res.string.compose_settings_root_layout_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.Watch -> {
                        SettingsPageRow(
                            page = SettingsPage.ContentDiscovery,
                            description = Res.string.compose_settings_root_content_discovery_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Addons,
                            description = Res.string.addons_appstore_add_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Playback,
                            description = Res.string.settings_playback_subtitle,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                    SettingsCategory.Enhanced -> {
                        val enhancedSettings by remember {
                            NuvioEnhancedSettingsRepository.ensureLoaded()
                            NuvioEnhancedSettingsRepository.uiState
                        }.collectAsStateWithLifecycle()
                        val uriHandler = LocalUriHandler.current
                        SettingsNavigationRow(
                            title = stringResource(Res.string.settings_nuvio_enhanced_title),
                            description = stringResource(Res.string.settings_nuvio_enhanced_description),
                            icon = Icons.Rounded.AutoAwesome,
                            isTablet = isTablet,
                            highlighted = enhancedSettings.hasNewFeatures,
                            onClick = { onPageClick(SettingsPage.NuvioEnhanced) },
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsNavigationRow(
                            title = stringResource(Res.string.nuvio_enhanced_footer_discord),
                            description = stringResource(Res.string.settings_nuvio_enhanced_discord_description),
                            icon = Icons.Default.People,
                            isTablet = isTablet,
                            onClick = { uriHandler.openUri(NuvioEnhancedDiscordUrl) },
                        )
                    }
                    SettingsCategory.Services -> {
                        SettingsPageRow(
                            page = SettingsPage.Integrations,
                            description = Res.string.compose_settings_root_integrations_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        val enhancedSettings by remember {
                            NuvioEnhancedSettingsRepository.ensureLoaded()
                            NuvioEnhancedSettingsRepository.uiState
                        }.collectAsStateWithLifecycle()
                        SettingsNavigationRow(
                            title = stringResource(SettingsPage.TraktAuthentication.titleRes),
                            description = stringResource(Res.string.compose_settings_root_tracking_description),
                            icon = SettingsPage.TraktAuthentication.icon,
                            isTablet = isTablet,
                            highlighted = enhancedSettings.isNew(NuvioEnhancedFeature.AnimeTracking),
                            onClick = {
                                NuvioEnhancedSettingsRepository.markFeatureSeen(NuvioEnhancedFeature.AnimeTracking)
                                onPageClick(SettingsPage.TraktAuthentication)
                            },
                        )
                    }
                    SettingsCategory.System -> {
                        SettingsPageRow(
                            page = SettingsPage.Notifications,
                            description = Res.string.compose_settings_root_notifications_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.Advanced,
                            description = Res.string.compose_settings_root_advanced_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                        SettingsGroupDivider(isTablet = isTablet)
                        SettingsPageRow(
                            page = SettingsPage.About,
                            description = Res.string.compose_settings_root_about_description,
                            isTablet = isTablet,
                            onPageClick = onPageClick,
                        )
                    }
                }
            }
        }
    }
    settingsFooterContent(isTablet = isTablet)
}

@Composable
private fun SettingsPageRow(
    page: SettingsPage,
    description: StringResource,
    isTablet: Boolean,
    onPageClick: (SettingsPage) -> Unit,
) {
    SettingsNavigationRow(
        title = stringResource(page.titleRes),
        description = stringResource(description),
        icon = page.icon,
        isTablet = isTablet,
        onClick = { onPageClick(page) },
    )
}
