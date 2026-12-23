package com.nuvio.app.features.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.DialogButton
import com.nuvio.app.core.ui.DialogButtons
import com.nuvio.app.core.ui.DialogButtonStyle
import com.nuvio.app.core.ui.DialogSurface
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.anime.AnimeTrackingAuthUiState
import com.nuvio.app.features.anime.AniListTrackingRepository
import com.nuvio.app.features.anime.MyAnimeListTrackingRepository
import com.nuvio.app.features.anime.AnimeTrackingProvider
import com.nuvio.app.features.anime.AnimeTrackingProviderPreferences
import com.nuvio.app.features.anime.AnimeTrackingSettingsRepository
import com.nuvio.app.features.simkl.SimklAuthError
import com.nuvio.app.features.simkl.SimklAuthRepository
import com.nuvio.app.features.simkl.SimklAuthUiState
import com.nuvio.app.features.simkl.SimklBrandAsset
import com.nuvio.app.features.simkl.SimklConnectionMode
import nuvio.composeapp.generated.resources.simkl_pin_instruction
import nuvio.composeapp.generated.resources.tracking_code_copied
import nuvio.composeapp.generated.resources.tracking_code_tap_to_copy
import nuvio.composeapp.generated.resources.simkl_pin_connect
import com.nuvio.app.features.simkl.SimklSyncRepository
import com.nuvio.app.features.simkl.simklBrandPainter
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import com.nuvio.app.features.trakt.TraktAuthRepository
import com.nuvio.app.features.trakt.TraktSyncRepository
import com.nuvio.app.features.trakt.TraktAuthUiState
import com.nuvio.app.features.trakt.TraktBrandAsset
import com.nuvio.app.features.trakt.TraktConnectionMode
import com.nuvio.app.features.trakt.traktBrandPainter
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.settings_mdblist_disconnect_description
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.action_collapse
import nuvio.composeapp.generated.resources.action_expand
import nuvio.composeapp.generated.resources.settings_simkl_authorization_expired
import nuvio.composeapp.generated.resources.settings_simkl_authorization_revoked
import nuvio.composeapp.generated.resources.settings_simkl_connect
import nuvio.composeapp.generated.resources.settings_simkl_connected_as
import nuvio.composeapp.generated.resources.settings_simkl_connected_description
import nuvio.composeapp.generated.resources.settings_simkl_default_user
import nuvio.composeapp.generated.resources.settings_simkl_disconnect
import nuvio.composeapp.generated.resources.settings_simkl_disconnect_description
import nuvio.composeapp.generated.resources.settings_simkl_finish_sign_in
import nuvio.composeapp.generated.resources.settings_simkl_invalid_callback
import nuvio.composeapp.generated.resources.settings_simkl_missing_credentials
import nuvio.composeapp.generated.resources.settings_simkl_open_login
import nuvio.composeapp.generated.resources.settings_simkl_sign_in_description
import nuvio.composeapp.generated.resources.settings_simkl_sign_in_failed
import nuvio.composeapp.generated.resources.settings_simkl_sync_info_action
import nuvio.composeapp.generated.resources.settings_simkl_sync_now
import nuvio.composeapp.generated.resources.settings_simkl_visit
import nuvio.composeapp.generated.resources.settings_tracking_approval_redirect
import nuvio.composeapp.generated.resources.settings_tracking_disconnect_description
import nuvio.composeapp.generated.resources.settings_tracking_disconnect_title
import nuvio.composeapp.generated.resources.settings_tracking_not_connected
import nuvio.composeapp.generated.resources.settings_trakt_approval_redirect
import nuvio.composeapp.generated.resources.settings_trakt_connect
import nuvio.composeapp.generated.resources.settings_trakt_connected_as
import nuvio.composeapp.generated.resources.settings_trakt_default_user
import nuvio.composeapp.generated.resources.settings_trakt_disconnect
import nuvio.composeapp.generated.resources.settings_trakt_disconnect_description
import nuvio.composeapp.generated.resources.settings_trakt_failed_open_browser
import nuvio.composeapp.generated.resources.settings_trakt_finish_sign_in
import nuvio.composeapp.generated.resources.settings_trakt_missing_credentials
import nuvio.composeapp.generated.resources.settings_trakt_open_login
import nuvio.composeapp.generated.resources.settings_trakt_save_actions_description
import nuvio.composeapp.generated.resources.settings_trakt_sign_in_description
import nuvio.composeapp.generated.resources.settings_trakt_sync_now
import nuvio.composeapp.generated.resources.logo_anilist
import nuvio.composeapp.generated.resources.logo_mal
import nuvio.composeapp.generated.resources.settings_anime_approval_description
import nuvio.composeapp.generated.resources.settings_anime_automatic_scrobble
import nuvio.composeapp.generated.resources.settings_anime_connect
import nuvio.composeapp.generated.resources.settings_anime_connected_as
import nuvio.composeapp.generated.resources.settings_anime_connected_description
import nuvio.composeapp.generated.resources.settings_anime_disconnect
import nuvio.composeapp.generated.resources.settings_anime_explicit_watched_sync
import nuvio.composeapp.generated.resources.settings_anime_finish_sign_in
import nuvio.composeapp.generated.resources.settings_anime_missing_client_id
import nuvio.composeapp.generated.resources.settings_anime_open_login
import nuvio.composeapp.generated.resources.settings_anime_sign_in_description
import nuvio.composeapp.generated.resources.settings_anime_visit
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal enum class TrackingBrand(val displayName: String) {
    NUVIO("Nuvio"),
    TRAKT("Trakt"),
    SIMKL("Simkl"),
    MDBLIST("MDBList"),
    TMDB("TMDB"),
    ANILIST("AniList"),
    MY_ANIME_LIST("MyAnimeList"),
}

