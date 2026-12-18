package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonManifestParser
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.watched.watchedItemKey
import com.nuvio.app.features.watching.application.WatchingState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobileCatalogIdentityTest {
    @Test fun nativeSeriesBadgeUsesImdbIdentityOnlyForCompletedSeries() {
        val item = MetaPreview("cinemana-series:1196261", "series", "Uzak Şehir", imdbId = "tt34063491")
        val episodeOnly = setOf(watchedItemKey("series", "tt34063491", 3, 12))
        assertFalse(WatchingState.isPosterWatched(episodeOnly, item))
        assertTrue(WatchingState.isPosterWatched(episodeOnly, item, setOf(watchedItemKey("series", "tt34063491"))))
    }

    @Test fun oldIptvManifestDeclaresSearchWithoutModernExtras() {
        val manifest = AddonManifestParser.parse("https://fixture.invalid/manifest.json", """
            {"id":"fixture","name":"Fixture","version":"1","types":["series"],"resources":["catalog","stream"],
             "catalogs":[{"id":"series","name":"IPTV","type":"series",
                          "extraSupported":["search","skip"],"extraRequired":["search"]}]}
        """.trimIndent())
        val filters = manifest.catalogs.single().extra
        assertTrue(filters.any { it.name == "search" && it.isRequired })
        assertTrue(filters.any { it.name == "skip" && !it.isRequired })
    }
}