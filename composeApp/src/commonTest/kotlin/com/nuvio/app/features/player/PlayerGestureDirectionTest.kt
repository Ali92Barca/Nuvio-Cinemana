package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerGestureDirectionTest {
    // Physical mapping is the same whatever the UI language/layout direction:
    // left = brightness/backward, right = volume/forward, centre = neither.
    @Test
    fun sideGesturesArePhysicalLeftBrightnessRightVolume() {
        assertEquals(PlayerSideGesture.Brightness, playerSideGestureForX(50f, 1000f))
        assertEquals(PlayerSideGesture.Volume, playerSideGestureForX(950f, 1000f))
        assertNull(playerSideGestureForX(500f, 1000f))
        assertNull(playerSideGestureForX(50f, 0f))
    }

    @Test
    fun doubleTapSeekIsPhysicalLeftBackwardRightForward() {
        assertEquals(PlayerSeekDirection.Backward, playerDoubleTapSeekDirectionForX(50f, 1000f))
        assertEquals(PlayerSeekDirection.Forward, playerDoubleTapSeekDirectionForX(950f, 1000f))
        assertNull(playerDoubleTapSeekDirectionForX(500f, 1000f))
        assertNull(playerDoubleTapSeekDirectionForX(950f, 0f))
    }
}
