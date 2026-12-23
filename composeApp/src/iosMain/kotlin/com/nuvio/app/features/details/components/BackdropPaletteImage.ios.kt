package com.nuvio.app.features.details.components

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import coil3.request.SuccessResult
import coil3.toBitmap

/**
 * On iOS Coil decodes into a Skia bitmap, so [coil3.toBitmap] returns an
 * `org.jetbrains.skia.Bitmap` (the same conversion already used by
 * `prepareArtworkBackdrop` / `sampleBackdropPixels` in core/ui) and
 * [asComposeImageBitmap] wraps it as a Compose [ImageBitmap] whose pixels
 * the dominant-colour extraction can read.
 *
 * Returns `null` for images that cannot be rasterised (e.g. some vector
 * drawables), matching the Android actual's `runCatching` behaviour.
 */
internal actual fun loadedBackdropImageBitmap(result: SuccessResult): ImageBitmap? =
    runCatching { result.image.toBitmap().asComposeImageBitmap() }.getOrNull()
