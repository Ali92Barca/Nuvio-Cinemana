package com.nuvio.app.features.settings

import com.nuvio.app.core.ui.AppTheme
import com.nuvio.app.core.ui.CustomThemeColors
import com.nuvio.app.core.ui.NativeTabBridge
import com.nuvio.app.core.ui.ThemeColors
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.membership.availableAppThemes
import com.nuvio.app.features.membership.resolveAppTheme
import com.nuvio.app.features.membership.resolveCustomThemeColors
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object ThemeSettingsRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _selectedThemePreference = MutableStateFlow<AppTheme?>(null)
    val selectedThemePreference: StateFlow<AppTheme?> = _selectedThemePreference.asStateFlow()
    private val _selectedTheme = MutableStateFlow(AppTheme.WHITE)
    val selectedTheme: StateFlow<AppTheme> = _selectedTheme.asStateFlow()

    private val _customThemePreference = MutableStateFlow(CustomThemeColors.Default)
    val customThemePreference: StateFlow<CustomThemeColors> = _customThemePreference.asStateFlow()
    private val _customThemeColors = MutableStateFlow(CustomThemeColors.solid(CustomThemeColors.Default.second))
    val customThemeColors: StateFlow<CustomThemeColors> = _customThemeColors.asStateFlow()

    private val _amoledEnabled = MutableStateFlow(false)
    val amoledEnabled: StateFlow<Boolean> = _amoledEnabled.asStateFlow()

    private val _liquidGlassNativeTabBarEnabled = MutableStateFlow(false)
    val liquidGlassNativeTabBarEnabled: StateFlow<Boolean> = _liquidGlassNativeTabBarEnabled.asStateFlow()

    private val _selectedAppLanguage = MutableStateFlow(AppLanguage.DEVICE)
    val selectedAppLanguage: StateFlow<AppLanguage> = _selectedAppLanguage.asStateFlow()

    private val _navBarStyle = MutableStateFlow(NavBarStyle.ADAPTIVE)
    val navBarStyle: StateFlow<NavBarStyle> = _navBarStyle.asStateFlow()

    private val _navBarGlowEnabled = MutableStateFlow(true)
    val navBarGlowEnabled: StateFlow<Boolean> = _navBarGlowEnabled.asStateFlow()

    private val _friendsNavEnabled = MutableStateFlow(true)
    val friendsNavEnabled: StateFlow<Boolean> = _friendsNavEnabled.asStateFlow()

    private val _liveNavEnabled = MutableStateFlow(true)
    val liveNavEnabled: StateFlow<Boolean> = _liveNavEnabled.asStateFlow()

    private val _libraryNavEnabled = MutableStateFlow(true)
    val libraryNavEnabled: StateFlow<Boolean> = _libraryNavEnabled.asStateFlow()

    private val _downloadsNavEnabled = MutableStateFlow(true)
    val downloadsNavEnabled: StateFlow<Boolean> = _downloadsNavEnabled.asStateFlow()

    private val _navBarSize = MutableStateFlow(NavBarSize.MEDIUM)
    val navBarSize: StateFlow<NavBarSize> = _navBarSize.asStateFlow()

    private var hasLoaded = false
    private var observesMembership = false

    fun ensureLoaded() {
        observeMembership()
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    fun clearLocalState() {
        hasLoaded = false
        _selectedThemePreference.value = null
        _selectedTheme.value = AppTheme.WHITE
        _customThemePreference.value = CustomThemeColors.Default
        _customThemeColors.value = CustomThemeColors.solid(CustomThemeColors.Default.second)
        _amoledEnabled.value = false
        _liquidGlassNativeTabBarEnabled.value = false
        NativeTabBridge.publishAccentColor(ThemeColors.White.nativeAccentHex)
        NativeTabBridge.publishLiquidGlassEnabled(false)
        _selectedAppLanguage.value = AppLanguage.DEVICE
        _navBarGlowEnabled.value = true
        _friendsNavEnabled.value = true
        _liveNavEnabled.value = true
        _libraryNavEnabled.value = true
        _downloadsNavEnabled.value = true
        _navBarSize.value = NavBarSize.MEDIUM
        _navBarStyle.value = NavBarStyle.ADAPTIVE
    }

    fun applyProfileTheme(profileId: Int) {
        val stored = ThemeSettingsStorage.loadSelectedTheme(profileId)
        _selectedThemePreference.value = AppTheme.entries.firstOrNull { it.name == stored }
        _customThemePreference.value = CustomThemeColors.decode(ThemeSettingsStorage.loadCustomThemeColors(profileId))
        applyEffectiveTheme()
    }

    private fun loadFromDisk() {
        hasLoaded = true
        applyProfileTheme(ProfileRepository.activeProfileId)
        _amoledEnabled.value = ThemeSettingsStorage.loadAmoledEnabled() ?: false
        val liquidGlassEnabled = ThemeSettingsStorage.loadLiquidGlassNativeTabBarEnabled() ?: false
        _liquidGlassNativeTabBarEnabled.value = liquidGlassEnabled
        NativeTabBridge.publishLiquidGlassEnabled(liquidGlassEnabled)
        val storedLanguage = ThemeSettingsStorage.loadSelectedAppLanguage()
        val appLanguage = AppLanguage.fromCode(storedLanguage)
        // Only apply an actual stored/adopted choice. Applying "device"
        // when nothing is stored clears a per-app language set in system
        // settings (Arabic reverted to English after the player).
        if (storedLanguage != null) {
            ThemeSettingsStorage.applySelectedAppLanguage(appLanguage.code)
        }
        _selectedAppLanguage.value = appLanguage
        _navBarGlowEnabled.value = ThemeSettingsStorage.loadNavBarGlowEnabled() ?: true
        _friendsNavEnabled.value = ThemeSettingsStorage.loadFriendsNavEnabled() ?: true
        _liveNavEnabled.value = ThemeSettingsStorage.loadNavTabEnabled("live") ?: true
        _libraryNavEnabled.value = ThemeSettingsStorage.loadNavTabEnabled("library") ?: true
        _downloadsNavEnabled.value = ThemeSettingsStorage.loadNavTabEnabled("downloads") ?: true
        _navBarSize.value = NavBarSize.fromKey(ThemeSettingsStorage.loadNavBarSize())
        _navBarStyle.value = NavBarStyle.fromKey(ThemeSettingsStorage.loadNavBarStyle())
    }

    fun setTheme(theme: AppTheme) {
        ensureLoaded()
        val access = MemberAccessRepository.access.value
        if (theme !in availableAppThemes(access.entitlements)) return
        if (_selectedThemePreference.value == theme) return
        _selectedThemePreference.value = theme
        ThemeSettingsStorage.saveSelectedTheme(theme.name)
        applyEffectiveTheme()
    }

    fun setCustomTheme(colors: CustomThemeColors) {
        ensureLoaded()
        val access = MemberAccessRepository.access.value
        val selectedColors = resolveCustomThemeColors(colors, access.tier)
        ThemeSettingsStorage.saveCustomThemeColors(selectedColors.encode())
        ThemeSettingsStorage.saveSelectedTheme(AppTheme.CUSTOM.name)
        _customThemePreference.value = selectedColors
        _selectedThemePreference.value = AppTheme.CUSTOM
        applyEffectiveTheme()
    }

    fun setAmoled(enabled: Boolean) {
        ensureLoaded()
        if (_amoledEnabled.value == enabled) return
        _amoledEnabled.value = enabled
        ThemeSettingsStorage.saveAmoledEnabled(enabled)
    }

    fun setLiquidGlassNativeTabBar(enabled: Boolean) {
        ensureLoaded()
        if (_liquidGlassNativeTabBarEnabled.value == enabled) return
        _liquidGlassNativeTabBarEnabled.value = enabled
        ThemeSettingsStorage.saveLiquidGlassNativeTabBarEnabled(enabled)
        NativeTabBridge.publishLiquidGlassEnabled(enabled)
    }

    fun setAppLanguage(language: AppLanguage) {
        ensureLoaded()
        if (_selectedAppLanguage.value == language) return
        ThemeSettingsStorage.saveSelectedAppLanguage(language.code)
        ThemeSettingsStorage.applySelectedAppLanguage(language.code)
        _selectedAppLanguage.value = language
    }

    fun setNavBarStyle(style: NavBarStyle) {
        ensureLoaded()
        if (_navBarStyle.value == style) return
        _navBarStyle.value = style
        ThemeSettingsStorage.saveNavBarStyle(style.key)
    }

    fun setNavBarGlowEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_navBarGlowEnabled.value == enabled) return
        _navBarGlowEnabled.value = enabled
        ThemeSettingsStorage.saveNavBarGlowEnabled(enabled)
    }

    fun setFriendsNavEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_friendsNavEnabled.value == enabled) return
        _friendsNavEnabled.value = enabled
        ThemeSettingsStorage.saveFriendsNavEnabled(enabled)
    }

    fun setLiveNavEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_liveNavEnabled.value == enabled) return
        _liveNavEnabled.value = enabled
        ThemeSettingsStorage.saveNavTabEnabled("live", enabled)
    }

    fun setLibraryNavEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_libraryNavEnabled.value == enabled) return
        _libraryNavEnabled.value = enabled
        ThemeSettingsStorage.saveNavTabEnabled("library", enabled)
    }

    fun setDownloadsNavEnabled(enabled: Boolean) {
        ensureLoaded()
        if (_downloadsNavEnabled.value == enabled) return
        _downloadsNavEnabled.value = enabled
        ThemeSettingsStorage.saveNavTabEnabled("downloads", enabled)
    }

    fun setNavBarSize(size: NavBarSize) {
        ensureLoaded()
        if (_navBarSize.value == size) return
        _navBarSize.value = size
        ThemeSettingsStorage.saveNavBarSize(size.key)
    }

    private fun observeMembership() {
        if (observesMembership) return
        observesMembership = true
        MemberAccessRepository.ensureStarted()
        scope.launch {
            MemberAccessRepository.access.collect {
                if (hasLoaded) applyEffectiveTheme()
            }
        }
    }

    private fun applyEffectiveTheme() {
        val access = MemberAccessRepository.access.value
        val effective = resolveAppTheme(
            selectedTheme = _selectedThemePreference.value,
            entitlements = access.entitlements,
        )
        _customThemeColors.value = resolveCustomThemeColors(_customThemePreference.value, access.tier)
        _selectedTheme.value = effective
        NativeTabBridge.publishAccentColor(
            ThemeColors.getColorPalette(effective, _customThemeColors.value).nativeAccentHex,
        )
    }
}
