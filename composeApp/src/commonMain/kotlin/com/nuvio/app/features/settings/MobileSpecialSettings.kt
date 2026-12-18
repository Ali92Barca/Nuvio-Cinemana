package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import com.nuvio.app.features.addons.httpGetBytesWithHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.math.roundToInt
import kotlin.time.TimeSource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.AppUiScaleSettings
import com.nuvio.app.features.bingers.BingersSettingsContent
import com.nuvio.app.features.player.PlayerSettingsRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MobileSpecialSettings(isTablet: Boolean) {
    val playerSettings by remember {
        PlayerSettingsRepository.ensureLoaded()
        PlayerSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsSection(title = stringResource(Res.string.mobile_special_settings), isTablet = isTablet) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.mobile_special_cuts),
                    description = stringResource(Res.string.mobile_special_cuts_description),
                    checked = playerSettings.providerSceneSkipEnabled,
                    isTablet = isTablet,
                    onCheckedChange = PlayerSettingsRepository::setProviderSceneSkipEnabled,
                )
                SettingsGroupDivider(isTablet = isTablet)
                AppUiScaleSettings(isTablet)
                SettingsGroupDivider(isTablet = isTablet)
                BuiltinPosterSettings(isTablet)
            }
        }
        GeminiPhoneSetupPreference(isTablet)
        ConnectionSpeedPreference(isTablet)
        BingersSettingsContent(isTablet)
    }
}
@Composable
private fun ConnectionSpeedPreference(isTablet: Boolean) {
    val scope = rememberCoroutineScope()
    var speed by rememberSaveable { mutableStateOf<Int?>(null) }
    var measuring by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val measurement = speed?.let { stringResource(Res.string.mobile_speed_value, it) }
    val status = when {
        measuring -> stringResource(Res.string.mobile_speed_measuring)
        failed -> listOfNotNull(stringResource(Res.string.mobile_speed_failed), measurement).joinToString(" · ")
        else -> measurement ?: stringResource(Res.string.mobile_speed_description)
    }
    SettingsSection(title = stringResource(Res.string.mobile_speed_section), isTablet = isTablet) {
        SettingsGroup(isTablet = isTablet) {
            SettingsNavigationRow(
                title = stringResource(Res.string.mobile_speed_measure),
                description = status,
                enabled = !measuring,
                isTablet = isTablet,
                onClick = {
                    measuring = true
                    failed = false
                    scope.launch {
                        try {
                            val started = TimeSource.Monotonic.markNow()
                            val bytes = withTimeout(10_000L) {
                                httpGetBytesWithHeaders(
                                    "https://speed.cloudflare.com/__down?bytes=4000000",
                                    maxResponseBodyBytes = 4_000_000,
                                )
                            }.size
                            check(bytes >= 512_000)
                            val elapsed = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(100)
                            speed = (bytes * 8.0 / elapsed / 1000.0).roundToInt().coerceAtLeast(1)
                        } catch (_: TimeoutCancellationException) {
                            failed = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            measuring = false
                        }
                    }
                },
            )
        }
    }
}