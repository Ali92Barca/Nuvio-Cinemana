package com.nuvio.app.features.simkl

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SimklPinFlowTest {
    @Test fun onlyAcceptsCodesFromTheSimklPinPage() {
        val fixture = """{"result":"OK","user_code":"A1B2","verification_url":"https://simkl.com/pin/","expires_in":60,"interval":2}"""
        assertEquals("A1B2", assertNotNull(parseSimklPinSession(fixture, 1000)).code)
        assertNull(parseSimklPinSession(fixture.replace("simkl.com", "simkl.com.example.org"), 1000))
        assertNull(parseSimklPinSession(fixture.replace("A1B2", "A1/B2"), 1000))
    }

    @Test fun waitsBetweenPollsAndStopsAtExpiry() = runBlocking {
        var time = 0L
        val session = SimklPinSession("A1B2", "https://simkl.com/pin", 7_000, 2_000)
        val times = mutableListOf<Long>()
        val token = awaitSimklPinToken(session, { time }, { time += it }) { code ->
            assertEquals("A1B2", code)
            times += time
            """{"result":"KO"}"""
        }
        assertEquals(listOf(2_000L, 4_000L, 6_000L), times)
        assertNull(token)
    }
}
