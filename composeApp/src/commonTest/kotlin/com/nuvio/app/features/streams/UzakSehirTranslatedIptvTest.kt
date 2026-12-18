package com.nuvio.app.features.streams

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UzakSehirTranslatedIptvTest {
    private fun season(season: Int, numbers: IntRange) = numbers.map { number ->
        buildJsonObject {
            put("season", season)
            put("episode", number)
            put("id", "native-$season-$number")
        }
    }

    @Test fun episode12UsesSeasonPositionForBothNumberingSchemes() {
        assertEquals("native-3-12", translatedUzakSehirEpisodeId(season(3, 1..12), 3, 12))
        val cumulative = season(1, 1..28) + season(2, 29..63) + season(3, 64..75)
        assertEquals("native-3-75", translatedUzakSehirEpisodeId(cumulative.reversed(), 3, 12))
    }

    @Test fun televisionEditionPrefixIdentifiesTurkishSubtitles() {
        assertEquals(true, translatedLabel.containsMatchIn("AR|TR|S - Uzak Şehir"))
        assertEquals(true, translatedLabel.containsMatchIn("المدينة البعيدة مترجمة"))
        assertEquals(false, translatedLabel.containsMatchIn("AR|TR|D - Uzak Şehir"))
    }
    @Test fun verifiedTvRangesCoverAllThreeSeasons() {
        val native = "xt_s_juxzgf_27735"
        assertEquals("$native:1:28", verifiedUzakSehirEpisode(native, 1, 28))
        assertEquals("$native:2:29", verifiedUzakSehirEpisode(native, 2, 1))
        assertEquals("$native:2:63", verifiedUzakSehirEpisode(native, 2, 35))
        assertEquals("$native:3:75", verifiedUzakSehirEpisode(native, 3, 12))
        // Canonical S03E14 is native S03E77; the verified ranges grow as
        // episodes air, for GhostVod as well as Better Stream.
        assertEquals("$native:3:77", verifiedUzakSehirEpisode(native, 3, 14))
        assertEquals(
            "ghostvod_series_27735_0:3:77",
            verifiedUzakSehirEpisode("ghostvod_series_27735_0", 3, 14),
        )
    }
    @Test fun absentOrAmbiguousEpisodeDoesNotFallBackToAnotherUpload() {
        assertNull(translatedUzakSehirEpisodeId(season(3, 1..11), 3, 12))
        assertNull(translatedUzakSehirEpisodeId(season(3, 1..12) + season(3, 12..12), 3, 12))
        assertNull(translatedUzakSehirEpisodeId(season(3, 66..77), 3, 12))
    }
}