package com.nuvio.app.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.settings.SettingsNavigationRow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.app_ui_scale_default
import nuvio.composeapp.generated.resources.app_ui_scale_large
import nuvio.composeapp.generated.resources.app_ui_scale_small
import nuvio.composeapp.generated.resources.app_ui_scale_title
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDefaultsDidChangeNotification

/**
 * iOS twin of AppUiScale.android.kt: same three modes, same settings row and
 * picker, same enum-name value. The scaling itself is already common —
 * NuvioTheme multiplies LocalDensity by rememberAppUiScale().factor — so
 * only storage and the settings UI were Android-only. Android stores in the
 * "mobile_ui_scale" preferences file under "mode"; iOS uses the namespaced
 * NSUserDefaults key below. Not profile-scoped on either platform.
 */
private const val appUiScaleDefaultsKey = "mobile_ui_scale.mode"

/**
 * Shared state so the theme (rememberAppUiScale in NuvioTheme) and the
 * settings row observe one value, like Android's preference-change
 * listener. Seeded from NSUserDefaults on first read; the defaults-change
 * observer also picks up writes made outside this file.
 */
private var appUiScaleState by mutableStateOf(
    AppUiScale.parse(NSUserDefaults.standardUserDefaults.stringForKey(appUiScaleDefaultsKey)),
)
private var appUiScaleObserverRegistered = false

private fun currentAppUiScale(): AppUiScale {
    if (!appUiScaleObserverRegistered) {
        appUiScaleObserverRegistered = true
        NSNotificationCenter.defaultCenter.addObserverForName(
            name = NSUserDefaultsDidChangeNotification,
            `object` = null,
            queue = null,
        ) { _ ->
            appUiScaleState = AppUiScale.parse(
                NSUserDefaults.standardUserDefaults.stringForKey(appUiScaleDefaultsKey),
            )
        }
    }
    return appUiScaleState
}

private fun setAppUiScale(mode: AppUiScale) {
    NSUserDefaults.standardUserDefaults.setObject(mode.name, forKey = appUiScaleDefaultsKey)
    appUiScaleState = mode
}

@Composable
internal actual fun rememberAppUiScale(): AppUiScale = currentAppUiScale()

@Composable
private fun AppUiScale.label() = stringResource(
    when (this) {
        AppUiScale.DEFAULT -> Res.string.app_ui_scale_default
        AppUiScale.SMALL -> Res.string.app_ui_scale_small
        AppUiScale.LARGE -> Res.string.app_ui_scale_large
    },
)

@Composable
internal actual fun AppUiScaleSettings(isTablet: Boolean) {
    val selected = rememberAppUiScale()
    var open by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.app_ui_scale_title)
    SettingsNavigationRow(title = title, description = selected.label(), isTablet = isTablet, onClick = { open = true })
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                AppUiScale.entries.forEach { mode ->
                    TextButton(onClick = {
                        setAppUiScale(mode)
                        open = false
                    }) { Text(mode.label()) }
                }
            }
        },
        confirmButton = {},
    )
}
