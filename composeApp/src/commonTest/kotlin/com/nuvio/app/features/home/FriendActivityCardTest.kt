package com.nuvio.app.features.home

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class FriendActivityCardTest {
    private val baghdad = TimeZone.of("Asia/Baghdad")

    @Test
    fun daysAgoUsesCalendarDaysAtLocalMidnight() {
        val now = Instant.parse("2026-11-19T21:30:00Z").toEpochMilliseconds()
        assertEquals(1, friendActivityDaysAgo("2026-11-19T20:30:00Z", now, baghdad))
        assertEquals(2, friendActivityDaysAgo("2026-11-18T12:00:00Z", now, baghdad))
        assertEquals(0, friendActivityDaysAgo("2026-11-19T21:15:00Z", now, baghdad))
    }

    @Test
    fun momentCarriesExactLocalDateAndTime() {
        val now = Instant.parse("2026-12-17T10:00:00Z").toEpochMilliseconds()
        val moment = friendActivityMoment("2026-12-15T17:45:00Z", now, baghdad)
        assertEquals("2026-12-15", moment?.localDateIso)
        assertEquals("20:45", moment?.time)
        assertEquals(2, moment?.daysAgo)
    }

    @Test
    fun myWatchedCheckmarkMatchesExactEpisodeAcrossIdentities() {
        val friend = HomeTraktFriend(
            name = "Friend",
            episode = "S01E02",
            isWatching = false,
            preview = MetaPreview(
                id = "tt1234567", type = "series", name = "Show", imdbId = "tt1234567",
            ),
            tmdbId = "999",
            season = 1,
            episodeNumber = 2,
        )
        // Watched under the TMDB identity still marks the IMDb card.
        assertTrue(
            friendActivityWatchedByMe(
                friend,
                watchedKeys = setOf(com.nuvio.app.features.watched.watchedItemKey("series", "tmdb:999", 1, 2)),
                fullyWatchedSeriesKeys = emptySet(),
                progressEntries = emptyList(),
            ),
        )
        // A different episode does not mark this card.
        assertFalse(
            friendActivityWatchedByMe(
                friend,
                watchedKeys = setOf(com.nuvio.app.features.watched.watchedItemKey("series", "tt1234567", 1, 3)),
                fullyWatchedSeriesKeys = emptySet(),
                progressEntries = emptyList(),
            ),
        )
        // Completed progress for the exact episode counts too.
        assertTrue(
            friendActivityWatchedByMe(
                friend,
                watchedKeys = emptySet(),
                fullyWatchedSeriesKeys = emptySet(),
                progressEntries = listOf(
                    com.nuvio.app.features.watchprogress.WatchProgressEntry(
                        contentType = "series",
                        parentMetaId = "tmdb:999",
                        parentMetaType = "series",
                        videoId = "tmdb:999:1:2",
                        title = "Show",
                        seasonNumber = 1,
                        episodeNumber = 2,
                        lastPositionMs = 1000L,
                        durationMs = 1000L,
                        lastUpdatedEpochMs = 1L,
                        isCompleted = true,
                    ),
                ),
            ),
        )
    }

    @Test
    fun episodeTapFocusesTheExactSeasonAndEpisode() {
        val friend = HomeTraktFriend(
            name = "Friend",
            episode = "S02E05",
            isWatching = false,
            preview = MetaPreview(id = "tt1234567", type = "series", name = "Show"),
            season = 2,
            episodeNumber = 5,
        )
        val focus = friendActivityEpisodeFocus(friend)
        assertEquals("tt1234567:2:5", focus?.videoId)
        assertEquals(2, focus?.seasonNumber)
        assertEquals(5, focus?.episodeNumber)
        // Specials (season 0) are a real exact episode too.
        assertEquals(0, friendActivityEpisodeFocus(friend.copy(season = 0))?.seasonNumber)
    }

    @Test
    fun movieAndIncompleteEpisodeCardsOpenWithoutFocus() {
        val movie = HomeTraktFriend(
            name = "Friend",
            episode = null,
            isWatching = false,
            preview = MetaPreview(id = "tt7654321", type = "movie", name = "Film"),
            season = 1,
            episodeNumber = 1,
        )
        assertNull(friendActivityEpisodeFocus(movie))
        val incomplete = movie.copy(
            preview = MetaPreview(id = "tt1234567", type = "series", name = "Show"),
            season = null,
            episodeNumber = 3,
        )
        assertNull(friendActivityEpisodeFocus(incomplete))
        assertNull(friendActivityEpisodeFocus(incomplete.copy(season = 1, episodeNumber = 0)))
    }

    @Test
    fun activityCacheSurvivesNavigationAndExpiresByProfile() {
        FriendActivityCache.clearForTest()
        val rows = listOf(
            HomeTraktFriend(
                name = "Friend",
                episode = "S01E01",
                isWatching = true,
                preview = MetaPreview(id = "tt1234567", type = "series", name = "Show"),
                season = 1,
                episodeNumber = 1,
            ),
        )
        FriendActivityCache.putActivity(profileId = 7, items = rows, nowMs = 1_000L)
        // Returning from details re-reads the same rows instead of an empty list.
        assertEquals(rows, FriendActivityCache.activity(7))
        assertTrue(FriendActivityCache.activityIsFresh(7, 1_000L + FriendActivityCache.FRESH_FOR_MS - 1))
        assertFalse(FriendActivityCache.activityIsFresh(7, 1_000L + FriendActivityCache.FRESH_FOR_MS))
        // Another profile never sees this profile's friends.
        assertNull(FriendActivityCache.activity(8))
        assertFalse(FriendActivityCache.activityIsFresh(8, 1_000L))
        FriendActivityCache.clearForTest()
    }

    @Test
    fun ageLineShowsRelativeDaysWithExactTimeBesideIt() {
        assertEquals("قبل يومين \u2022 \u206620:45\u2069", friendActivityAgeLine("قبل يومين", "20:45"))
        assertEquals("اليوم \u2022 \u206609:05\u2069", friendActivityAgeLine("اليوم", "09:05"))
    }

    @Test
    fun malformedOrMissingTimeIsNotShownAndFutureDatesAreClamped() {
        val now = Instant.parse("2026-11-19T12:00:00Z").toEpochMilliseconds()
        assertNull(friendActivityDaysAgo(null, now, TimeZone.UTC))
        assertNull(friendActivityDaysAgo("bad", now, TimeZone.UTC))
        assertEquals(0, friendActivityDaysAgo("2026-11-20T12:00:00Z", now, TimeZone.UTC))
    }
}
