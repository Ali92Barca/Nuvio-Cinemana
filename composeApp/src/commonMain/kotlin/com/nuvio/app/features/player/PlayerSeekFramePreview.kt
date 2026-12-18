package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
internal expect fun PlayerSeekFramePreview(url: String, headers: Map<String, String>, positionMs: Long, modifier: Modifier)