internal enum class TrackingConnectionCardMode {
    DISCONNECTED,
    AWAITING_APPROVAL,
    CONNECTED,
}

internal fun isTrackingBrandAvailable(
    brand: TrackingBrand,
    traktConnected: Boolean,
    simklConnected: Boolean,
    mdblistConnected: Boolean = false,
): Boolean = when (brand) {
    TrackingBrand.NUVIO,
    TrackingBrand.TMDB,
    TrackingBrand.ANILIST,
    TrackingBrand.MY_ANIME_LIST,
    -> true
    TrackingBrand.TRAKT -> traktConnected
    TrackingBrand.SIMKL -> simklConnected
    TrackingBrand.MDBLIST -> mdblistConnected
}

internal fun TraktConnectionMode.toTrackingConnectionCardMode(): TrackingConnectionCardMode = when (this) {
    TraktConnectionMode.DISCONNECTED -> TrackingConnectionCardMode.DISCONNECTED
    TraktConnectionMode.AWAITING_APPROVAL -> TrackingConnectionCardMode.AWAITING_APPROVAL
    TraktConnectionMode.CONNECTED -> TrackingConnectionCardMode.CONNECTED
}

internal fun SimklConnectionMode.toTrackingConnectionCardMode(): TrackingConnectionCardMode = when (this) {
    SimklConnectionMode.DISCONNECTED -> TrackingConnectionCardMode.DISCONNECTED
    SimklConnectionMode.AWAITING_APPROVAL -> TrackingConnectionCardMode.AWAITING_APPROVAL
    SimklConnectionMode.CONNECTED -> TrackingConnectionCardMode.CONNECTED
}

