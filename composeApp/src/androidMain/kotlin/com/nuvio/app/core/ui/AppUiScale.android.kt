package com.nuvio.app.core.ui
import androidx.compose.runtime.Composable

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.nuvio.app.features.settings.SettingsNavigationRow
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private fun Context.appUiScaleStorage() =
    applicationContext.getSharedPreferences("mobile_ui_scale", Context.MODE_PRIVATE)

@Composable
internal actual fun rememberAppUiScale(): AppUiScale {
    val context = LocalContext.current
    val storage = remember(context) { context.appUiScaleStorage() }
    var selected by remember(storage) { mutableStateOf(AppUiScale.parse(storage.getString("mode", null))) }
    DisposableEffect(storage) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "mode") selected = AppUiScale.parse(storage.getString("mode", null))
        }
        storage.registerOnSharedPreferenceChangeListener(listener)
        onDispose { storage.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return selected
}

@Composable
private fun AppUiScale.label() = stringResource(when (this) {
    AppUiScale.DEFAULT -> Res.string.app_ui_scale_default
    AppUiScale.SMALL -> Res.string.app_ui_scale_small
    AppUiScale.LARGE -> Res.string.app_ui_scale_large
})

@Composable
internal actual fun AppUiScaleSettings(isTablet: Boolean) {
    val context = LocalContext.current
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
                        context.appUiScaleStorage().edit().putString("mode", mode.name).apply()
                        open = false
                    }) { Text(mode.label()) }
                }
            }
        },
        confirmButton = {},
    )
}
