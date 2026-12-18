package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Test 12 regressions: المقص visibility and cold-start route reset. */
class Test12RegressionTest {
    @Test
    fun cutsVisibleForBundledIdsNamesAndPayloads() {
        assertTrue(providerCutsVisible(false, "addon:org.nuvio.cinemana.builtin:https://x", "", false, false))
        assertTrue(providerCutsVisible(false, "addon:org.nuvio.cee:https://x", "", false, false))
        assertTrue(providerCutsVisible(false, null, "Cinemana", false, false))
        assertTrue(providerCutsVisible(false, null, "Cee", false, false))
        assertTrue(providerCutsVisible(false, null, "", hasTimings = true, hasSceneSkipPayload = false))
        assertTrue(providerCutsVisible(false, null, "", hasTimings = false, hasSceneSkipPayload = true))
    }

    @Test
    fun cutsHiddenForExternalAndLive() {
        assertFalse(providerCutsVisible(false, "addon:com.example.aiostreams:https://x", "AIOStreams", false, false))
        assertFalse(providerCutsVisible(true, "addon:org.nuvio.cinemana.builtin:https://x", "Cinemana", true, true))
        assertFalse(providerCutsVisible(false, null, "", false, false))
    }
}
