package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal actual fun PlayerSeekFramePreview(url: String, headers: Map<String, String>, positionMs: Long, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val extractor = remember(context, url, headers) { SeekPreviewFrames(context) }
    val slot = positionMs.coerceAtLeast(0) / 5_000 * 5_000
    key(extractor, slot) {
        val frame by produceState<android.graphics.Bitmap?>(null) {
            delay(150)
            value = extractor.frame(url, headers, slot)
        }
        val image = frame
        if (image != null) {
            Image(
                bitmap = remember(image) { image.asImageBitmap() },
                contentDescription = null,
                modifier = modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(8.dp)),
                contentScale = ContentScale.Fit,
            )
        }
    }
}