@Composable
internal fun TrackingProviderCards(
    isTablet: Boolean,
    traktUiState: TraktAuthUiState,
    simklUiState: SimklAuthUiState,
) {
    val syncState by remember {
        SimklSyncRepository.ensureLoaded()
        SimklSyncRepository.state
    }.collectAsStateWithLifecycle()
    val traktSyncState by remember {
        TraktSyncRepository.ensureLoaded()
        TraktSyncRepository.state
    }.collectAsStateWithLifecycle()
    val aniListUiState by remember {
        AniListTrackingRepository.ensureLoaded()
        AniListTrackingRepository.uiState
    }.collectAsStateWithLifecycle()
    val malUiState by remember {
        MyAnimeListTrackingRepository.ensureLoaded()
        MyAnimeListTrackingRepository.uiState
    }.collectAsStateWithLifecycle()
    val animeSettings by remember {
        AnimeTrackingSettingsRepository.ensureLoaded()
        AnimeTrackingSettingsRepository.state
    }.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var showSyncInfo by rememberSaveable { mutableStateOf(false) }
    val onSimklSyncRequested: () -> Unit = {
        scope.launch {
            WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                profileId = ProfileRepository.activeProfileId,
                providerId = TrackingProviderId.SIMKL,
                refreshProvider = {
                    SimklSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
                },
            )
        }
    }

    val onTraktSyncRequested: () -> Unit = {
        scope.launch {
            WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                profileId = ProfileRepository.activeProfileId,
                providerId = TrackingProviderId.TRAKT,
                refreshProvider = {
                    TraktSyncRepository.refresh(TrackingRefreshIntent.USER_INITIATED)
                    TraktSyncRepository.state.value.let { it.hasLoaded && it.errorMessage == null }
                },
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 12.dp),
    ) {
        TraktProviderCard(
            uiState = traktUiState,
            isSyncing = traktSyncState.isLoading,
            syncErrorMessage = traktSyncState.errorMessage,
            onSyncRequested = onTraktSyncRequested,
            modifier = Modifier.fillMaxWidth(),
        )
        SimklProviderCard(
            uiState = simklUiState,
            isSyncing = syncState.isLoading,
            syncErrorMessage = syncState.errorMessage,
            onSyncRequested = onSimklSyncRequested,
            onInfoRequested = { showSyncInfo = true },
            modifier = Modifier.fillMaxWidth(),
        )
        MdbListProviderCard(Modifier.fillMaxWidth())
        // AniList card hidden for now (Ali, 2026-12-23: «عوفه خل يولي هسه
        // وخل نخفي الخيار مالته من الاعدادات مستقبلا نحلها وترجع عود»).
        // Linking still fails with invalid_client; code, keys and the card
        // composable stay intact so restoring it is uncommenting this block.
        // AnimeTrackingProviderCard(
        //     brand = TrackingBrand.ANILIST,
        //     uiState = aniListUiState,
        //     preferences = animeSettings.aniList,
        //     modifier = Modifier.fillMaxWidth(),
        // )
        AnimeTrackingProviderCard(
            brand = TrackingBrand.MY_ANIME_LIST,
            uiState = malUiState,
            preferences = animeSettings.myAnimeList,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (showSyncInfo) {
        SimklSyncInfoDialog(onDismiss = { showSyncInfo = false })
    }
}

@Composable
private fun AnimeTrackingProviderCard(
    brand: TrackingBrand,
    uiState: AnimeTrackingAuthUiState,
    preferences: AnimeTrackingProviderPreferences,
    modifier: Modifier,
) {
    val provider = if (brand == TrackingBrand.ANILIST) {
        AnimeTrackingProvider.ANILIST
    } else {
        AnimeTrackingProvider.MY_ANIME_LIST
    }
    val repository = if (provider == AnimeTrackingProvider.ANILIST) {
        AniListTrackingRepository
    } else {
        MyAnimeListTrackingRepository
    }
    TrackingProviderCard(
        brand = brand,
        mode = if (uiState.connected) {
            TrackingConnectionCardMode.CONNECTED
        } else {
            TrackingConnectionCardMode.DISCONNECTED
        },
        credentialsConfigured = uiState.credentialsConfigured,
        isLoading = uiState.isLoading,
        connectedLabel = stringResource(
            Res.string.settings_anime_connected_as,
            brand.displayName,
            uiState.username ?: brand.displayName,
        ),
        connectedDescription = stringResource(Res.string.settings_anime_connected_description),
        signInDescription = stringResource(Res.string.settings_anime_sign_in_description),
        finishSignInLabel = stringResource(Res.string.settings_anime_finish_sign_in),
        approvalDescription = stringResource(Res.string.settings_anime_approval_description),
        connectLabel = stringResource(Res.string.settings_anime_connect, brand.displayName),
        openLoginLabel = stringResource(Res.string.settings_anime_open_login),
        disconnectLabel = stringResource(Res.string.settings_anime_disconnect),
        missingCredentialsMessage = stringResource(
            Res.string.settings_anime_missing_client_id,
            brand.displayName,
        ),
        errorMessage = uiState.errorMessage,
        websiteLabel = stringResource(Res.string.settings_anime_visit, brand.displayName),
        websiteUrl = if (brand == TrackingBrand.ANILIST) {
            "https://anilist.co"
        } else {
            "https://myanimelist.net"
        },
        onConnectRequested = { repository.onConnectRequested() },
        onResumeAuthorization = { repository.onConnectRequested() },
        onCancelAuthorization = {},
        onDisconnect = { repository.onDisconnectRequested() },
        connectedContent = {
            AnimeTrackingPreferences(
                preferences = preferences,
                onAutomaticScrobbleChanged = {
                    AnimeTrackingSettingsRepository.setAutomaticScrobble(provider, it)
                },
                onExplicitWatchedSyncChanged = {
                    AnimeTrackingSettingsRepository.setExplicitWatchedSync(provider, it)
                },
            )
        },
        modifier = modifier,
    )
    if (!uiState.connected && !uiState.isLoading) AnimeClientRegistrationSettings(repository)
}

@Composable
private fun AnimeTrackingPreferences(
    preferences: AnimeTrackingProviderPreferences,
    onAutomaticScrobbleChanged: (Boolean) -> Unit,
    onExplicitWatchedSyncChanged: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimeTrackingPreferenceRow(
            label = stringResource(Res.string.settings_anime_automatic_scrobble),
            checked = preferences.automaticScrobble,
            onCheckedChange = onAutomaticScrobbleChanged,
        )
        AnimeTrackingPreferenceRow(
            label = stringResource(Res.string.settings_anime_explicit_watched_sync),
            checked = preferences.explicitWatchedSync,
            onCheckedChange = onExplicitWatchedSyncChanged,
        )
    }
}

