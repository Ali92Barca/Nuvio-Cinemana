package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerifiedPlaybackIdentityTest {
    @Test fun sameEpisodeMatchesNuvioCinemanaAndVerifiedIptvCoordinates() {
        val canonical = verifiedPlaybackCoordinate("tt34063491", 3, 12)
        assertEquals(canonical, verifiedPlaybackCoordinate("cinemana-series:1196261", 3, 12))
        assertEquals(canonical, verifiedPlaybackCoordinate("tmdb:tv:274556", 3, 12))
        assertEquals(canonical, verifiedPlaybackCoordinate("xt_s_juxzgf_27735", 3, 75))
        assertEquals(canonical, verifiedPlaybackCoordinate("ghostvod_series_27735_0", 3, 75))
    }

    @Test fun ghostVodS03E77IsCanonicalS03E14AndSharesWatchedAliases() {
        assertEquals(
            verifiedPlaybackCoordinate("tt34063491", 3, 14),
            verifiedPlaybackCoordinate("ghostvod_series_27735_0", 3, 77),
        )
        assertEquals(
            verifiedPlaybackCoordinate("tt34063491", 3, 14),
            verifiedPlaybackCoordinate("xt_s_juxzgf_27735", 3, 77),
        )
        assertTrue(
            PlaybackWorkCoordinate("ghostvod_series_27735_0", 3, 77) in
                verifiedWatchedCoordinates("tt34063491", 3, 14),
        )
        assertTrue(
            PlaybackWorkCoordinate("tt34063491", 3, 14) in
                verifiedWatchedCoordinates("ghostvod_series_27735_0", 3, 77),
        )
    }

    @Test fun unmatchedIptvRoutesStayIndependent() {
        val canonical = verifiedPlaybackCoordinate("tt34063491", 3, 12)
        assertFalse(canonical == verifiedPlaybackCoordinate("xt_s_juxzgf_27735", 3, 77))
        assertFalse(canonical == verifiedPlaybackCoordinate("xt_s_other_27735", 3, 75))
        assertTrue(PlaybackWorkCoordinate("xt_s_juxzgf_27735", 3, 75) in
            verifiedWatchedCoordinates("cinemana-series:1196261", 3, 12))
    }

    @Test fun continueWatchingShowsOnlyNewestVerifiedSource() {
        val older = WatchProgressEntry(
            contentType = "series", parentMetaType = "series", parentMetaId = "cinemana-series:1196261",
            videoId = "cinemana:3068990", title = "Uzak Şehir", seasonNumber = 3, episodeNumber = 12,
            lastPositionMs = 100_000, durationMs = 1_000_000, lastUpdatedEpochMs = 1, isCompleted = false,
        )
        val newer = older.copy(
            parentMetaId = "xt_s_juxzgf_27735", videoId = "xt_s_juxzgf_27735:3:75",
            episodeNumber = 75, lastUpdatedEpochMs = 2,
        )
        assertEquals(newer.videoId, listOf(older, newer).continueWatchingEntries().single().videoId)
        assertEquals(newer.videoId, listOf(older, newer).profileContinueWatchingEntries().single().videoId)
    }

    @Test fun movieWatchedKeyMatchesVerifiedCeeCinemanaAndNuvioIds() {
        val imdb = "tt9000241"
        VerifiedMovieAliases.remember("cee:9000241", imdb, 9000241)
        VerifiedMovieAliases.remember("cinemana:9000241", imdb)
        val watched = com.nuvio.app.features.watched.watchedItemKey("movie", "tmdb:9000241")
        for (id in listOf("cee:9000241", "cinemana:9000241", imdb)) {
            assertTrue(watched in com.nuvio.app.features.watched.watchedItemKeys("movie", id))
        }
        assertFalse(verifiedWatchedCoordinates("tmdb:9000241", null, null).any { it.id == imdb })
    }

    @Test fun downloadedMovieResumesProgressSavedFromNuvio() {
        val imdb = "tt9000242"
        VerifiedMovieAliases.remember("cee:9000242", imdb, 9000242)
        val streamed = WatchProgressEntry(
            contentType = "movie", parentMetaType = "movie", parentMetaId = "tmdb:9000242",
            videoId = imdb, title = "Movie", lastPositionMs = 180_000,
            durationMs = 2_000_000, lastUpdatedEpochMs = 10, isCompleted = false,
        )
        val rows = listOf(streamed)
        val match = rows.resolveProgressForVideo("local-file-id", "cee:9000242", parentMetaType = "movie")
        assertEquals(180_000L, match?.lastPositionMs)
        val download = streamed.copy(parentMetaId = "cee:9000242", videoId = "local-file-id")
        assertEquals(streamed.resolvedProgressKey(), rows.resolveIdentityForUpsert(download).resolvedProgressKey())
    }

    @Test fun movieTmdbOnlyIdentityUpgradesToImdb() {
        VerifiedMovieAliases.remember("cee:700006", null, 700006)
        assertEquals("tmdb:movie:700006", VerifiedMovieAliases.canonical("cee:700006"))
        VerifiedMovieAliases.rememberPublic("tt7000006", 700006)
        VerifiedMovieAliases.remember("cinemana:700006", "tt7000006")
        assertEquals("tt7000006", VerifiedMovieAliases.canonical("cee:700006"))
        assertTrue("cinemana:700006" in VerifiedMovieAliases.aliases("tmdb:700006"))
        assertTrue(
            PlaybackWorkCoordinate("cee:700006", null, null) in
                verifiedWatchedCoordinates("tt7000006", null, null, movie = true),
        )
    }

    @Test fun xtreamMovieResumesImdbProgress() {
        VerifiedMovieAliases.remember("xt_v_fixture_700007", "tt7000007")
        val streamed = WatchProgressEntry(
            contentType = "movie", parentMetaType = "movie", parentMetaId = "tt7000007",
            videoId = "tt7000007", title = "Movie", lastPositionMs = 246_000,
            durationMs = 2_000_000, lastUpdatedEpochMs = 10, isCompleted = false,
        )
        val match = listOf(streamed).resolveProgressForVideo(
            videoId = "xt_v_fixture_700007",
            parentMetaId = "xt_v_fixture_700007",
            parentMetaType = "movie",
        )
        assertEquals(246_000L, match?.lastPositionMs)
    }
}
