package com.nuvio.app

import android.content.res.Configuration
import com.nuvio.app.features.settings.isLanguageAlreadyApplied
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Returning from another app must not reset nav state: the Test 14 locale
 * recreate fires only leaving the landscape player, and re-forcing an
 * already-applied language is a no-op (no onResume language-version bump).
 */
class NavStateRestoreAndroidTest {
    @Test
    fun localeRecreateOnlyWhenLeavingLandscapePlayer() {
        assertTrue(
            shouldRecreateForLocaleMismatch(
                previousOrientation = Configuration.ORIENTATION_LANDSCAPE,
                newOrientation = Configuration.ORIENTATION_PORTRAIT,
                localeMismatch = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        // Portrait-to-portrait (returning from another app): never recreate.
        assertFalse(
            shouldRecreateForLocaleMismatch(
                previousOrientation = Configuration.ORIENTATION_PORTRAIT,
                newOrientation = Configuration.ORIENTATION_PORTRAIT,
                localeMismatch = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            shouldRecreateForLocaleMismatch(
                previousOrientation = Configuration.ORIENTATION_UNDEFINED,
                newOrientation = Configuration.ORIENTATION_PORTRAIT,
                localeMismatch = true,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
        assertFalse(
            shouldRecreateForLocaleMismatch(
                previousOrientation = Configuration.ORIENTATION_LANDSCAPE,
                newOrientation = Configuration.ORIENTATION_PORTRAIT,
                localeMismatch = false,
                isFinishing = false,
                isDestroyed = false,
            ),
        )
    }

    @Test
    fun alreadyAppliedLanguageIsANoOp() {
        // Layout direction constants: LTR=0, RTL=1.
        assertTrue(isLanguageAlreadyApplied("ar", 1, "ar", 1))
        assertTrue(isLanguageAlreadyApplied("AR", 1, "ar", 1))
        assertFalse(isLanguageAlreadyApplied("en", 0, "ar", 1))
        assertFalse(isLanguageAlreadyApplied("ar", 0, "ar", 1))
        assertFalse(isLanguageAlreadyApplied(null, 1, "ar", 1))
    }
}
