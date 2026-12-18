package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.seriesPrimaryAction
import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watching.application.WatchingState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedIptvProgressTest {
    private val publicId = "tmdb:tv:313314"
    private val nativeId = "xt_s_fixture_violet_2"

    private fun entry(
        parentMetaId: String,
        season: Int,
        episode: Int,
        positionMs: Long = 190_000L,
        durationMs: Long = 2_400_000L,
        updatedMs: Long = 2L,
        isCompleted: Boolean = false,
        title: String = "Violet Night",
    ) = WatchProgressEntry(
        contentType = "series",
        parentMetaType = "series",
        parentMetaId = parentMetaId,
        videoId = "$parentMetaId:$season:$episode",
        title = title,
        seasonNumber = season,
        episodeNumber = episode,
        lastPositionMs = positionMs,
        durationMs = durationMs,
        lastUpdatedEpochMs = updatedMs,
        isCompleted = isCompleted,
    )

    @Test
    fun progressFromSourceAResumesInSourceB() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val sourceA = entry(publicId, 2, 1, positionMs = 345_000L, updatedMs = 10L)
        val resolvedInB = listOf(sourceA).resolveProgressForVideo(
            videoId = "$nativeId:1:1",
            parentMetaId = nativeId,
            seasonNumber = 1,
            episodeNumber = 1,
            parentMetaType = "series",
        )
        assertEquals(sourceA, resolvedInB)
        assertEquals(345_000L, resolvedInB?.lastPositionMs)
    }

    @Test
    fun progressFromSourceBResumesInSourceA() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val sourceB = entry(nativeId, 1, 1, positionMs = 512_000L, updatedMs = 20L)
        val resolvedInA = listOf(sourceB).resolveProgressForVideo(
            videoId = "$publicId:2:1",
            parentMetaId = publicId,
            seasonNumber = 2,
            episodeNumber = 1,
            parentMetaType = "series",
        )
        assertEquals(sourceB, resolvedInA)
        assertEquals(512_000L, resolvedInA?.lastPositionMs)
    }

    @Test
    fun markWatchedAndUnwatchedInASyncsWithB() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val epA = MetaVideo(id = "$publicId:2:1", title = "Ep 1", season = 2, episode = 1)
        val epB = MetaVideo(id = "$nativeId:1:1", title = "Ep 1", season = 1, episode = 1)

        val watchedKeysAfterMark = setOf(
            com.nuvio.app.features.watched.watchedItemKey("series", publicId, 2, 1),
        )
        assertTrue(WatchingState.isEpisodeWatched(watchedKeysAfterMark, "series", publicId, epA))
        assertTrue(WatchingState.isEpisodeWatched(watchedKeysAfterMark, "series", nativeId, epB))

        val watchedKeysAfterUnmark = emptySet<String>()
        assertFalse(WatchingState.isEpisodeWatched(watchedKeysAfterUnmark, "series", publicId, epA))
        assertFalse(WatchingState.isEpisodeWatched(watchedKeysAfterUnmark, "series", nativeId, epB))
    }

    @Test
    fun clearProgressFromAAlsoClearsBAndViceVersa() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val coordA = verifiedPlaybackCoordinate(publicId, 2, 1)
        val coordB = verifiedPlaybackCoordinate(nativeId, 1, 1)
        assertEquals(coordA, coordB)

        // Clearing by coordinate from A removes B's entry as well
        val entries = listOf(entry(nativeId, 1, 1, positionMs = 200_000L))
        val remainingAfterClearA = entries.filterNot {
            verifiedPlaybackCoordinate(it.parentMetaId, it.seasonNumber, it.episodeNumber) == coordA
        }
        assertTrue(remainingAfterClearA.isEmpty())

        // Clearing by coordinate from B removes A's entry as well
        val entriesA = listOf(entry(publicId, 2, 1, positionMs = 200_000L))
        val remainingAfterClearB = entriesA.filterNot {
            verifiedPlaybackCoordinate(it.parentMetaId, it.seasonNumber, it.episodeNumber) == coordB
        }
        assertTrue(remainingAfterClearB.isEmpty())
    }

    @Test
    fun continueWatchingDeduplicatesSharedEpisodeAndKeepsNewest() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val olderPublic = entry(publicId, 2, 1, positionMs = 120_000L, updatedMs = 1L)
        val newerNative = entry(nativeId, 1, 1, positionMs = 190_000L, updatedMs = 2L)

        val cw = listOf(olderPublic, newerNative).continueWatchingEntries()
        assertEquals(1, cw.size)
        assertEquals(newerNative.videoId, cw.single().videoId)
        assertEquals(190_000L, cw.single().lastPositionMs)
    }

    @Test
    fun nextEpisodeSelectsCorrectOrderAcrossSources() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val ep1 = MetaVideo(id = "$publicId:2:1", title = "Ep 1", season = 2, episode = 1)
        val ep2 = MetaVideo(id = "$publicId:2:2", title = "Ep 2", season = 2, episode = 2)
        val meta = MetaDetails(
            id = publicId,
            type = "series",
            name = "Violet Night",
            videos = listOf(ep1, ep2),
        )
        val completedNativeEp1 = entry(
            parentMetaId = nativeId,
            season = 1,
            episode = 1,
            positionMs = 2_350_000L,
            durationMs = 2_400_000L,
            updatedMs = 50L,
            isCompleted = true,
        )
        val watchedItems = listOf(
            WatchedItem(
                id = publicId,
                type = "series",
                season = 2,
                episode = 1,
                name = "Ep 1",
                markedAtEpochMs = 50L,
            ),
        )
        val resume = meta.seriesPrimaryAction(
            entries = listOf(completedNativeEp1),
            watchedItems = watchedItems,
            todayIsoDate = "2026-12-10",
        )
        assertEquals(ep2.id, resume?.videoId)
    }

    @Test
    fun differentSeasonOrEpisodeAndUnverifiedRoutesDoNotLink() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val unverifiedId = "xt_s_unverified_other_99"
        val unverifiedEntry = entry(unverifiedId, 1, 1, title = "Violet Night")

        // Same title, but unverified route -> must NOT resolve for publicId
        assertNull(
            listOf(unverifiedEntry).resolveProgressForVideo(
                videoId = "$publicId:2:1",
                parentMetaId = publicId,
                seasonNumber = 2,
                episodeNumber = 1,
                parentMetaType = "series",
            ),
        )

        // Different season on verified series -> must NOT match
        assertFalse(PlaybackWorkCoordinate(nativeId, 1, 1) in verifiedWatchedCoordinates(publicId, 1, 1))
        assertFalse(PlaybackWorkCoordinate(nativeId, 1, 1) in verifiedWatchedCoordinates(publicId, 2, 2))
    }

    @Test
    fun repositoryClearEpisodeProgressPersistsAndDoesNotReturnAfterReload() {
        VerifiedSeriesRoutes.learnVioletEpisode(publicId, 2, nativeId, 1, 2, 1)
        val before = entry(nativeId, 1, 1, positionMs = 400_000L, updatedMs = 100L)
        WatchProgressRepository.upsertPlaybackProgress(
            session = WatchProgressPlaybackSession(
                contentType = "series",
                parentMetaType = "series",
                parentMetaId = nativeId,
                videoId = "$nativeId:1:1",
                title = "Violet Night",
                seasonNumber = 1,
                episodeNumber = 1,
                profileId = 1,
            ),
            snapshot = PlayerPlaybackSnapshot(
                positionMs = 400_000L,
                durationMs = 2_400_000L,
                isPlaying = false,
            ),
            syncRemote = false,
        )
        assertEquals(400_000L, WatchProgressRepository.progressForVideo("$publicId:2:1", publicId, 2, 1, "series")?.lastPositionMs)

        WatchProgressRepository.clearEpisodeProgress(publicId, listOf(2 to 1))
        assertNull(WatchProgressRepository.progressForVideo("$publicId:2:1", publicId, 2, 1, "series"))
        assertNull(WatchProgressRepository.progressForVideo("$nativeId:1:1", nativeId, 1, 1, "series"))
    }

    @Test
    fun learnLinksImdbCatalogWithBetterStreamXtreamViaTmdb() {
        val imdbMeta = MetaDetails(
            id = "tt9988776",
            type = "series",
            name = "Sample Series",
            enrichmentTmdbId = 554433,
        )
        val xtreamMeta = MetaDetails(
            id = "xt_s_betterstream_101",
            type = "series",
            name = "Sample Series",
            enrichmentTmdbId = 554433,
            videos = listOf(MetaVideo(id = "xt_s_betterstream_101:1:1", title = "S01E01", season = 1, episode = 1)),
        )
        VerifiedSeriesRoutes.learn(imdbMeta)
        VerifiedSeriesRoutes.learn(xtreamMeta)

        val xtreamEntry = entry("xt_s_betterstream_101", 1, 1, positionMs = 250_000L, updatedMs = 99L)
        val resolvedInImdb = listOf(xtreamEntry).resolveProgressForVideo(
            videoId = "tt9988776:1:1",
            parentMetaId = "tt9988776",
            seasonNumber = 1,
            episodeNumber = 1,
            parentMetaType = "series",
        )
        assertEquals(250_000L, resolvedInImdb?.lastPositionMs)
    }

    @Test
    fun cinemanaSeriesWithImdbOnlyLinksCeeAndImdbProgress() {
        val meta = MetaDetails(
            id = "cinemana-series:700001",
            type = "series",
            name = "Identity Fixture",
            enrichmentImdbId = "tt7000001",
            videos = listOf(
                MetaVideo(id = "cinemana:700011", title = "S01E01", season = 1, episode = 1),
            ),
        )
        VerifiedSeriesRoutes.learn(meta)
        VerifiedSeriesRoutes.learnWork("cee:700002", "tt7000001", null)

        val nativeEntry = entry("cinemana-series:700001", 1, 1, positionMs = 321_000L)
        assertEquals(
            321_000L,
            listOf(nativeEntry).resolveProgressForVideo(
                videoId = "tt7000001:1:1",
                parentMetaId = "tt7000001",
                seasonNumber = 1,
                episodeNumber = 1,
                parentMetaType = "series",
            )?.lastPositionMs,
        )
        assertEquals(
            321_000L,
            listOf(nativeEntry).resolveProgressForVideo(
                videoId = "cee:700002:1:1",
                parentMetaId = "cee:700002",
                seasonNumber = 1,
                episodeNumber = 1,
                parentMetaType = "series",
            )?.lastPositionMs,
        )
        assertTrue(
            PlaybackWorkCoordinate("cinemana-series:700001", 1, 1) in
                verifiedWatchedCoordinates("cee:700002", 1, 1),
        )
    }

    @Test
    fun ceeSeriesWithTmdbAndImdbLinksBothPublicIdentities() {
        val meta = MetaDetails(
            id = "cee:700003",
            type = "series",
            name = "Identity Fixture Two",
            enrichmentTmdbId = 700003,
            enrichmentImdbId = "tt7000003",
            videos = listOf(
                MetaVideo(id = "cee:700003:2:4", title = "S02E04", season = 2, episode = 4),
            ),
        )
        VerifiedSeriesRoutes.learn(meta)

        val tmdbEntry = entry("tmdb:tv:700003", 2, 4, positionMs = 432_000L)
        assertEquals(
            432_000L,
            listOf(tmdbEntry).resolveProgressForVideo(
                videoId = "tt7000003:2:4",
                parentMetaId = "tt7000003",
                seasonNumber = 2,
                episodeNumber = 4,
                parentMetaType = "series",
            )?.lastPositionMs,
        )
        assertEquals(
            PlaybackWorkCoordinate("tt7000003", 2, 4),
            verifiedPlaybackCoordinate("cee:700003", 2, 4),
        )
    }

    @Test
    fun conflictingSeriesIdentityDoesNotMergeHistories() {
        VerifiedSeriesRoutes.learnWork("cinemana-series:700004", "tt7000004", null)
        VerifiedSeriesRoutes.learnWork("cinemana-series:700004", "tt7000005", null)
        assertEquals(
            PlaybackWorkCoordinate("tt7000004", 1, 1),
            verifiedPlaybackCoordinate("cinemana-series:700004", 1, 1),
        )
    }

    @Test
    fun violetNightWholeIptvAndSplitNuvioPartShareOneContinueWatchingRecord() {
        val betterStreamWhole = MetaDetails(
            id = "xt_s_betterstream_violet_whole",
            type = "series",
            name = "ليل البنفسج",
            videos = listOf(
                MetaVideo(id = "xt_s_betterstream_violet_whole:1:1", title = "S01E01", season = 1, episode = 1),
                MetaVideo(id = "xt_s_betterstream_violet_whole:2:1", title = "S02E01", season = 2, episode = 1),
            ),
        )
        val nuvioPartTwo = MetaDetails(
            id = "tmdb:338743",
            type = "series",
            name = "ليل البنفسج 2",
            enrichmentTmdbId = 338743,
            videos = listOf(
                MetaVideo(id = "tmdb:338743:1:1", title = "S01E01", season = 1, episode = 1),
            ),
        )
        VerifiedSeriesRoutes.learn(betterStreamWhole)
        VerifiedSeriesRoutes.learn(nuvioPartTwo)

        val iptvEntry = entry(
            "xt_s_betterstream_violet_whole", 2, 1,
            positionMs = 500_000L, updatedMs = 20L, title = "ليل البنفسج",
        )
        val nuvioEntry = entry(
            "tmdb:338743", 1, 1,
            positionMs = 300_000L, updatedMs = 10L, title = "ليل البنفسج 2",
        )
        assertEquals(
            verifiedPlaybackCoordinate(iptvEntry.parentMetaId, 2, 1),
            verifiedPlaybackCoordinate(nuvioEntry.parentMetaId, 1, 1),
        )
        val continueWatching = listOf(nuvioEntry, iptvEntry).continueWatchingEntries()
        assertEquals(1, continueWatching.size)
        assertEquals(iptvEntry.videoId, continueWatching.single().videoId)
    }

    @Test
    fun ghostVodArTrSCumulativeNumberingSharesProgressCheckmarkAndContinueWatching() {
        // GhostVod meta as Ali sees it: edition prefix, no public id in the
        // title record, cumulative numbering S03E77 = canonical S03E14.
        val videos = buildList {
            for (episode in 1..28) add(MetaVideo(
                id = "ghostvod_series_27735_0:1:$episode",
                title = "S01E$episode", season = 1, episode = episode,
            ))
            for (episode in 29..63) add(MetaVideo(
                id = "ghostvod_series_27735_0:2:$episode",
                title = "S02E$episode", season = 2, episode = episode,
            ))
            for (episode in 64..77) add(MetaVideo(
                id = "ghostvod_series_27735_0:3:$episode",
                title = "Uzak Şehir - S03E$episode", season = 3, episode = episode,
            ))
        }
        VerifiedSeriesRoutes.learn(
            MetaDetails(
                id = "ghostvod_series_27735_0",
                type = "series",
                name = "AR-TR-S – Uzak Şehir (2024)",
                videos = videos,
            ),
        )
        assertEquals(
            verifiedPlaybackCoordinate("tt34063491", 3, 14),
            verifiedPlaybackCoordinate("ghostvod_series_27735_0", 3, 77),
        )
        assertEquals(
            verifiedPlaybackCoordinate("cinemana-series:1196261", 3, 14),
            verifiedPlaybackCoordinate("ghostvod_series_27735_0", 3, 77),
        )

        // Progress recorded in GhostVod resumes in Nuvio, and vice versa.
        val ghostEntry = entry(
            "ghostvod_series_27735_0", 3, 77,
            positionMs = 777_000L, updatedMs = 30L, title = "AR-TR-S – Uzak Şehir (2024)",
        )
        assertEquals(
            777_000L,
            listOf(ghostEntry).resolveProgressForVideo(
                videoId = "tt34063491:3:14",
                parentMetaId = "tt34063491",
                seasonNumber = 3,
                episodeNumber = 14,
                parentMetaType = "series",
            )?.lastPositionMs,
        )
        val nuvioEntry = entry(
            "tt34063491", 3, 14,
            positionMs = 555_000L, updatedMs = 20L, title = "المدينة البعيدة",
        )
        assertEquals(
            555_000L,
            listOf(nuvioEntry).resolveProgressForVideo(
                videoId = "ghostvod_series_27735_0:3:77",
                parentMetaId = "ghostvod_series_27735_0",
                seasonNumber = 3,
                episodeNumber = 77,
                parentMetaType = "series",
            )?.lastPositionMs,
        )

        // Duplicate Continue Watching records merge to the newest one.
        val continueWatching = listOf(nuvioEntry, ghostEntry).continueWatchingEntries()
        assertEquals(1, continueWatching.size)
        assertEquals(ghostEntry.videoId, continueWatching.single().videoId)

        // Watched checkmark is shared in both directions.
        val ghostVideo = MetaVideo(
            id = "ghostvod_series_27735_0:3:77",
            title = "Uzak Şehir - S03E77", season = 3, episode = 77,
        )
        val nuvioVideo = MetaVideo(
            id = "tt34063491:3:14", title = "S03E14", season = 3, episode = 14,
        )
        val markedInNuvio = setOf(
            com.nuvio.app.features.watched.watchedItemKey("series", "tt34063491", 3, 14),
        )
        assertTrue(
            WatchingState.isEpisodeWatched(
                markedInNuvio, "series", "ghostvod_series_27735_0", ghostVideo,
            ),
        )
        val markedInGhost = setOf(
            com.nuvio.app.features.watched.watchedItemKey(
                "series", "ghostvod_series_27735_0", 3, 77,
            ),
        )
        assertTrue(
            WatchingState.isEpisodeWatched(markedInGhost, "series", "tt34063491", nuvioVideo),
        )
    }

    @Test
    fun ceeMergedSeasonLayoutRoutesNativeProgressToCanonicalIdentity() {
        // CEE 2-season numbering learned on entering details: native S02E49
        // is canonical S03E14, including progress recorded before the fix.
        val pairs = buildList {
            for (episode in 1..28) add((1 to episode) to (1 to episode))
            for (episode in 1..49) {
                add(
                    (2 to episode) to
                        if (episode <= 35) (2 to episode) else (3 to episode - 35),
                )
            }
        }
        VerifiedSeriesRoutes.learnExternalLayout("cee:1196261", "tt34063491", 274556, pairs)
        assertEquals(
            verifiedPlaybackCoordinate("tt34063491", 3, 14),
            verifiedPlaybackCoordinate("cee:1196261", 2, 49),
        )
        assertEquals(
            verifiedPlaybackCoordinate("ghostvod_series_27735_0", 3, 77),
            verifiedPlaybackCoordinate("cee:1196261", 2, 49),
        )
        val ceeEntry = entry(
            "cee:1196261", 2, 49,
            positionMs = 444_000L, updatedMs = 40L, title = "المدينة البعيدة",
        )
        assertEquals(
            444_000L,
            listOf(ceeEntry).resolveProgressForVideo(
                videoId = "tt34063491:3:14",
                parentMetaId = "tt34063491",
                seasonNumber = 3,
                episodeNumber = 14,
                parentMetaType = "series",
            )?.lastPositionMs,
        )
        assertTrue(
            PlaybackWorkCoordinate("cee:1196261", 2, 49) in
                verifiedWatchedCoordinates("tt34063491", 3, 14),
        )
    }
}
