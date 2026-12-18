package com.nuvio.app.features.settings

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.LocaleList
import android.text.TextUtils
import java.util.Locale
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.nuvio.app.core.sync.decodeSyncBoolean
import com.nuvio.app.core.sync.decodeSyncString
import com.nuvio.app.core.sync.encodeSyncBoolean
import com.nuvio.app.core.sync.encodeSyncString
import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Normalizes a stored app-language value to a BCP 47 tag to force, or null
 * when nothing should be forced: unset, blank, the "device" choice, or a
 * malformed value all leave the device language in charge.
 */
internal fun normalizedSelectedLanguageTag(raw: String?): String? {
    val tag = raw?.trim()?.replace('_', '-') ?: return null
    if (tag.isEmpty() || tag.equals("device", ignoreCase = true)) return null
    if (!tag.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*"))) return null
    val locale = Locale.forLanguageTag(tag)
    val language = locale.language
    if (language.isNullOrEmpty() || language == "und") return null
    return locale.toLanguageTag()
}

/** Whether forcing [raw] must also force a right-to-left layout direction. */
/**
 * Decides the language tag to force from every place a choice can live.
 * An explicit in-app "device" choice wins and forces nothing. Otherwise a
 * stored tag wins, then the framework/AppCompat per-app locale (Arabic set
 * in system settings), then a legacy profile-scoped value. The caller
 * persists an adopted framework/legacy tag so a later handled orientation
 * change (which wipes the framework locale) cannot lose it.
 */
internal fun adoptedLanguageTag(
    stored: String?,
    frameworkTag: String?,
    legacyTag: String?,
): String? {
    if (stored?.trim()?.equals("device", ignoreCase = true) == true) return null
    return normalizedSelectedLanguageTag(stored)
        ?: normalizedSelectedLanguageTag(frameworkTag)
        ?: normalizedSelectedLanguageTag(legacyTag)
}

/** Whether forcing [raw] must also force a right-to-left layout direction. */
internal fun isRtlLanguageTag(raw: String?): Boolean {
    val tag = normalizedSelectedLanguageTag(raw) ?: return false
    // "iw" is the legacy code some runtimes report for Hebrew ("he").
    return Locale.forLanguageTag(tag).language in
        setOf("ar", "he", "iw", "fa", "ur", "ps", "sd", "ug", "yi", "dv", "ckb")
}

actual object ThemeSettingsStorage {
    private const val preferencesName = "nuvio_theme_settings"
    private const val selectedThemeKey = "selected_theme"
    private const val customThemeColorsKey = "custom_theme_colors"
    private const val amoledEnabledKey = "amoled_enabled"
    private const val liquidGlassNativeTabBarEnabledKey = "liquid_glass_native_tab_bar_enabled"
    private const val selectedAppLanguageKey = "selected_app_language"
    private const val NAV_BAR_STYLE_KEY = "nav_bar_style"
    private const val navBarGlowEnabledKey = "nav_bar_glow_enabled"
    private const val friendsNavEnabledKey = "friends_nav_enabled"
    private const val navBarSizeKey = "nav_bar_size"
    private val profileScopedSyncKeys = listOf(
        selectedThemeKey,
        customThemeColorsKey,
        amoledEnabledKey,
        navBarGlowEnabledKey,
        liquidGlassNativeTabBarEnabledKey,
        NAV_BAR_STYLE_KEY,
    )

    private var preferences: SharedPreferences? = null
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext ?: context
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        // Only apply a stored choice; applying "device" when nothing is
        // stored wipes a per-app language set in system settings.
        loadSelectedAppLanguage()?.let(::applySelectedAppLanguage)
    }

    actual fun loadSelectedTheme(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(selectedThemeKey, profileId), null)

    actual fun saveSelectedTheme(themeName: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(selectedThemeKey), themeName)
            ?.apply()
    }

    actual fun loadCustomThemeColors(profileId: Int): String? =
        preferences?.getString(ProfileScopedKey.of(customThemeColorsKey, profileId), null)

    actual fun saveCustomThemeColors(colors: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(customThemeColorsKey), colors)
            ?.apply()
    }

    actual fun loadAmoledEnabled(): Boolean? =
        preferences?.let { prefs ->
            val key = ProfileScopedKey.of(amoledEnabledKey)
            if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        }

    actual fun saveAmoledEnabled(enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(amoledEnabledKey), enabled)
            ?.apply()
    }

    actual fun loadNavBarGlowEnabled(): Boolean? =
        preferences?.let { prefs ->
            val key = ProfileScopedKey.of(navBarGlowEnabledKey)
            if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        }

    actual fun saveNavBarGlowEnabled(enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(navBarGlowEnabledKey), enabled)
            ?.apply()
    }

    actual fun loadFriendsNavEnabled(): Boolean? =
        preferences?.let { prefs ->
            val key = ProfileScopedKey.of(friendsNavEnabledKey)
            if (prefs.contains(key)) prefs.getBoolean(key, true) else null
        }

    actual fun saveFriendsNavEnabled(enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(friendsNavEnabledKey), enabled)
            ?.apply()
    }

    actual fun loadNavTabEnabled(tabKey: String): Boolean? =
        preferences?.let { prefs ->
            val key = ProfileScopedKey.of("nav_tab_enabled_$tabKey")
            if (prefs.contains(key)) prefs.getBoolean(key, true) else null
        }

    actual fun saveNavTabEnabled(tabKey: String, enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of("nav_tab_enabled_$tabKey"), enabled)
            ?.commit()
    }

    actual fun loadNavBarSize(): String? =
        preferences?.getString(ProfileScopedKey.of(navBarSizeKey), null)

    actual fun saveNavBarSize(sizeKey: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(navBarSizeKey), sizeKey)
            ?.commit()
    }

    actual fun loadLiquidGlassNativeTabBarEnabled(): Boolean? =
        preferences?.let { prefs ->
            val key = ProfileScopedKey.of(liquidGlassNativeTabBarEnabledKey)
            if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        }

    actual fun saveLiquidGlassNativeTabBarEnabled(enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(ProfileScopedKey.of(liquidGlassNativeTabBarEnabledKey), enabled)
            ?.apply()
    }

    actual fun loadSelectedAppLanguage(): String? {
        val stored = preferences?.getString(selectedAppLanguageKey, null)
        if (stored?.trim()?.equals("device", ignoreCase = true) == true) return stored
        // Adopt (and persist) a framework per-app or legacy choice so it
        // survives the handled orientation change leaving the player,
        // which otherwise wipes it and Arabic reverts to the device
        // language. Returning null here also made callers apply "device"
        // and actively clear the per-app language.
        val tag = readSelectedLanguageTag(appContext) ?: return stored
        if (normalizedSelectedLanguageTag(stored) != tag) saveSelectedAppLanguage(tag)
        return tag
    }

    /** Effective forced language tag, adopting framework/legacy choices. */
    fun effectiveSelectedLanguageTag(): String? = loadSelectedAppLanguage()
        ?.takeUnless { it.trim().equals("device", ignoreCase = true) }
        ?.let(::normalizedSelectedLanguageTag)

    actual fun saveSelectedAppLanguage(languageCode: String) {
        preferences
            ?.edit()
            ?.putString(selectedAppLanguageKey, languageCode)
            // commit, not apply: the choice must be on disk before any
            // recreation/process death can read it back.
            ?.commit()
    }

    actual fun applySelectedAppLanguage(languageCode: String) {
        if (languageCode.equals("device", ignoreCase = true)) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        } else {
            AppCompatDelegate.setApplicationLocales(
                LocaleListCompat.forLanguageTags(languageCode),
            )
        }
    }

    /**
     * Wraps [context] with the stored app language forced into its
     * configuration. attachBaseContext runs before [initialize] and the
     * incoming base carries the device locale, so the language is read
     * straight from SharedPreferences here. The "device" choice (or no
     * stored value) returns [context] untouched.
     */
    fun wrapContextWithSelectedLanguage(context: Context): Context {
        appContext = context.applicationContext ?: context
        val tag = readSelectedLanguageTag(context) ?: return context
        val configuration = Configuration(context.resources.configuration)
        if (!applyLanguageTagToConfiguration(configuration, tag)) return context
        return context.createConfigurationContext(configuration)
    }

    /**
     * Forces the stored app language (and its layout direction) into
     * [configuration] in place, returning false and leaving it untouched
     * for the device choice. Needed for handled configuration changes:
     * leaving the landscape player is handled by the activity instead of
     * recreating it, and the incoming configuration is built from the
     * device locale, wiping AppCompat's per-app language. Re-setting the
     * same AppCompat locales is a no-op, so the configuration itself must
     * be corrected or Arabic falls back to the device language.
     */
    fun applySelectedLanguageToConfiguration(configuration: Configuration): Boolean {
        val tag = readSelectedLanguageTag(appContext) ?: return false
        return applyLanguageTagToConfiguration(configuration, tag)
    }

    private fun applyLanguageTagToConfiguration(
        configuration: Configuration,
        tag: String,
    ): Boolean {
        val locale = Locale.forLanguageTag(tag)
        if (locale.language.isNullOrEmpty()) return false
        // Compose Multiplatform resources also consult Locale.getDefault()
        // on Android; keep it in sync with the forced app language.
        Locale.setDefault(locale)
        // Already forced: report no change so onResume does not bump the
        // language version (new LocalContext/LocalConfiguration identity)
        // on every return to the app. Only an actual wipe (handled
        // orientation change carrying the device locale) re-applies.
        val currentTag = configuration.locales.takeIf { !it.isEmpty }
            ?.get(0)?.toLanguageTag()
        if (isLanguageAlreadyApplied(
                currentTag = currentTag,
                currentLayoutDirection = configuration.layoutDirection,
                targetTag = tag,
                targetLayoutDirection = TextUtils.getLayoutDirectionFromLocale(locale),
            )
        ) {
            return false
        }
        configuration.setLocales(LocaleList(locale))
        configuration.setLocale(locale)
        // Layout direction follows the forced locale (RTL for Arabic and
        // Hebrew), not the direction the device configuration carried.
        configuration.setLayoutDirection(locale)
        return true
    }

    /** API 33+ per-app locale straight from LocaleManager, if set. */
    private fun frameworkApplicationLocaleTag(context: Context?): String? {
        if (context == null || android.os.Build.VERSION.SDK_INT < 33) return null
        return runCatching {
            val manager = context.getSystemService(android.app.LocaleManager::class.java)
            manager?.applicationLocales?.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()
        }.getOrNull()
    }

    private fun readSelectedLanguageTag(context: Context?): String? {
        val prefs = context?.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
            ?: preferences
            ?: return null
        val stored = prefs.getString(selectedAppLanguageKey, null)
        // Framework/AppCompat per-app locale: Arabic may come from system
        // per-app language with nothing stored in-app, and that choice
        // must still be forced after the player.
        val frameworkTag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            .split(',').firstOrNull()?.takeIf { it.isNotBlank() }
            ?: frameworkApplicationLocaleTag(context)
        // Legacy profile-scoped key, read without touching
        // ProfileRepository: attachBaseContext runs before profiles
        // are loaded, and the plain key above is what save writes now.
        val legacyTag = prefs.all.entries
            .filter { (key, value) ->
                key.startsWith("${selectedAppLanguageKey}_") && value is String
            }
            .sortedBy { it.key }
            .firstOrNull()
            ?.value as? String
        val tag = adoptedLanguageTag(stored, frameworkTag, legacyTag)
        // Persist an adopted choice immediately (commit): the handled
        // orientation change leaving the landscape player wipes the
        // framework locale, so without this the next read finds nothing
        // and Arabic reverts to English.
        if (tag != null && normalizedSelectedLanguageTag(stored) != tag) {
            prefs.edit().putString(selectedAppLanguageKey, tag).commit()
        }
        return tag
    }

    actual fun loadNavBarStyle(): String? =
        preferences?.getString(ProfileScopedKey.of(NAV_BAR_STYLE_KEY), null)

    actual fun saveNavBarStyle(styleKey: String) {
        preferences
            ?.edit()
            ?.putString(ProfileScopedKey.of(NAV_BAR_STYLE_KEY), styleKey)
            ?.apply()
    }

    actual fun exportToSyncPayload(): JsonObject = buildJsonObject {
        loadSelectedTheme()?.let { put(selectedThemeKey, encodeSyncString(it)) }
        loadCustomThemeColors()?.let { put(customThemeColorsKey, encodeSyncString(it)) }
        loadNavBarGlowEnabled()?.let { put(navBarGlowEnabledKey, encodeSyncBoolean(it)) }
        loadAmoledEnabled()?.let { put(amoledEnabledKey, encodeSyncBoolean(it)) }
        loadLiquidGlassNativeTabBarEnabled()?.let { put(liquidGlassNativeTabBarEnabledKey, encodeSyncBoolean(it)) }
        loadNavBarStyle()?.let { put(NAV_BAR_STYLE_KEY, encodeSyncString(it)) }
    }

    actual fun replaceFromSyncPayload(payload: JsonObject) {
        preferences?.edit()?.apply {
            profileScopedSyncKeys.forEach { remove(ProfileScopedKey.of(it)) }
        }?.apply()

        payload.decodeSyncString(selectedThemeKey)?.let(::saveSelectedTheme)
        payload.decodeSyncString(customThemeColorsKey)?.let(::saveCustomThemeColors)
        payload.decodeSyncBoolean(navBarGlowEnabledKey)?.let(::saveNavBarGlowEnabled)
        payload.decodeSyncBoolean(amoledEnabledKey)?.let(::saveAmoledEnabled)
        payload.decodeSyncBoolean(liquidGlassNativeTabBarEnabledKey)?.let(::saveLiquidGlassNativeTabBarEnabled)
        payload.decodeSyncString(NAV_BAR_STYLE_KEY)?.let(::saveNavBarStyle)
        loadSelectedAppLanguage()?.let(::applySelectedAppLanguage)
    }
}

/** Whether [configuration] already carries the forced language + direction. */
internal fun isLanguageAlreadyApplied(
    currentTag: String?,
    currentLayoutDirection: Int,
    targetTag: String,
    targetLayoutDirection: Int,
): Boolean =
    normalizedSelectedLanguageTag(currentTag) == normalizedSelectedLanguageTag(targetTag) &&
        currentLayoutDirection == targetLayoutDirection
