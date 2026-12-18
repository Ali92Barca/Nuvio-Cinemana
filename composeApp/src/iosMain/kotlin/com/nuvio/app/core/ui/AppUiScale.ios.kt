package com.nuvio.app.core.ui
import androidx.compose.runtime.Composable

@Composable internal actual fun rememberAppUiScale() = AppUiScale.DEFAULT
@Composable internal actual fun AppUiScaleSettings(isTablet: Boolean) = Unit