@Composable
private fun AnimeTrackingPreferenceRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(NuvioTokens.Radius.md))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.9f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun TraktProviderCard(
    uiState: TraktAuthUiState,
    isSyncing: Boolean,
    syncErrorMessage: String?,
    onSyncRequested: () -> Unit,
    modifier: Modifier,
) {
    TrackingProviderCard(
        brand = TrackingBrand.TRAKT,
        mode = uiState.mode.toTrackingConnectionCardMode(),
        credentialsConfigured = uiState.credentialsConfigured,
        isLoading = uiState.isLoading,
        connectedLabel = stringResource(
            Res.string.settings_trakt_connected_as,
            uiState.username ?: stringResource(Res.string.settings_trakt_default_user),
        ),
        connectedDescription = stringResource(Res.string.settings_trakt_save_actions_description),
        signInDescription = stringResource(Res.string.settings_trakt_sign_in_description),
        finishSignInLabel = stringResource(Res.string.settings_trakt_finish_sign_in),
        approvalDescription = "أدخل رمز التفعيل في موقع Trakt. يتم إكمال الربط تلقائياً؛ لا تحتاج الرجوع عبر رابط خاص.",
        connectLabel = stringResource(Res.string.settings_trakt_connect),
        openLoginLabel = stringResource(Res.string.settings_trakt_open_login),
        disconnectLabel = stringResource(Res.string.settings_trakt_disconnect),
        missingCredentialsMessage = stringResource(Res.string.settings_trakt_missing_credentials),
        syncLabel = stringResource(Res.string.settings_trakt_sync_now),
        isSyncing = isSyncing,
        statusMessage = uiState.statusMessage.takeUnless {
            uiState.mode == TraktConnectionMode.CONNECTED
        },
        errorMessage = uiState.errorMessage ?: syncErrorMessage,
        onConnectRequested = { TraktAuthRepository.onConnectRequested() },
        onResumeAuthorization = {
            TraktAuthRepository.pendingAuthorizationUrl()
                ?: TraktAuthRepository.onConnectRequested()
        },
        authorizationCode = TraktAuthRepository.pendingActivationCode(),
        onCancelAuthorization = { TraktAuthRepository.onCancelAuthorization() },
        onSyncRequested = onSyncRequested,
        onDisconnect = { TraktAuthRepository.onDisconnectRequested() },
        modifier = modifier,
        footerContent = { TraktCustomClientIdSection(uiState) },
    )
}

/**
 * Optional own Trakt Client ID (Ali-approved design, mockup2 mobile panel):
 * under the connect button inside the Trakt card. Blank = built-in ID;
 * saved value is device-local and used for linking and sync; changing it
 * asks for re-linking. Same composable on Android and iPhone (commonMain).
 */
@Composable
private fun TraktCustomClientIdSection(uiState: TraktAuthUiState) {
    val uriHandler = LocalUriHandler.current
    var clientId by rememberSaveable { mutableStateOf(uiState.customClientId) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(uiState.customClientId) {
        clientId = uiState.customClientId
    }
    HorizontalDivider(color = Color.White.copy(alpha = 0.18f))
    Text(
        text = "استخدم Client ID خاص بيك (اختياري)",
        style = MaterialTheme.typography.titleSmall,
        color = Color.White,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "إذا ما كدرت تربط بالافتراضي، الصق الـID الخاص بيك من موقع مطوّري Trakt. " +
            "ينحفظ بجهازك بس، وإذا تركته فارغ يشتغل الافتراضي.",
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.76f),
    )
    SettingsSecretTextField(
        value = clientId,
        onValueChange = {
            clientId = it
            message = null
        },
        label = "الصق Client ID هنا…",
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(
            onClick = { message = TraktAuthRepository.saveCustomClientId(clientId) },
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White.copy(alpha = 0.16f),
                contentColor = Color.White,
            ),
        ) {
            Text("حفظ")
        }
        Text(
            text = "اصنع Client ID خاص بيك ↗",
            style = MaterialTheme.typography.bodyMedium.copy(
                textDecoration = TextDecoration.Underline,
            ),
            color = Color(0xFF6CB2F5),
            modifier = Modifier.clickable {
                runCatching { uriHandler.openUri("https://trakt.tv/oauth/applications") }
            },
        )
    }
    if (uiState.customClientId.isNotBlank()) {
        Text(
            text = "مسح والرجوع للافتراضي",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFF28B82),
            modifier = Modifier.clickable {
                clientId = ""
                message = TraktAuthRepository.saveCustomClientId("")
            },
        )
    }
    message?.let {
        TrackingBrandMessage(text = it, isError = false)
    }
}

