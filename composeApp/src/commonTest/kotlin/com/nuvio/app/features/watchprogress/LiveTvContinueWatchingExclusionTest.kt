package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.player.PlayerPlaybackSnapshot
import com.nuvio.app.features.tracking.WatchProgressSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveTvContinueWatchingExclusionTest {

    private fun liveEntry() = WatchProgressEntry(
        contentType = "live-tv",
        parentMetaType = "live-tv",
        parentMetaId = "xtream-4242",
        videoId = "xtream-4242",
        title = "Channel",
        lastPositionMs = 120_000L,
        durationMs = 0L,
        lastUpdatedEpochMs = 10L,
        providerAddonId = "live-tv",
    )

    private fun movieEntry() = WatchProgressEntry(
        contentType = "movie",
        parentMetaType = "movie",
        parentMetaId = "tt1234567",
        videoId = "tt1234567",
        title = "Movie",
        lastPositionMs = 120_000L,
        durationMs = 3_600_000L,
        lastUpdatedEpochMs = 11L,
    )

    @Test
    fun liveTvEntryNeverAppearsInContinueWatching() {
        val entries = listOf(liveEntry(), movieEntry())
        assertEquals(listOf("tt1234567"), entries.continueWatchingEntries().map { it.parentMetaId })
        assertTrue(entries.profileContinueWatchingEntries().none { it.parentMetaId == "xtream-4242" })
    }

    @Test
    fun storedLiveTvEntriesAreCleanedOnDecodeAndEncode() {
        val encoded = WatchProgressCodec.encodeEntries(listOf(liveEntry(), movieEntry()))
        val decoded = WatchProgressCodec.decodeEntries(encoded)
        assertEquals(listOf("tt1234567"), decoded.map { it.parentMetaId })
    }

    @Test
    fun liveTvPlaybackIsNotRecorded() {
        WatchProgressRepository.upsertPlaybackProgress(
            session = WatchProgressPlaybackSession(
                profileId = 1,
                contentType = "live-tv",
                parentMetaType = "live-tv",
                parentMetaId = "xtream-9876",
                videoId = "xtream-9876",
                title = "Channel",
                providerAddonId = "live-tv",
            ),
            snapshot = PlayerPlaybackSnapshot(
                positionMs = 300_000L,
                durationMs = 0L,
                isPlaying = true,
            ),
            syncRemote = false,
        )
        assertNull(WatchProgressRepository.progressForVideo("xtream-9876", "xtream-9876"))
    }

    @Test
    fun cachedLiveTvRowsAreHiddenFromContinueWatchingCache() {
        val profileId = 77
        ContinueWatchingEnrichmentCache.clearAll(profileId)
        val liveCached = CachedInProgressItem(
            contentId = "xtream-4242",
            contentType = "live-tv",
            name = "Channel",
            videoId = "xtream-4242",
            position = 120_000L,
            duration = 0L,
            lastWatched = 10L,
        )
        val movieCached = CachedInProgressItem(
            contentId = "tt1234567",
            contentType = "movie",
            name = "Movie",
            videoId = "tt1234567",
            position = 120_000L,
            duration = 3_600_000L,
            lastWatched = 11L,
        )
        assertTrue(
            ContinueWatchingEnrichmentCache.saveSnapshots(
                profileId = profileId,
                source = WatchProgressSource.NUVIO_SYNC,
                generation = ContinueWatchingEnrichmentCache.generation.value,
                nextUp = emptyList(),
                inProgress = listOf(liveCached, movieCached),
            ),
        )
        val (_, inProgress) = ContinueWatchingEnrichmentCache.getSnapshots(
            profileId = profileId,
            source = WatchProgressSource.NUVIO_SYNC,
        )
        assertEquals(listOf("tt1234567"), inProgress.map { it.contentId })
        ContinueWatchingEnrichmentCache.clearAll(profileId)
    }
}
