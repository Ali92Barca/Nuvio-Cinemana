package com.nuvio.app

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import android.content.res.Configuration
import com.nuvio.app.features.audiosync.AudioSyncFallback
import com.nuvio.app.features.autosync.AutoSyncPreferencesAndroid
import android.os.Bundle
import androidx.activity.compose.setContent

import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.nuvio.app.features.settings.isRtlLanguageTag
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.nuvio.app.core.auth.AuthStorage
import com.nuvio.app.core.network.ServerConfigurationStorage
import com.nuvio.app.core.diagnostics.SentryInitializer
import com.nuvio.app.core.deeplink.handleAppUrl
import com.nuvio.app.core.storage.PlatformLocalAccountDataCleaner
import com.nuvio.app.core.sync.SyncClientIdentityStorage
import com.nuvio.app.core.ui.AppSystemUiController
import com.nuvio.app.features.ai.AiAssistantSettingsStorage
import com.nuvio.app.features.addons.AddonHttpClientProvider
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.collection.CollectionMobileSettingsStorage
import com.nuvio.app.features.collection.CollectionStorage
import com.nuvio.app.features.debrid.DebridSettingsStorage
import com.nuvio.app.features.downloads.DownloadsExternalFolderPlatform
import com.nuvio.app.features.downloads.DownloadsLiveStatusPlatform
import com.nuvio.app.features.downloads.PendingDownloadSourceSearchPlatform
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsStorage
import com.nuvio.app.features.library.LibraryDisplaySettingsStorage
import com.nuvio.app.features.membership.MemberAssetStorage
import com.nuvio.app.features.calendar.CalendarStorage
import com.nuvio.app.features.library.LibraryStorage
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.details.FavoritePeopleStorage
import com.nuvio.app.features.details.MetaScreenSettingsStorage
import com.nuvio.app.features.home.HomeCatalogSettingsStorage
import com.nuvio.app.features.mdblist.MdbListSettingsStorage
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsStorage
import com.nuvio.app.features.player.PlayerSettingsStorage
import com.nuvio.app.features.player.PlayerTrackPreferenceStorage
import com.nuvio.app.features.player.ExternalPlayerPlatform
import com.nuvio.app.features.player.SubtitleFileCache
import com.nuvio.app.features.player.PlayerPictureInPictureManager
import com.nuvio.app.features.player.PipRemoteActionReceiver
import com.nuvio.app.features.p2p.P2pSettingsStorage
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.plugins.PluginStorage
import com.nuvio.app.features.profiles.AvatarStorage
import com.nuvio.app.features.profiles.ProfilePinCacheStorage
import com.nuvio.app.features.profiles.ProfileStorage
import com.nuvio.app.features.details.SeasonViewModeStorage
import com.nuvio.app.features.search.DiscoverSelectionStorage
import com.nuvio.app.features.search.SearchHistoryStorage
import com.nuvio.app.features.settings.SentrySettingsStorage
import com.nuvio.app.features.settings.AppIconOption
import com.nuvio.app.features.settings.AppIconPlatform
import com.nuvio.app.features.settings.ThemeSettingsStorage
import com.nuvio.app.features.settings.NuvioEnhancedBackupFileBridge
import com.nuvio.app.features.settings.NuvioEnhancedSettingsRepository
import com.nuvio.app.features.settings.NuvioEnhancedSettingsStorage
import com.nuvio.app.features.trakt.TraktAuthStorage
import com.nuvio.app.features.trakt.TraktCommentsStorage
import com.nuvio.app.features.trakt.TraktLibraryStorage
import com.nuvio.app.features.trakt.TraktSyncStorage
import com.nuvio.app.features.trakt.TraktSettingsStorage
import com.nuvio.app.features.mdblist.PlatformMdbListAuthPersistence
import com.nuvio.app.features.mdblist.PlatformMdbListSyncStorage
import com.nuvio.app.features.servers.ServerStorage
import com.nuvio.app.features.simkl.SimklAuthStorage
import com.nuvio.app.features.simkl.SimklSyncStorage
import com.nuvio.app.features.tmdb.TmdbSettingsStorage
import com.nuvio.app.features.updater.AndroidAppUpdaterPlatform
import com.nuvio.app.core.ui.CardDepthStyleStorage
import com.nuvio.app.core.ui.PosterCardStyleStorage
import com.nuvio.app.core.poster.CustomPosterUrlStorage
import com.nuvio.app.features.usenet.UsenetPlatform
import com.nuvio.app.features.watched.WatchedStorage
import com.nuvio.app.features.streams.StreamLinkCacheStorage
import com.nuvio.app.features.streams.StreamBadgeSettingsStorage
import com.nuvio.app.features.streams.BingeGroupCacheStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentStorage
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesStorage
import com.nuvio.app.features.watchprogress.ResumePromptStorage
import com.nuvio.app.features.watchprogress.WatchProgressStorage

