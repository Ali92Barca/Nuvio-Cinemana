package com.nuvio.android.cee

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CeeResourcesTest {
    @Test fun discoverRequestsTheNextPageEvenWhenMultipleRowsShareASeriesRoot() = runBlocking {
        val paths = mutableListOf<String>()
        val resources = CeeResources(CeeClient {
            paths += it
            """[{"nb":"80","rootSeries":"5","en_title":"Show"},{"nb":"81","rootSeries":"5","en_title":"Show"}]"""
        })
        val base = "https://cee.nuvio.invalid"
        val first = JSONObject(resources.handle("$base/catalog/series/cee-discover-series/genre=Drama.json")!!)
        assertEquals(1, first.getJSONArray("metas").length())
        assertEquals("cee:5", first.getJSONArray("metas").getJSONObject(0).getString("id"))
        val cursor = first.getInt("nextSkip")
        resources.handle("$base/catalog/series/cee-discover-series/genre=Drama&skip=$cursor.json")
        assertTrue(paths.last().contains("offset=30"))
        assertNull(resources.handle("https://other.invalid/manifest.json"))
    }

    @Test fun homeCatalogPreservesMixedContentAndAdvancesOneProviderPage() = runBlocking {
        val requests = mutableListOf<String>()
        val resources = CeeResources(CeeClient { url ->
            requests += url
            if ("/videoGroups/" in url) {
                """{"groups":[{"groupsID":"9","title":"Mixed","content":[{"kind":1},{"kind":2}]}]}"""
            } else {
                """[{"nb":"11","kind":1,"en_title":"Movie"},{"nb":"22","kind":2,"en_title":"Series"}]"""
            }
        })
        val base = "https://cee.nuvio.invalid"
        val catalog = JSONObject(resources.handle("$base/manifest.json")!!).getJSONArray("catalogs").getJSONObject(0)
        assertEquals("cee-home-9", catalog.getString("id"))
        val page = JSONObject(resources.handle("$base/catalog/movie/cee-home-9.json")!!)
        val items = page.getJSONArray("metas")
        assertEquals("movie", items.getJSONObject(0).getString("type"))
        assertEquals("series", items.getJSONObject(1).getString("type"))
        val next = page.getInt("nextSkip")
        resources.handle("$base/catalog/movie/cee-home-9/skip=$next.json")
        assertTrue(requests.last().endsWith("/page/1"))
    }

    @Test fun externalFilmUsesTheMatchingCeeVideoAndRejectsAnotherImdbId() = runBlocking {
        val requests = mutableListOf<String>()
        val client = CeeClient { url ->
            requests += url
            when {
                "AdvancedSearch" in url -> """
                    [{"nb":"11","kind":1,"en_title":"Example","year":"2024","imdbUrlRef":"tt999"},
                     {"nb":"22","kind":1,"en_title":"Example","year":"2024","imdbUrlRef":"tt123"}]
                """.trimIndent()
                "/transcoddedFiles/id/22" in url -> """[{"videoUrl":"https://cdn.example/movie.mp4","resolution":"1080p"}]"""
                else -> "{}"
            }
        }
        val resources = CeeResources(client) { id, _ ->
            CeeResolver.Query(id, null, "Example", 2024, "movie")
        }
        val result = JSONObject(resources.handle("https://cee.nuvio.invalid/stream/movie/tt123.json")!!)
        assertEquals("https://cdn.example/movie.mp4", result.getJSONArray("streams").getJSONObject(0).getString("url"))
        assertTrue(requests.none { "/transcoddedFiles/id/11" in it })
    }

    @Test fun externalSeriesUsesTheVerifiedSeasonLayoutAndRefusesUnknownLayout() = runBlocking {
        val client = CeeClient { url ->
            when {
                "AdvancedSearch" in url -> """[{"nb":"10","kind":2,"en_title":"Example","year":"2024","imdbUrlRef":"tt123"}]"""
                "/videoSeason/id/10" in url -> """
                    [{"nb":"11","rootSeries":"10","season":1,"episodeNummer":1},
                     {"nb":"22","rootSeries":"10","season":1,"episodeNummer":2}]
                """.trimIndent()
                "/transcoddedFiles/id/22" in url -> """[{"videoUrl":"https://cdn.example/episode.mp4","resolution":"720p"}]"""
                else -> "{}"
            }
        }
        val url = "https://cee.nuvio.invalid/stream/series/tt123:2:1.json"
        fun resources(counts: Map<Int, Int>) = CeeResources(client) { id, _ ->
            CeeResolver.Query(id, null, "Example", 2024, "series", counts)
        }
        val verified = JSONObject(resources(mapOf(1 to 1, 2 to 1)).handle(url)!!)
        assertEquals("https://cdn.example/episode.mp4", verified.getJSONArray("streams").getJSONObject(0).getString("url"))
        val unknown = JSONObject(resources(emptyMap()).handle(url)!!)
        assertEquals(0, unknown.getJSONArray("streams").length())
    }

    @Test fun cutTimingIsBoundToTheSameCeeVideoAndStreamUrl() = runBlocking {
        val url = "https://cdn.example/episode.mp4"
        val timings = mutableMapOf<String, String>()
        fun resources(infoId: String) = CeeResources(
            client = CeeClient { request ->
                when {
                    "/allVideoInfo/id/" in request -> """{"nb":"$infoId","duration":1200,"skippingDurations":{"start":[10],"end":[20]}}"""
                    "/transcoddedFiles/id/" in request -> """[{"videoUrl":"$url","resolution":"720p"}]"""
                    else -> "{}"
                }
            },
            onSceneTiming = { streamUrl, timing -> timings[streamUrl] = timing.videoId },
        )
        val route = "https://cee.nuvio.invalid/stream/movie/cee:22.json"
        val wrong = JSONObject(resources("99").handle(route)!!).getJSONArray("streams").getJSONObject(0)
        assertTrue(timings.isEmpty())
        assertTrue(wrong.isNull("sceneSkipData"))
        val stream = JSONObject(resources("22").handle(route)!!).getJSONArray("streams").getJSONObject(0)
        assertEquals(mapOf(url to "22"), timings)
        assertEquals("22", JSONObject(stream.getString("sceneSkipData")).getString("videoId"))
    }

    @Test fun cinemanaCrossSourceRequiresComparableEpisodeDuration() = runBlocking {
        var duration = 2400
        val client = CeeClient { url ->
            when {
                "AdvancedSearch" in url -> """[{"nb":"10","kind":2,"en_title":"Example","year":"2024","imdbUrlRef":"tt123"}]"""
                "/videoSeason/id/10" in url -> """[{"nb":"22","rootSeries":"10","season":2,"episodeNummer":3}]"""
                "/allVideoInfo/id/22" in url -> """{"nb":"22","duration":$duration}"""
                "/transcoddedFiles/id/22" in url -> """[{"videoUrl":"https://cdn.example/episode.mp4","resolution":"720p"}]"""
                else -> "{}"
            }
        }
        val resources = CeeResources(client, cinemanaEpisode = { root, season, episode ->
            assertEquals(Triple("50", 2, 3), Triple(root, season, episode))
            CeeCinemanaEpisode(CeeResolver.Query("tt123", null, "Example", 2024, "series"), 2400.0)
        })
        val url = "https://cee.nuvio.invalid/stream/series/cinemana-series:50:2:3.json"
        assertEquals(1, JSONObject(resources.handle(url)!!).getJSONArray("streams").length())
        duration = 1000
        assertEquals(0, JSONObject(resources.handle(url)!!).getJSONArray("streams").length())
    }

    @Test fun ceeDetailsConvertTwoSeasonsToCanonicalThreeAndTeachIdentity() = runBlocking {
        val nativeEpisodes = (1..28).map { CeeClient.Episode((1000 + it).toString(), 1, it) } +
            (1..49).map { CeeClient.Episode((2000 + it).toString(), 2, it) }
        val rows = nativeEpisodes.joinToString(",") {
            """{"nb":"${it.videoId}","rootSeries":"10","season":${it.season},"episodeNummer":${it.episode}}"""
        }
        val client = CeeClient { url ->
            when {
                "/allVideoInfo/id/10" in url ->
                    """{"nb":"10","kind":2,"en_title":"Uzak Sehir","ar_title":"المدينة البعيدة","year":"2024","imdbUrlRef":"tt34063491"}"""
                "/videoSeason/id/10" in url -> "[$rows]"
                "/transcoddedFiles/id/2049" in url ->
                    """[{"videoUrl":"https://cdn.example/s03e14.mp4","resolution":"720p"}]"""
                else -> "{}"
            }
        }
        var taught: List<Pair<Pair<Int, Int>, Pair<Int, Int>>> = emptyList()
        val resources = CeeResources(
            client = client,
            detailsLayout = { _, episodes ->
                CeeDetailsLayout(
                    tmdbId = 274556,
                    episodes = mapSharedEpisodes(episodes, mapOf(1 to 28, 2 to 35, 3 to 35), "tr")!!,
                )
            },
            onEpisodeLayout = { _, _, _, pairs -> taught = pairs },
        )
        val meta = JSONObject(
            resources.handle("https://cee.nuvio.invalid/meta/series/cee:10.json")!!,
        ).getJSONObject("meta")
        assertEquals(274556, meta.getInt("moviedb_id"))
        val videos = meta.getJSONArray("videos")
        assertEquals(77, videos.length())
        val seasons = (0 until videos.length()).map { videos.getJSONObject(it).getInt("season") }
        assertEquals(setOf(1, 2, 3), seasons.toSet())
        val last = videos.getJSONObject(videos.length() - 1)
        // Canonical identity fields, native coordinates in the playback id.
        assertEquals(3, last.getInt("season"))
        assertEquals(14, last.getInt("episode"))
        assertEquals("cee:10:2:49", last.getString("id"))
        assertEquals((2 to 49) to (3 to 14), taught.last())

        // Playback builds stream ids from canonical fields: cee:10:3:14 must
        // resolve to the native S02E49 video, as must the native id itself.
        val canonical = JSONObject(
            resources.handle("https://cee.nuvio.invalid/stream/series/cee:10:3:14.json")!!,
        )
        assertEquals(
            "https://cdn.example/s03e14.mp4",
            canonical.getJSONArray("streams").getJSONObject(0).getString("url"),
        )
        val native = JSONObject(
            resources.handle("https://cee.nuvio.invalid/stream/series/cee:10:2:49.json")!!,
        )
        assertEquals(
            "https://cdn.example/s03e14.mp4",
            native.getJSONArray("streams").getJSONObject(0).getString("url"),
        )
    }
}
