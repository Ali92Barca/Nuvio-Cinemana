package com.nuvio.app.core.ui
import androidx.compose.runtime.Composable

internal enum class AppUiScale(val factor: Float) {
    DEFAULT(1f), SMALL(0.85f), LARGE(1.15f);
    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}

@Composable internal expect fun rememberAppUiScale(): AppUiScale
@Composable internal expect fun AppUiScaleSettings(isTablet: Boolean)
