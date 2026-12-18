package com.nuvio.app.features.player

/**
 * Physical (LTR) player gesture mapping, identical in Arabic and English:
 * left side is brightness / seek-backward, right side is volume /
 * seek-forward, and the seek bar runs left=start to right=end. These use raw
 * physical x coordinates and must never be mirrored by the UI layout
 * direction; the controls overlay is likewise forced LTR (see
 * RenderPlayerRuntimeUi), while Arabic text still renders right-to-left
 * inside it. Mirrors the TV player, which forces LTR in its player screen.
 */
internal fun playerSideGestureForX(x: Float, width: Float): PlayerSideGesture? = when {
    width <= 0f -> null
    x < width * PlayerLeftGestureBoundary -> PlayerSideGesture.Brightness
    x > width * PlayerRightGestureBoundary -> PlayerSideGesture.Volume
    else -> null
}

internal fun playerDoubleTapSeekDirectionForX(x: Float, width: Float): PlayerSeekDirection? = when {
    width <= 0f -> null
    x < width * PlayerLeftGestureBoundary -> PlayerSeekDirection.Backward
    x > width * PlayerRightGestureBoundary -> PlayerSeekDirection.Forward
    else -> null
}
