package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalSeriesIdentityTest {
    @Test fun ghostVodEditionPrefixAndYearAreCleaned() {
        val cleaned = cleanExternalSeriesTitle("AR-TR-S – Uzak Şehir (2024)")
        assertEquals("Uzak Şehir", cleaned.title)
        assertEquals(2024, cleaned.year)
        assertEquals("المدينة البعيدة", cleanExternalSeriesTitle("المدينة البعيدة مترجمة").title)
        assertEquals("Uzak Şehir", cleanExternalSeriesTitle("AR|TR|S - Uzak Şehir").title)
        // A real title containing a dash is not an edition prefix.
        assertEquals("Spider-Man", cleanExternalSeriesTitle("Spider-Man").title)
    }

    @Test fun titleNormalizationFoldsTurkishAndArabicVariants() {
        assertEquals(
            normalizeExternalTitle("Uzak Şehir"),
            normalizeExternalTitle("UZAK SEHIR"),
        )
        assertEquals(
            normalizeExternalTitle("المدينة البعيدة"),
            normalizeExternalTitle("المدينه البعيده"),
        )
    }

    @Test fun cumulativeGhostVodLayoutMapsS03E77ToCanonicalS03E14() {
        val native = (1..28).map { 1 to it } + (29..63).map { 2 to it } +
            (64..77).map { 3 to it }
        val pairs = externalLayoutPairs(native, mapOf(1 to 28, 2 to 35, 3 to 35))!!.toMap()
        assertEquals(1 to 28, pairs[1 to 28])
        assertEquals(2 to 1, pairs[2 to 29])
        assertEquals(2 to 35, pairs[2 to 63])
        assertEquals(3 to 1, pairs[3 to 64])
        assertEquals(3 to 14, pairs[3 to 77])
    }

    @Test fun mergedTwoSeasonLayoutMapsToCanonicalThreeSeasons() {
        // CEE-style reset numbering: S01 1..28, S02 1..49 (canonical S02+S03).
        val reset = (1..28).map { 1 to it } + (1..49).map { 2 to it }
        val resetPairs = externalLayoutPairs(reset, mapOf(1 to 28, 2 to 35, 3 to 35))!!.toMap()
        assertEquals(2 to 35, resetPairs[2 to 35])
        assertEquals(3 to 1, resetPairs[2 to 36])
        assertEquals(3 to 14, resetPairs[2 to 49])
        // Merged the other way: S01 1..63 (canonical S01+S02), S02 1..14.
        val mergedFirst = (1..63).map { 1 to it } + (1..14).map { 2 to it }
        val mergedPairs = externalLayoutPairs(mergedFirst, mapOf(1 to 28, 2 to 35, 3 to 35))!!.toMap()
        assertEquals(2 to 1, mergedPairs[1 to 29])
        assertEquals(3 to 14, mergedPairs[2 to 14])
    }

    @Test fun alreadyCorrectLayoutMapsToItself() {
        val native = (1..10).map { 1 to it } + (1..8).map { 2 to it }
        val pairs = externalLayoutPairs(native, mapOf(1 to 10, 2 to 12))!!.toMap()
        assertEquals(native.toSet(), pairs.keys)
        assertEquals(native.toSet(), pairs.values.toSet())
    }

    @Test fun unprovenLayoutsAreRejected() {
        // Single season spanning several canonical seasons: recut risk.
        assertNull(externalLayoutPairs((1..53).map { 1 to it }, mapOf(1 to 12, 2 to 26, 3 to 31)))
        // Native boundary not on a canonical boundary.
        val misaligned = (1..20).map { 1 to it } + (1..49).map { 2 to it }
        assertNull(externalLayoutPairs(misaligned, mapOf(1 to 28, 2 to 35, 3 to 35)))
        // Gap in numbering.
        val gap = (1..28).map { 1 to it } + listOf(2 to 1, 2 to 3)
        assertNull(externalLayoutPairs(gap, mapOf(1 to 28, 2 to 35, 3 to 35)))
        // More episodes than the canonical work has.
        val overlong = (1..28).map { 1 to it } + (1..80).map { 2 to it }
        assertNull(externalLayoutPairs(overlong, mapOf(1 to 28, 2 to 35, 3 to 35)))
    }

    @Test fun cumulativeLayoutPairsNeedCompleteSeasonsFromSeasonOne() {
        val native = (1..28).map { 1 to it } + (29..63).map { 2 to it } +
            (64..77).map { 3 to it }
        val pairs = cumulativeLayoutPairs(native)!!.toMap()
        assertEquals(3 to 14, pairs[3 to 77])
        assertNull(cumulativeLayoutPairs((64..77).map { 3 to it }))
        assertNull(cumulativeLayoutPairs(listOf(1 to 1, 1 to 3)))
    }
}
