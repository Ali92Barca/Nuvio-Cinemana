package com.nuvio.app.features.search

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.home.MetaPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SearchSeriesAvailabilityTest {
    private fun preview(id: String, title: String = "مناعة", year: String? = "2026") =
        MetaPreview(id = id, type = "series", name = title, releaseInfo = year)

    @Test fun sameIdTitleAndYearAreRequired() {
        val native = preview("cinemana-series:123")
        assertTrue(SearchSeriesAvailability.sameSeries(native, preview("cee:123")))
        assertFalse(SearchSeriesAvailability.sameSeries(native, preview("cee:124")))
        assertFalse(SearchSeriesAvailability.sameSeries(native, preview("cee:123", year = "2025")))
        // Missing year on one side still matches on id+title+edition.
        assertTrue(SearchSeriesAvailability.sameSeries(native, preview("cee:123", year = null)))
        assertFalse(SearchSeriesAvailability.sameSeries(native, preview("cee:123", title = "مسلسل آخر")))
    }

    @Test fun haAndTaMarbutaTitlesMatch() {
        assertTrue(
            SearchSeriesAvailability.sameSeries(
                preview("cinemana-series:123", title = "مناعه"),
                preview("cee:123", title = "مناعة"),
            ),
        )
    }

    @Test fun differentEditionsStayVisible() {
        assertFalse(
            SearchSeriesAvailability.sameSeries(
                preview("cinemana-series:123", title = "مناعة مدبلجة"),
                preview("cee:123", title = "مناعة مترجمة"),
            ),
        )
    }

    private fun response(status: Int, body: String = "") =
        RawHttpResponse(status = status, statusText = "", url = "", body = body, headers = emptyMap())

    private val episodesJson = """
        [{"nb":"1001","rootSeries":"123","season":"1","episodeNummer":"1"},
         {"nb":"1002","rootSeries":"123","season":"1","episodeNummer":"2"}]
    """.trimIndent()

    private fun fakeFetch(cinemanaStatus: Int, episodes: String = episodesJson): suspend (String) -> RawHttpResponse =
        { url ->
            when {
                "cee.buzz" in url && "videoSeason" in url -> response(200, episodes)
                "cee.buzz" in url -> response(200, """[{"videoUrl":"https://cdn.example/ep.mp4"}]""")
                else -> response(cinemanaStatus)
            }
        }

    @Test fun hidesOnlyWhenCinemanaConfirmedGoneAndCeePlayable() = runBlocking {
        val native = preview("cinemana-series:123")
        val cee = preview("cee:123")
        assertTrue(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(404)))
        assertTrue(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(410)))
        // Transient/unknown Cinemana failures keep the result visible.
        assertFalse(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(200)))
        assertFalse(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(500)))
        assertFalse(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(403)))
    }

    @Test fun emptyOrSingleCeeEpisodeListKeepsCinemanaVisible() = runBlocking {
        val native = preview("cinemana-series:123")
        val cee = preview("cee:123")
        assertFalse(SearchSeriesAvailability.shouldHide(native, cee, fakeFetch(404, episodes = "[]")))
        assertFalse(
            SearchSeriesAvailability.shouldHide(
                native, cee,
                fakeFetch(404, episodes = """[{"nb":"1001","rootSeries":"123","season":"1","episodeNummer":"1"}]"""),
            ),
        )
    }

    @Test fun realCeeEscapedStreamUrlsConfirmPlayableAlternate() = runBlocking {
        // Shape of the live «مناعة» responses: CEE videoSeason lists the root
        // episode with rootSeries "0", and transcoddedFiles escapes slashes in
        // videoUrl ("https:\/\/cdn.cee.buzz\/..."). Cinemana answers 400 for
        // both allVideoInfo and videoSeason. This must hide the Cinemana row.
        val native = preview("cinemana-series:1365884")
        val cee = preview("cee:1365884")
        val realEpisodes = """
            [{"nb":"1365884","rootSeries":"0","season":"1","episodeNummer":"1"},
             {"nb":"1365887","rootSeries":"1365884","season":"1","episodeNummer":"2"}]
        """.trimIndent()
        val fetch: suspend (String) -> RawHttpResponse = { url ->
            when {
                "cee.buzz" in url && "videoSeason" in url -> response(200, realEpisodes)
                "cee.buzz" in url -> response(
                    200,
                    """[{"videoUrl":"https:\/\/cdn.cee.buzz\/vascinc2-24-mp4\/video.mp4?Expires=1"}]""",
                )
                else -> response(400)
            }
        }
        assertTrue(SearchSeriesAvailability.shouldHide(native, cee, fetch))

        // A non-http(s) stream URL still does not confirm the alternate.
        val unplayable: suspend (String) -> RawHttpResponse = { url ->
            when {
                "cee.buzz" in url && "videoSeason" in url -> response(200, realEpisodes)
                "cee.buzz" in url -> response(200, """[{"videoUrl":"ftp:\/\/cdn.example\/ep.mp4"}]""")
                else -> response(400)
            }
        }
        assertFalse(SearchSeriesAvailability.shouldHide(native, cee, unplayable))
    }

    @Test fun ceeBuzz502FallsBackToShabakatyHost() = runBlocking {
        val native = preview("cinemana-series:123")
        val cee = preview("cee:123")
        val fetch: suspend (String) -> RawHttpResponse = { url ->
            when {
                "cee.buzz" in url && "videoSeason" in url -> response(200, episodesJson)
                "cee.buzz" in url -> response(502)
                "transcoddedFiles" in url ->
                    response(200, """[{"videoUrl":"https://cdn.example/ep.mp4"}]""")
                else -> response(400)
            }
        }
        assertTrue(SearchSeriesAvailability.shouldHide(native, cee, fetch))
    }

    @Test fun networkFailureKeepsCinemanaVisible() = runBlocking {
        val native = preview("cinemana-series:123")
        val cee = preview("cee:123")
        assertFalse(
            SearchSeriesAvailability.shouldHide(native, cee) { throw RuntimeException("offline") },
        )
    }
}

class ArabicSearchVariantsTest {
    @Test fun taMarbutaAndHaBothExpand() {
        assertEquals(listOf("مناعة", "مناعه"), arabicSearchVariants("مناعة"))
        assertEquals(listOf("مناعه", "مناعة"), arabicSearchVariants("مناعه"))
    }

    @Test fun nonArabicQueryUnchanged() {
        assertEquals(listOf("Violet Night"), arabicSearchVariants("Violet Night"))
        assertEquals(emptyList(), arabicSearchVariants("  "))
    }

    @Test fun normalizationFoldsVariants() {
        assertEquals(normalizeArabicSearchText("مناعة"), normalizeArabicSearchText("مناعه"))
        assertEquals(normalizeArabicSearchText("إلى"), normalizeArabicSearchText("الي"))
    }
}
