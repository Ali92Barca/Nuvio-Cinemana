package com.nuvio.android.cinemana

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ProviderSceneSkipTest {
    @Test
    fun timingBelongsToExactProviderEdition() {
        val info = JSONObject("""
            {"nb":"42","duration":"00:25:00",
             "skippingDurations":{"start":[20,25],"end":[30,35]},
             "intro":{"start":40,"end":60},"outro":{"start":1460,"end":1490}}
        """.trimIndent())
        assertNull(ProviderSceneSkip.fromSource("cinemana", "43", info))

        val data = assertNotNull(ProviderSceneSkip.fromSource("cinemana", "42", info))
        assertEquals(listOf(ProviderSceneRange(20_000, 35_000)), data.ranges)
        assertEquals(listOf("intro", "outro"), data.nativeSegments.map { it.kind })
        assertFalse(data.matchesDuration(1_505_001))
        assertNull(ProviderSceneSkip.fromPayload(data.toPayload(), "CEE"))

        val session = ProviderSceneSkipSession(data)
        assertNull(session.nextSeek(19_400, 1_500_000, false, 1_000))
        assertEquals(35_000L, session.nextSeek(19_400, 1_500_000, true, 1_001))
        assertNull(session.nextSeek(19_600, 1_500_000, true, 1_100))
        assertNull(session.nextSeek(35_000, 1_500_000, true, 1_200))
        assertEquals(35_000L, session.nextSeek(20_000, 1_500_000, true, 1_300))
    }

    @Test
    fun explicitProviderDisableSuppressesCuts() {
        val info = JSONObject("""
            {"id":"42","duration":1500,"parent_skipping":"off",
             "skippingDurations":{"start":[20],"end":[30]}}
        """.trimIndent())
        val data = assertNotNull(ProviderSceneSkip.fromSource("cee", "42", info))
        assertEquals(emptyList(), data.ranges)
    }
}