@Composable
private fun SimklProviderCard(
    uiState: SimklAuthUiState,
    isSyncing: Boolean,
    syncErrorMessage: String?,
    onSyncRequested: () -> Unit,
    onInfoRequested: () -> Unit,
    modifier: Modifier,
) {
    TrackingProviderCard(
        brand = TrackingBrand.SIMKL,
        mode = uiState.mode.toTrackingConnectionCardMode(),
        credentialsConfigured = uiState.credentialsConfigured,
        isLoading = uiState.isLoading,
        connectedLabel = stringResource(
            Res.string.settings_simkl_connected_as,
            uiState.username ?: stringResource(Res.string.settings_simkl_default_user),
        ),
        connectedDescription = stringResource(Res.string.settings_simkl_connected_description),
        signInDescription = stringResource(Res.string.settings_simkl_sign_in_description),
        finishSignInLabel = stringResource(Res.string.settings_simkl_finish_sign_in),
        approvalDescription = uiState.pinCode?.let { stringResource(Res.string.simkl_pin_instruction, it) }
            ?: stringResource(Res.string.settings_tracking_approval_redirect),
        connectLabel = stringResource(Res.string.settings_simkl_connect),
        openLoginLabel = stringResource(Res.string.settings_simkl_open_login),
        disconnectLabel = stringResource(Res.string.settings_simkl_disconnect),
        syncLabel = stringResource(Res.string.settings_simkl_sync_now),
        infoLabel = stringResource(Res.string.settings_simkl_sync_info_action),
        isSyncing = isSyncing,
        missingCredentialsMessage = stringResource(Res.string.settings_simkl_missing_credentials),
        errorMessage = simklErrorMessage(uiState.error) ?: syncErrorMessage,
        websiteLabel = stringResource(Res.string.settings_simkl_visit),
        websiteUrl = SIMKL_WEBSITE_URL,
        onConnectRequested = { SimklAuthRepository.onConnectRequested() },
        onResumeAuthorization = {
            SimklAuthRepository.pendingAuthorizationUrl()
                ?: SimklAuthRepository.onConnectRequested()
        },
        authorizationCode = uiState.pinCode,
        onCancelAuthorization = { SimklAuthRepository.onCancelAuthorization() },
        onSyncRequested = onSyncRequested,
        onInfoRequested = onInfoRequested,
        onDisconnect = { SimklAuthRepository.onDisconnectRequested() },
        modifier = modifier,
    )
    if (uiState.credentialsConfigured && !uiState.isLoading && uiState.mode == SimklConnectionMode.DISCONNECTED) {
        TextButton(onClick = SimklAuthRepository::startPinAuthorization) {
            Text(stringResource(Res.string.simkl_pin_connect))
        }
    }
}

