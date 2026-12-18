package com.nuvio.android.cee

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CeeEpisodeCountMappingTest {
    private val uzakCounts = mapOf(1 to 28, 2 to 35, 3 to 35)

    @Test fun ceeTwoSeasonsConvertToCanonicalThreeSeasonsResetNumbering() {
        // Uzak Şehir in CEE: S01 1..28, S02 1..49; Cinemana/TMDB: 28/35/35.
        val source = (1..28).map { CeeClient.Episode((1000 + it).toString(), 1, it) } +
            (1..49).map { CeeClient.Episode((2000 + it).toString(), 2, it) }
        val mapped = mapSharedEpisodes(source, uzakCounts, "tr")!!
        assertEquals(source.map { it.videoId }, mapped.map { it.videoId })
        assertEquals(3, mapped.map { it.season }.distinct().size)
        assertEquals(2 to 35, mapped.single { it.videoId == "2035" }.let { it.season to it.episode })
        assertEquals(3 to 1, mapped.single { it.videoId == "2036" }.let { it.season to it.episode })
        assertEquals(3 to 14, mapped.single { it.videoId == "2049" }.let { it.season to it.episode })
    }

    @Test fun ceeTwoSeasonsConvertToCanonicalThreeSeasonsCumulativeNumbering() {
        val source = (1..28).map { CeeClient.Episode((1000 + it).toString(), 1, it) } +
            (29..77).map { CeeClient.Episode((2000 + it).toString(), 2, it) }
        val mapped = mapSharedEpisodes(source, uzakCounts, "tr")!!
        assertEquals(2 to 1, mapped.single { it.videoId == "2029" }.let { it.season to it.episode })
        assertEquals(3 to 14, mapped.single { it.videoId == "2077" }.let { it.season to it.episode })
    }

    @Test fun alreadyCorrectNumberingIsUnchanged() {
        val source = (1..10).map { CeeClient.Episode((1000 + it).toString(), 1, it) } +
            (1..8).map { CeeClient.Episode((2000 + it).toString(), 2, it) }
        assertEquals(source, mapSharedEpisodes(source, mapOf(1 to 10, 2 to 12), "en"))
    }

    @Test fun unprovenLayoutsStayUnmapped() {
        // Single native season spanning several canonical seasons (recut risk,
        // TV policy): no internal boundary proves the conversion.
        val single = (1..53).map { CeeClient.Episode(it.toString(), 1, it) }
        assertNull(mapSharedEpisodes(single, mapOf(1 to 12, 2 to 26, 3 to 31), "tr"))
        assertNull(mapSharedEpisodes(single, mapOf(1 to 12, 2 to 26, 3 to 31), null))
        // Native boundary not on a canonical boundary.
        val misaligned = (1..20).map { CeeClient.Episode((1000 + it).toString(), 1, it) } +
            (1..20).map { CeeClient.Episode((2000 + it).toString(), 2, it) }
        assertNull(mapSharedEpisodes(misaligned, uzakCounts, "tr"))
        // Duplicate coordinates cannot form a bijection.
        val duplicate = listOf(CeeClient.Episode("10", 1, 1), CeeClient.Episode("11", 1, 1))
        assertNull(mapSharedEpisodes(duplicate, mapOf(1 to 2), "en"))
    }
}