open class MainActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeSettingsStorage.wrapContextWithSelectedLanguage(newBase))
    }

    private var pipRemoteActionReceiver: PipRemoteActionReceiver? = null

    // Bumped on every handled configuration change so Compose re-resolves
    // string resources in the forced app language instead of keeping the
    // device-locale environment cached from before the player.
    private var languageVersion by mutableIntStateOf(0)

    // Orientation before the latest handled configuration change, so the
    // locale recreate guard below fires only when leaving the landscape
    // player, not on any portrait configuration change while returning
    // from another app.
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED

    private fun applyEdgeToEdge() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(scrim = android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(
                scrim = 0xFF020404.toInt(),
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        applyEdgeToEdge()
        ThemeSettingsStorage.initialize(applicationContext)
        NuvioEnhancedBackupFileBridge.bindActivity(this)
        AppIconPlatform.initialize(applicationContext)
        NuvioEnhancedSettingsStorage.initialize(applicationContext)
        FavoritePeopleStorage.initialize(applicationContext)
        NuvioEnhancedSettingsRepository.ensureLoaded()
        SentrySettingsStorage.initialize(applicationContext)
        SentryInitializer.start(application)
        super.onCreate(savedInstanceState)
        lastOrientation = resources.configuration.orientation
        AutoSyncPreferencesAndroid.initialize(applicationContext) // AutoSync hook
        AudioSyncFallback.initialize(applicationContext)
        window.setBackgroundDrawableResource(R.color.nuvio_background)
        pipRemoteActionReceiver = PipRemoteActionReceiver.register(this)
        AiAssistantSettingsStorage.initialize(applicationContext)
        SyncClientIdentityStorage.initialize(applicationContext)
        AddonHttpClientProvider.initialize(applicationContext)
        AddonStorage.initialize(applicationContext)
        AuthStorage.initialize(applicationContext)
        ServerConfigurationStorage.initialize(applicationContext)
        LibraryStorage.initialize(applicationContext)
        LiveTvStorage.initialize(applicationContext)
        WatchedStorage.initialize(applicationContext)
        MetaScreenSettingsStorage.initialize(applicationContext)
        com.nuvio.app.features.shuffle.EpisodeShuffleStorage.initialize(applicationContext)
        HomeCatalogSettingsStorage.initialize(applicationContext)
        PlayerSettingsStorage.initialize(applicationContext)
        PlayerTrackPreferenceStorage.initialize(applicationContext)
        P2pSettingsStorage.initialize(applicationContext)
        P2pStreamingEngine.initialize(applicationContext)
        UsenetPlatform.initialize(applicationContext)
        ExternalPlayerPlatform.initialize(applicationContext)
        SubtitleFileCache.initialize(applicationContext)
        ProfileStorage.initialize(applicationContext)
        AvatarStorage.initialize(applicationContext)
        ProfilePinCacheStorage.initialize(applicationContext)
        MemberAssetStorage.initialize(applicationContext)
        DiscoverSelectionStorage.initialize(applicationContext)
        SearchHistoryStorage.initialize(applicationContext)
        SeasonViewModeStorage.initialize(applicationContext)
        PosterCardStyleStorage.initialize(applicationContext)
        CustomPosterUrlStorage.initialize(applicationContext)
        CardDepthStyleStorage.initialize(applicationContext)
        DebridSettingsStorage.initialize(applicationContext)
        TmdbSettingsStorage.initialize(applicationContext)
        MdbListSettingsStorage.initialize(applicationContext)
        TraktAuthStorage.initialize(applicationContext)
        TraktCommentsStorage.initialize(applicationContext)
        TraktLibraryStorage.initialize(applicationContext)
        TraktSettingsStorage.initialize(applicationContext)
        TraktSyncStorage.initialize(applicationContext)
        PlatformMdbListAuthPersistence.initialize(applicationContext)
        ServerStorage.initialize(applicationContext)
        PlatformMdbListSyncStorage.initialize(applicationContext)
        SimklAuthStorage.initialize(applicationContext)
        SimklSyncStorage.initialize(applicationContext)
        LibraryDisplaySettingsStorage.initialize(applicationContext)
        ContinueWatchingPreferencesStorage.initialize(applicationContext)
        ResumePromptStorage.initialize(applicationContext)
        ContinueWatchingEnrichmentStorage.initialize(applicationContext)
        EpisodeReleaseNotificationsStorage.initialize(applicationContext)
        CalendarStorage.initialize(applicationContext)
        WatchProgressStorage.initialize(applicationContext)
        StreamLinkCacheStorage.initialize(applicationContext)
        StreamBadgeSettingsStorage.initialize(applicationContext)
        BingeGroupCacheStorage.initialize(applicationContext)
        PluginStorage.initialize(applicationContext)
        CollectionMobileSettingsStorage.initialize(applicationContext)
        CollectionStorage.initialize(applicationContext)
        DownloadsStorage.initialize(applicationContext)
        DownloadsExternalFolderPlatform.initialize(applicationContext)
        DownloadsExternalFolderPlatform.bindActivity(this)
        PendingDownloadSourceSearchPlatform.initialize(applicationContext)
        DownloadsPlatformDownloader.initialize(applicationContext)
        DownloadsLiveStatusPlatform.initialize(applicationContext)
        AndroidAppUpdaterPlatform.initialize(applicationContext)
        PlatformLocalAccountDataCleaner.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.initialize(applicationContext)
        EpisodeReleaseNotificationPlatform.bindActivity(this)
        AppSystemUiController.bind(this)
        handleIncomingAppIntent(intent)

        var loadingAnimation = false
        val launchIcon = AppIconOption.fromPlatformName(intent?.component?.className?.substringAfterLast('.'))
        splashScreen.setKeepOnScreenCondition { loadingAnimation }
        splashScreen.setOnExitAnimationListener {
            it.remove()
            applyEdgeToEdge()
        }
        setContent {
            val selectedLanguage = ThemeSettingsStorage.effectiveSelectedLanguageTag()
            val rtl = isRtlLanguageTag(selectedLanguage)
            // Fresh Configuration carrying the forced app language on every
            // handled config change, so Compose string resources re-resolve
            // in Arabic after leaving the player without resetting app state.
            val forcedConfiguration = remember(languageVersion, selectedLanguage) {
                Configuration(resources.configuration).also {
                    ThemeSettingsStorage.applySelectedLanguageToConfiguration(it)
                }
            }
            // Official CMP locale pattern: provide BOTH LocalConfiguration
            // and a LocalContext whose resources carry the forced language.
            // LocalConfiguration alone left CMP string resources resolving
            // through the activity context, which reverted to the device
            // language after the landscape player.
            val baseContext = LocalContext.current
            val localizedContext = remember(languageVersion, selectedLanguage, baseContext) {
                object : ContextWrapper(baseContext) {
                    private val localizedResources: Resources =
                        baseContext.createConfigurationContext(forcedConfiguration).resources

                    override fun getResources(): Resources = localizedResources
                }
            }
            CompositionLocalProvider(
                LocalLaunchAnimationLoading provides { loadingAnimation = it },
                LocalLaunchIcon provides launchIcon,
                LocalConfiguration provides forcedConfiguration,
                LocalContext provides localizedContext,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                // Full remount only when the selected language itself
                // changes, so no cached string environment survives a
                // language switch. Not keyed by languageVersion: that
                // bumps on rotation and would remount the player.
                key(selectedLanguage) {
                    App()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onConfigurationChanged(newConfig: Configuration) {
        // Orientation/screen-size changes are handled here instead of
        // recreating the activity (e.g. leaving the landscape player), and
        // the incoming configuration is built from the device locale, which
        // wipes AppCompat's per-app language. Re-setting the same AppCompat
        // locales is a no-op, so force the stored language into newConfig
        // itself before dispatch and push it into resources, keeping Arabic
        // (and RTL) after exiting the player. The player itself stays
        // physical LTR via its own CompositionLocalProvider.
        // Decisive guard: returning to portrait (leaving the landscape
        // player) with an incoming configuration in the device language
        // while another app language is selected means handled-config
        // forcing has repeatedly failed on device (Compose resources
        // keep the device locale). Recreate once so attachBaseContext
        // wraps the whole activity in the selected language; nav
        // back stack and gate screen are saveable and restore.
        val previousOrientation = lastOrientation
        lastOrientation = newConfig.orientation
        val effectiveTag = ThemeSettingsStorage.effectiveSelectedLanguageTag()
        val incomingLanguage = newConfig.locales.takeIf { !it.isEmpty }
            ?.get(0)?.language
        val effectiveLanguage = effectiveTag
            ?.let { java.util.Locale.forLanguageTag(it).language }
        val localeMismatch = effectiveLanguage != null &&
            incomingLanguage != null &&
            incomingLanguage != effectiveLanguage
        ThemeSettingsStorage.applySelectedLanguageToConfiguration(newConfig)
        resources.updateConfiguration(newConfig, resources.displayMetrics)
        super.onConfigurationChanged(newConfig)
        if (shouldRecreateForLocaleMismatch(
                previousOrientation = previousOrientation,
                newOrientation = newConfig.orientation,
                localeMismatch = localeMismatch,
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
            )
        ) {
            recreate()
            return
        }
        resources.updateConfiguration(newConfig, resources.displayMetrics)
        // Re-provide a forced-language Configuration so Compose string
        // resources re-resolve in the selected language (Arabic must
        // survive leaving the player).
        languageVersion++
    }

    override fun onResume() {
        super.onResume()
        // Re-force on every resume (player exit, PiP, external player):
        // covers paths where no configuration change is dispatched.
        val configuration = Configuration(resources.configuration)
        if (ThemeSettingsStorage.applySelectedLanguageToConfiguration(configuration)) {
            @Suppress("DEPRECATION")
            resources.updateConfiguration(configuration, resources.displayMetrics)
            languageVersion++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAppIntent(intent)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        PlayerPictureInPictureManager.onUserLeaveHint(this)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PlayerPictureInPictureManager.onPictureInPictureModeChanged(this, isInPictureInPictureMode)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        // File-picker results for backup import/export and the external
        // audio M3U import: without this route the picker opens, the user
        // chooses a file, and the result is silently dropped.
        if (NuvioEnhancedBackupFileBridge.handleActivityResult(requestCode, resultCode, data)) {
            return
        }
        if (DownloadsExternalFolderPlatform.handleActivityResult(requestCode, resultCode, data)) {
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        NuvioEnhancedBackupFileBridge.unbindActivity(this)
        DownloadsExternalFolderPlatform.unbindActivity(this)
        EpisodeReleaseNotificationPlatform.unbindActivity(this)
        AppSystemUiController.unbind(this)
        val receiver = pipRemoteActionReceiver
        if (receiver != null) {
            runCatching { unregisterReceiver(receiver) }
            pipRemoteActionReceiver = null
        }
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        if (EpisodeReleaseNotificationPlatform.handlePermissionRequestResult(requestCode, grantResults)) {
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    private fun handleIncomingAppIntent(intent: Intent?) {
        val appUrl = (intent?.dataString ?: intent?.getStringExtra(LinkActivity.EXTRA_LINK))?.trim().orEmpty()
        if (appUrl.isBlank()) return
        handleAppUrl(appUrl)
    }
}

/**
 * The Test 14 Arabic guard, narrowed: recreate only when returning to
 * portrait from landscape (leaving the player) with a device-locale
 * configuration. Portrait-to-portrait handled changes (returning from
 * another app, window resize) must never recreate and reset nav state;
 * the forced-configuration path above already re-applies the language.
 */
internal fun shouldRecreateForLocaleMismatch(
    previousOrientation: Int,
    newOrientation: Int,
    localeMismatch: Boolean,
    isFinishing: Boolean,
    isDestroyed: Boolean,
): Boolean =
    localeMismatch &&
        previousOrientation == Configuration.ORIENTATION_LANDSCAPE &&
        newOrientation == Configuration.ORIENTATION_PORTRAIT &&
        !isFinishing &&
        !isDestroyed
