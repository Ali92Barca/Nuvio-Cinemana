package com.nuvio.app.features.player

import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.player_subtitle_ai_action
import org.jetbrains.compose.resources.stringResource

@Composable internal expect fun GeminiSubtitleAction(runtime: PlayerScreenRuntime, modifier: Modifier)

internal val LocalGeminiSubtitleRequest = staticCompositionLocalOf<((AddonSubtitle) -> Unit)?> { null }
internal val LocalGeminiEmbeddedRequest = staticCompositionLocalOf<((SubtitleTrack) -> Unit)?> { null }

@Composable
internal fun Modifier.geminiSubtitlePress(
    key: Any,
    name: String,
    onClick: () -> Unit,
    onTranslate: (() -> Unit)?,
    onSync: (() -> Unit)? = null,
): Modifier {
    var showActions by remember(key) { mutableStateOf(false) }
    if (showActions && (onTranslate != null || onSync != null)) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text(stringResource(Res.string.player_subtitle_ai_action)) },
            text = { Text(name) },
            confirmButton = {
                if (onTranslate != null) {
                    TextButton(onClick = {
                        showActions = false
                        // Translate first: selecting the row first could
                        // churn the modal/selection and swallow the request
                        // silently (Ali: long-press → ترجمة = nothing).
                        onTranslate()
                        onClick()
                    }) { Text(stringResource(Res.string.player_subtitle_ai_action)) }
                }
            },
            // Subtitle-sync panel stays reachable from the same long-press
            // on the selected row, alongside Gemini translation.
            dismissButton = {
                if (onSync != null) {
                    TextButton(onClick = {
                        showActions = false
                        onSync()
                    }) { Text("مزامنة") }
                }
            },
        )
    }
    return combinedClickable(onClick = onClick, onLongClick = if (onTranslate != null || onSync != null) ({ showActions = true }) else null)
}

internal fun AddonSubtitle.isGeminiTextSource(): Boolean =
    addonName != "Gemini" && (url.startsWith("https://") || url.startsWith("http://") ||
        url.startsWith("file://") || url.startsWith("content://"))