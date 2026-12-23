package com.nuvio.app.features.player

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.interop.UIKitView
import androidx.compose.ui.unit.dp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.AVAssetImageGenerator
import platform.AVFoundation.AVURLAsset
import platform.CoreGraphics.CGSizeMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSURL
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UIViewContentMode
import kotlin.coroutines.resume

/**
 * iOS seek-frame preview, mirroring the Android actual: 5-second slots,
 * 150 ms settle delay while scrubbing, 160x90 frame, small per-source cache,
 * nothing extracted until the viewer actually seeks.
 *
 * Extraction is AVAssetImageGenerator over an AVURLAsset carrying the stream
 * headers (AVURLAssetHTTPHeaderFieldsKey), so header-gated HLS/MP4 sources
 * work. Hard limit, by platform not by choice: AVFoundation only decodes
 * what it supports (HLS, MP4/MOV and friends) — MKV/AVI and other
 * MPV-only containers produce no frame and the preview stays empty, exactly
 * like a failed extraction on Android. There is no MPV frame-grab bridge
 * exposed to Kotlin to cover those.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun PlayerSeekFramePreview(url: String, headers: Map<String, String>, positionMs: Long, modifier: Modifier) {
    val extractor = remember(url, headers) { IosSeekPreviewFrames(url, headers) }
    val slot = positionMs.coerceAtLeast(0) / 5_000 * 5_000
    key(extractor, slot) {
        val frame by produceState<UIImage?>(null) {
            delay(150)
            value = extractor.frame(slot)
        }
        val image = frame
        if (image != null) {
            UIKitView(
                modifier = modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(8.dp)),
                factory = {
                    UIImageView().apply {
                        contentMode = UIViewContentMode.UIViewContentModeScaleAspectFit
                        clipsToBounds = true
                        layer.cornerRadius = 8.0
                        userInteractionEnabled = false
                        this.image = image
                    }
                },
                update = { imageView ->
                    imageView.image = image
                },
            )
        }
    }
}

/** One asset/generator per source, reused across slots; frames cached by slot. */
@OptIn(ExperimentalForeignApi::class)
private class IosSeekPreviewFrames(
    private val url: String,
    private val headers: Map<String, String>,
) {
    private val images = mutableMapOf<Long, UIImage>()
    private var generator: AVAssetImageGenerator? = null
    private var generatorResolved = false

    suspend fun frame(slotMs: Long): UIImage? {
        images[slotMs]?.let { return it }
        val activeGenerator = generator() ?: return null
        val image = suspendCancellableCoroutine<UIImage?> { continuation ->
            continuation.invokeOnCancellation {
                activeGenerator.cancelAllCGImageGeneration()
            }
            activeGenerator.generateCGImageAsynchronouslyForTime(
                CMTimeMakeWithSeconds(slotMs / 1000.0, 600),
            ) { cgImage, _, _ ->
                // Error (unsupported container/codec, network, cancelled)
                // arrives as a null image: show nothing, like Android.
                if (continuation.isActive) {
                    continuation.resume(cgImage?.let { UIImage.imageWithCGImage(it) })
                }
            }
        }
        if (image != null) {
            if (images.size >= MaxCachedFrames) images.remove(images.keys.first())
            images[slotMs] = image
        }
        return image
    }

    private fun generator(): AVAssetImageGenerator? {
        if (generatorResolved) return generator
        generatorResolved = true
        val nsUrl = when {
            url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://") ->
                NSURL(string = url)
            url.startsWith("/") -> NSURL.fileURLWithPath(url)
            else -> null
        } ?: return null
        val options = if (headers.isEmpty()) {
            null
        } else {
            // AVURLAssetHTTPHeaderFieldsKey; literal value so the header
            // bridge does not depend on the constant's Kotlin binding.
            mapOf("AVURLAssetHTTPHeaderFieldsKey" to headers)
        }
        val asset = AVURLAsset(uRL = nsUrl, options = options)
        generator = AVAssetImageGenerator(asset = asset).apply {
            appliesPreferredTrackTransform = true
            maximumSize = CGSizeMake(320.0, 180.0)
            // Closest sync frame within 2 s, like Android's
            // OPTION_CLOSEST_SYNC on 5-second slots; exact-frame seeking
            // on remote streams is far slower for a scrub thumbnail.
            requestedTimeToleranceBefore = CMTimeMakeWithSeconds(2.0, 600)
            requestedTimeToleranceAfter = CMTimeMakeWithSeconds(2.0, 600)
        }
        return generator
    }

    private companion object {
        const val MaxCachedFrames = 8
    }
}
