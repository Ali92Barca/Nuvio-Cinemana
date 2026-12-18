package com.nuvio.app.features.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal actual object AppIconPlatform {
    actual val requiresCloseConfirmation: Boolean = true

    private const val launcherPackage = "com.nuvio.app.launcher"
    private val launcherComponents = AppIconOption.entries.map { option ->
        option.platformName to "$launcherPackage.${option.platformName ?: "AppIconDefault"}"
    }
    private val legacyLauncherClasses = listOf(
        "com.nuvio.enhanced.IconDefault",
        "com.nuvio.enhanced.IconEnhanced",
        "com.nuvio.enhanced.IconMonochrome",
        "com.nuvio.enhanced.IconNeon",
        "com.nuvio.enhanced.IconGear",
        "com.nuvio.enhanced.IconChrome",
        "com.nuvio.enhanced.IconAurora",
        "com.nuvio.enhanced.IconEmerald",
    )

    private var context: Context? = null

    actual fun loadSelectedIconKey(): String? =
        context?.getSharedPreferences("app_icon_settings", Context.MODE_PRIVATE)
            ?.getString("selected_app_icon", null)

    actual fun saveSelectedIconKey(key: String) {
        context?.getSharedPreferences("app_icon_settings", Context.MODE_PRIVATE)
            ?.edit()
            ?.putString("selected_app_icon", key)
            ?.apply()
    }

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        this.context = appContext
        reconcileLegacyLaunchers(appContext)
    }

    actual fun currentIconName(): String? {
        val appContext = context ?: return null
        return currentIconName(appContext)
    }

    fun currentLauncherIconResource(context: Context): Int {
        val option = AppIconOption.fromPlatformName(currentIconName(context))
        val resourceName = if (option == AppIconOption.ORIGINAL) {
            "ic_launcher_alt_enhanced"
        } else {
            "ic_launcher_${option.key}"
        }
        return context.resources
            .getIdentifier(resourceName, "mipmap", context.packageName)
            .takeIf { it != 0 }
            ?: com.nuvio.app.R.mipmap.ic_launcher
    }

    fun currentLauncherComponent(context: Context): ComponentName {
        val currentName = currentIconName(context)
        val className = launcherComponents.first { it.first == currentName }.second
        return component(context, className)
    }

    private fun currentIconName(context: Context): String? {
        val packageManager = context.packageManager
        val explicitlyEnabled = launcherComponents.firstOrNull { (_, className) ->
            packageManager.getComponentEnabledSetting(component(context, className)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        return explicitlyEnabled?.first
    }

    internal fun reconcileLegacyLaunchers() {
        context?.let(::reconcileLegacyLaunchers)
    }

    private fun reconcileLegacyLaunchers(context: Context) {
        val packageManager = context.packageManager
        // The saved selection (selected_app_icon) wins so a membership icon
        // such as Gold stays enabled; AppIconRepository reverts it later if
        // the entitlement is gone. Without a saved selection, keep the
        // currently enabled launcher, otherwise fall back to the default
        // (Cinemana) icon. Legacy Enhanced aliases are always disabled.
        val savedKey = context.getSharedPreferences("app_icon_settings", Context.MODE_PRIVATE)
            .getString("selected_app_icon", null)
        val savedClass = AppIconOption.entries.firstOrNull { it.key == savedKey }?.let { option ->
            launcherComponents.first { it.first == option.platformName }.second
        }
        val enabledClass = launcherComponents.firstOrNull { (_, className) ->
            packageManager.getComponentEnabledSetting(component(context, className)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }?.second
        val selectedClass = savedClass ?: enabledClass
            ?: launcherComponents.first { it.first == null }.second
        applyComponentStates(context, selectedClass)
    }

    actual suspend fun activateIcon(name: String?): Boolean {
        val appContext = context ?: return false
        val selectedClass = launcherComponents.firstOrNull { it.first == name }?.second ?: return false
        return applyComponentStates(appContext, selectedClass)
    }

    private fun applyComponentStates(context: Context, selectedClass: String): Boolean {
        val allClasses = launcherComponents.map { it.second } + legacyLauncherClasses
        if (setComponentStates(context, allClasses, selectedClass)) return true
        // Legacy aliases may be absent (e.g. host tests); still apply the
        // current launcher components and disable legacy ones best-effort.
        val applied = setComponentStates(
            context,
            launcherComponents.map { it.second },
            selectedClass,
        )
        legacyLauncherClasses.forEach { className ->
            runCatching {
                context.packageManager.setComponentEnabledSetting(
                    component(context, className),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP or synchronousPackageManagerFlag(),
                )
            }
        }
        return applied
    }

    private fun setComponentStates(
        context: Context,
        classNames: List<String>,
        selectedClass: String,
    ): Boolean = runCatching {
        val packageManager = context.packageManager
        val flags = PackageManager.DONT_KILL_APP or synchronousPackageManagerFlag()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.setComponentEnabledSettings(
                classNames.map { className ->
                    PackageManager.ComponentEnabledSetting(
                        component(context, className),
                        if (className == selectedClass) {
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        } else {
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        },
                        flags,
                    )
                },
            )
        } else {
            packageManager.setComponentEnabledSetting(
                component(context, selectedClass),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                flags,
            )
            classNames.filterNot { it == selectedClass }.forEach { className ->
                packageManager.setComponentEnabledSetting(
                    component(context, className),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    flags,
                )
            }
        }
    }.isSuccess

    private fun synchronousPackageManagerFlag(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PackageManager.SYNCHRONOUS
        } else {
            0
        }

    private fun component(context: Context, className: String): ComponentName =
        ComponentName(context.packageName, className)
}