@Composable
internal fun TrackingProviderCard(
    brand: TrackingBrand,
    mode: TrackingConnectionCardMode,
    credentialsConfigured: Boolean,
    isLoading: Boolean,
    connectedLabel: String,
    connectedDescription: String,
    signInDescription: String,
    finishSignInLabel: String,
    approvalDescription: String,
    connectLabel: String,
    openLoginLabel: String,
    disconnectLabel: String,
    missingCredentialsMessage: String,
    modifier: Modifier = Modifier,
    syncLabel: String? = null,
    infoLabel: String? = null,
    isSyncing: Boolean = false,
    authorizationCode: String? = null,
    statusMessage: String? = null,
    errorMessage: String? = null,
    websiteLabel: String? = null,
    websiteUrl: String? = null,
    onConnectRequested: suspend () -> String?,
    onResumeAuthorization: suspend () -> String?,
    onCancelAuthorization: () -> Unit,
    onSyncRequested: (() -> Unit)? = null,
    onInfoRequested: (() -> Unit)? = null,
    onDisconnect: () -> Unit,
    activationCode: (() -> String?)? = null,
    connectedContent: (@Composable () -> Unit)? = null,
    footerContent: (@Composable () -> Unit)? = null,
) {
    val tokens = MaterialTheme.nuvio
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current
    val codeCopiedMessage = stringResource(Res.string.tracking_code_copied)
    // Device-code flows: copy automatically as soon as the code appears.
    LaunchedEffect(authorizationCode) {
        authorizationCode?.takeIf(String::isNotBlank)?.let { code ->
            clipboardManager.setText(AnnotatedString(code))
            NuvioToastController.show(codeCopiedMessage)
        }
    }
    val actionScope = rememberCoroutineScope()
    val failedOpenBrowserMessage = stringResource(Res.string.settings_trakt_failed_open_browser)
    var browserError by rememberSaveable { mutableStateOf(false) }
    var showDisconnectDialog by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable(brand, ProfileRepository.activeProfileId) { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(tokens.motion.normalMillis, easing = tokens.motion.standard),
        label = "trackingCardChevron",
    )
    val toggleLabel = stringResource(if (expanded) Res.string.action_collapse else Res.string.action_expand)
    val headerError = errorMessage?.takeIf(String::isNotBlank)
        ?: failedOpenBrowserMessage.takeIf { browserError }
    val connectionLabel = when (mode) {
        TrackingConnectionCardMode.CONNECTED -> connectedLabel
        TrackingConnectionCardMode.AWAITING_APPROVAL -> finishSignInLabel
        TrackingConnectionCardMode.DISCONNECTED -> stringResource(Res.string.settings_tracking_not_connected)
    }

    fun openUrl(url: String?) {
        if (url.isNullOrBlank()) return
        browserError = false
        runCatching { uriHandler.openUri(url) }
            .onFailure { browserError = true }
    }

    Box(
        modifier = modifier
            .clip(tokens.shapes.card)
            .background(brand.cardBrush(), tokens.shapes.card)
            .border(
                width = tokens.borders.hairline,
                color = Color.White.copy(alpha = 0.2f),
                shape = tokens.shapes.card,
            ),
    ) {
        Box(modifier = Modifier.matchParentSize()) {
            TrackingBrandGlyph(
                brand = brand,
                contentDescription = null,
                modifier = if (brand == TrackingBrand.ANILIST || brand == TrackingBrand.MY_ANIME_LIST) {
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 12.dp, y = 46.dp)
                        .size(196.dp)
                        .alpha(0.1f)
                } else {
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                        .size(150.dp)
                        .alpha(0.08f)
                },
            )
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = toggleLabel,
                        onClick = { expanded = !expanded },
                    )
                    .padding(20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(modifier = Modifier.height(38.dp), contentAlignment = Alignment.CenterStart) {
                        TrackingBrandWordmark(
                            brand = brand,
                            contentDescription = brand.displayName,
                        )
                    }
                    Text(
                        text = headerError ?: connectionLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (headerError != null) TrackingErrorColor else Color.White.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isLoading || isSyncing) {
                    NuvioLoadingIndicator(color = Color.White, modifier = Modifier.size(18.dp))
                }
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.84f),
                    modifier = Modifier.size(24.dp).rotate(chevronRotation),
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(
                    animationSpec = tween(tokens.motion.normalMillis, easing = tokens.motion.standard),
                    expandFrom = Alignment.Top,
                ) + fadeIn(tween(tokens.motion.fastMillis)),
                exit = shrinkVertically(
                    animationSpec = tween(tokens.motion.normalMillis, easing = tokens.motion.standard),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(tween(tokens.motion.fastMillis)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (mode) {
                        TrackingConnectionCardMode.CONNECTED -> {
                            Text(
                                text = connectedDescription,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.76f),
                            )
                            connectedContent?.invoke()
                            if (syncLabel != null && onSyncRequested != null) {
                                TrackingBrandPrimaryButton(
                                    label = syncLabel,
                                    loading = isSyncing,
                                    enabled = !isLoading && !isSyncing,
                                    onClick = onSyncRequested,
                                    showSyncIcon = true,
                                )
                            }
                        }

                        TrackingConnectionCardMode.AWAITING_APPROVAL -> {
                            Text(
                                text = finishSignInLabel,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = approvalDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.78f),
                            )
                            authorizationCode?.let { code ->
                                Text(
                                    code,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = Color.White,
                                    modifier = Modifier.clickable {
                                        clipboardManager.setText(AnnotatedString(code))
                                        NuvioToastController.show(codeCopiedMessage)
                                    },
                                )
                                Text(
                                    text = stringResource(Res.string.tracking_code_tap_to_copy),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.66f),
                                )
                            }
                            TrackingBrandPrimaryButton(
                                label = openLoginLabel,
                                loading = isLoading,
                                enabled = !isLoading,
                                onClick = { actionScope.launch { openUrl(onResumeAuthorization()) } },
                            )
                            OutlinedButton(
                                onClick = onCancelAuthorization,
                                enabled = !isLoading,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.44f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = Color.White,
                                    disabledContentColor = Color.White.copy(alpha = 0.45f),
                                ),
                            ) {
                                Text(stringResource(Res.string.action_cancel))
                            }
                        }

                        TrackingConnectionCardMode.DISCONNECTED -> {
                            Text(
                                text = signInDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.82f),
                            )
                            TrackingBrandPrimaryButton(
                                label = connectLabel,
                                loading = isLoading,
                                enabled = credentialsConfigured && !isLoading,
                                onClick = { actionScope.launch { openUrl(onConnectRequested()) } },
                            )
                            if (!credentialsConfigured) {
                                TrackingBrandMessage(
                                    text = missingCredentialsMessage,
                                    isError = true,
                                )
                            }
                        }
                    }

                    footerContent?.invoke()

                    statusMessage?.takeIf(String::isNotBlank)?.let { message ->
                        TrackingBrandMessage(text = message, isError = false)
                    }
                    errorMessage?.takeIf(String::isNotBlank)?.let { message ->
                        TrackingBrandMessage(text = message, isError = true)
                    }
                    if (browserError) {
                        TrackingBrandMessage(text = failedOpenBrowserMessage, isError = true)
                    }

                    val hasWebsiteAction = !websiteLabel.isNullOrBlank() && !websiteUrl.isNullOrBlank()
                    val hasDisconnectAction = mode == TrackingConnectionCardMode.CONNECTED
                    val hasInfoAction = mode == TrackingConnectionCardMode.CONNECTED &&
                        infoLabel != null && onInfoRequested != null
                    val footerActionCount = listOf(
                        hasWebsiteAction,
                        hasDisconnectAction,
                        hasInfoAction,
                    ).count { it }
                    if (footerActionCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasWebsiteAction) {
                                TextButton(
                                    onClick = { openUrl(websiteUrl) },
                                    modifier = if (footerActionCount > 1) Modifier.weight(0.95f) else Modifier,
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                                ) {
                                    Text(
                                        text = websiteLabel.orEmpty(),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (hasDisconnectAction) {
                                TextButton(
                                    onClick = { showDisconnectDialog = true },
                                    modifier = if (footerActionCount > 1) Modifier.weight(1.05f) else Modifier,
                                    enabled = !isLoading && !isSyncing,
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                                    colors = ButtonDefaults.textButtonColors(
                                        contentColor = Color.White.copy(alpha = 0.84f),
                                        disabledContentColor = Color.White.copy(alpha = 0.38f),
                                    ),
                                ) {
                                    Text(
                                        text = disconnectLabel,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (hasInfoAction) {
                                TextButton(
                                    onClick = { onInfoRequested?.invoke() },
                                    modifier = if (footerActionCount > 1) Modifier.weight(1.55f) else Modifier,
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                                ) {
                                    Text(
                                        text = infoLabel.orEmpty(),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDisconnectDialog) {
        TrackingDisconnectDialog(
            brand = brand,
            onConfirm = {
                showDisconnectDialog = false
                onDisconnect()
            },
            onDismiss = { showDisconnectDialog = false },
        )
    }
}

@Composable
private fun TrackingBrandPrimaryButton(
    label: String,
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    showSyncIcon: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = Color(0xFF171717),
            disabledContainerColor = Color.White.copy(alpha = 0.34f),
            disabledContentColor = Color.White.copy(alpha = 0.7f),
        ),
    ) {
        when {
            loading -> NuvioLoadingIndicator(
                color = Color(0xFF171717),
                modifier = Modifier.size(18.dp),
            )
            showSyncIcon -> Icon(
                imageVector = Icons.Rounded.Sync,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
        if (loading || showSyncIcon) {
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(label)
    }
}

@Composable
private fun TrackingBrandMessage(
    text: String,
    isError: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (isError) TrackingErrorColor.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.1f),
        shape = RoundedCornerShape(NuvioTokens.Radius.md),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) TrackingErrorColor else Color.White.copy(alpha = 0.82f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackingDisconnectDialog(
    brand: TrackingBrand,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    DialogSurface(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_tracking_disconnect_title, brand.displayName),
    ) {
        Text(
            text = when (brand) {
                TrackingBrand.TRAKT ->
                    stringResource(Res.string.settings_trakt_disconnect_description)
                TrackingBrand.SIMKL ->
                    stringResource(Res.string.settings_simkl_disconnect_description)
                TrackingBrand.MDBLIST -> stringResource(Res.string.settings_mdblist_disconnect_description)
                TrackingBrand.NUVIO,
                TrackingBrand.TMDB,
                TrackingBrand.ANILIST,
                TrackingBrand.MY_ANIME_LIST,
                -> stringResource(
                    Res.string.settings_tracking_disconnect_description,
                    brand.displayName,
                )
            },
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.colors.textMuted,
        )
        DialogButtons {
            DialogButton(
                text = stringResource(Res.string.action_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(Res.string.settings_trakt_disconnect),
                onClick = onConfirm,
                style = DialogButtonStyle.Destructive,
            )
        }
    }
}

@Composable
internal fun TrackingBrandGlyph(
    brand: TrackingBrand,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    when (brand) {
        TrackingBrand.TRAKT -> Image(
            painter = traktBrandPainter(TraktBrandAsset.Glyph),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
        TrackingBrand.SIMKL -> Image(
            painter = simklBrandPainter(SimklBrandAsset.Glyph),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
        TrackingBrand.MDBLIST -> Image(
            painter = integrationLogoPainter(IntegrationLogo.MdbList),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
        TrackingBrand.TMDB -> Image(
            painter = integrationLogoPainter(IntegrationLogo.Tmdb),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
        TrackingBrand.ANILIST,
        TrackingBrand.MY_ANIME_LIST,
        -> Image(
            painter = painterResource(
                if (brand == TrackingBrand.ANILIST) Res.drawable.logo_anilist else Res.drawable.logo_mal
            ),
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
        TrackingBrand.NUVIO -> Icon(
            imageVector = Icons.Rounded.Sync,
            contentDescription = contentDescription,
            modifier = modifier,
            tint = MaterialTheme.nuvio.colors.accent,
        )
    }
}

@Composable
private fun TrackingBrandWordmark(
    brand: TrackingBrand,
    contentDescription: String,
) {
    if (brand == TrackingBrand.ANILIST || brand == TrackingBrand.MY_ANIME_LIST) {
        Text(
            text = brand.displayName,
            color = Color.White,
            fontWeight = FontWeight.Black,
            style = MaterialTheme.typography.headlineMedium,
        )
        return
    }
    val painter: Painter = when (brand) {
        TrackingBrand.TRAKT -> traktBrandPainter(TraktBrandAsset.Wordmark)
        TrackingBrand.SIMKL -> simklBrandPainter(SimklBrandAsset.Wordmark)
        TrackingBrand.MDBLIST -> integrationLogoPainter(IntegrationLogo.MdbList)
        TrackingBrand.NUVIO,
        TrackingBrand.TMDB,
        TrackingBrand.ANILIST,
        TrackingBrand.MY_ANIME_LIST,
        -> return
    }
    if (brand == TrackingBrand.MDBLIST) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painter, contentDescription = null, modifier = Modifier.size(32.dp))
            Text(contentDescription, style = MaterialTheme.typography.titleLarge, color = Color.White, fontWeight = FontWeight.Bold)
        }
        return
    }
    Image(
        painter = painter,
        contentDescription = contentDescription,
        modifier = when (brand) {
            TrackingBrand.TRAKT -> Modifier
                .width(86.dp)
                .height(38.dp)
            TrackingBrand.SIMKL -> Modifier
                .width(124.dp)
                .height(30.dp)
            TrackingBrand.MDBLIST -> Modifier.width(130.dp).height(32.dp)
            TrackingBrand.NUVIO,
            TrackingBrand.TMDB,
            TrackingBrand.ANILIST,
            TrackingBrand.MY_ANIME_LIST,
            -> Modifier
        },
        contentScale = ContentScale.Fit,
        alignment = Alignment.CenterStart,
    )
}

private fun TrackingBrand.cardBrush(): Brush = when (this) {
    TrackingBrand.TRAKT -> Brush.linearGradient(
        colors = listOf(Color(0xFF7D279B), Color(0xFFD61F56), Color(0xFFF22125)),
    )
    TrackingBrand.MDBLIST -> Brush.linearGradient(
        colors = listOf(Color(0xFF173D69), Color(0xFF225C97), Color(0xFF16385D)),
    )
    TrackingBrand.SIMKL -> Brush.linearGradient(
        colors = listOf(Color(0xFF050505), Color(0xFF292929), Color(0xFF111111)),
    )
    TrackingBrand.ANILIST -> Brush.linearGradient(
        colors = listOf(Color(0xFF111827), Color(0xFF1667A8), Color(0xFF02A9FF)),
    )
    TrackingBrand.MY_ANIME_LIST -> Brush.linearGradient(
        colors = listOf(Color(0xFF182238), Color(0xFF2E51A2), Color(0xFF4B73D1)),
    )
    TrackingBrand.NUVIO,
    TrackingBrand.TMDB,
    -> Brush.linearGradient(colors = listOf(Color(0xFF242424), Color(0xFF111111)))
}

@Composable
private fun simklErrorMessage(error: SimklAuthError?): String? = when (error) {
    null, SimklAuthError.MISSING_CLIENT_ID -> null
    SimklAuthError.INVALID_CALLBACK,
    SimklAuthError.INVALID_CALLBACK_STATE,
    -> stringResource(Res.string.settings_simkl_invalid_callback)
    SimklAuthError.AUTHORIZATION_EXPIRED ->
        stringResource(Res.string.settings_simkl_authorization_expired)
    SimklAuthError.TOKEN_EXCHANGE_FAILED,
    SimklAuthError.INVALID_TOKEN_RESPONSE,
    -> stringResource(Res.string.settings_simkl_sign_in_failed)
    SimklAuthError.AUTHORIZATION_REVOKED ->
        stringResource(Res.string.settings_simkl_authorization_revoked)
}

private val TrackingErrorColor = Color(0xFFFFDAD6)
private const val SIMKL_WEBSITE_URL = "https://simkl.com"
