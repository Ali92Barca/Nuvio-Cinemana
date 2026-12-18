package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.AddonSubtitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadSubtitlePickerTest {
    @Test fun arabicOnlyWhenNoExplicitFavorite() {
        assertEquals(listOf("ar"), downloadSubtitleLanguageTargets("none", null))
        assertEquals(listOf("ar"), downloadSubtitleLanguageTargets("device", "default"))
        assertEquals(listOf("ar"), downloadSubtitleLanguageTargets(null, "forced"))
    }

    @Test fun favoritesKeepSettingsOrder() {
        assertEquals(listOf("en", "ar"), downloadSubtitleLanguageTargets("en", "ar"))
        assertEquals(listOf("ar"), downloadSubtitleLanguageTargets("ar", "ar"))
        assertEquals(listOf("tr"), downloadSubtitleLanguageTargets("none", "tr"))
    }

    @Test fun filteringKeepsOnlyTargetsAndDedupes() {
        fun sub(id: String, lang: String, addon: String) = AddonSubtitle(
            id = id, url = "https://example.com/$id.srt", language = lang,
            display = "$lang • $addon", addonName = addon, addonId = addon,
        )
        val all = listOf(
            sub("1", "fr", "a"), sub("2", "ar", "a"), sub("2", "ar", "a"),
            sub("3", "en", "b"), sub("4", "ara", "b"),
        )
        val filtered = filterDownloadSubtitles(all, listOf("en", "ar"))
        assertEquals(listOf("3", "2", "4"), filtered.map { it.id })
        assertTrue(filterDownloadSubtitles(all, listOf("de")).isEmpty())
    }
}
