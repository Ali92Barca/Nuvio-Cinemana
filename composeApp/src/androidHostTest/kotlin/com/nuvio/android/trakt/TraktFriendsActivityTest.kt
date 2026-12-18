package com.nuvio.android.trakt

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktFriendsActivityTest {
    @Test fun liveStatusComesFromWatchingEndpointAndHistoryRemainsRecent() = runBlocking {
        val activity = loadTraktFriendActivity { path ->
            when {
                path.startsWith("users/me/following?") ->
                    """[{"user":{"username":"Alice Example","ids":{"slug":"alice"}}},{"user":{"username":"bob"}}]"""
                path.startsWith("users/alice/watching?") ->
                    """{"started_at":"2026-12-05T18:30:00Z","show":{"title":"Example Show","year":2024,"rating":8.44,"runtime":52,"genres":["drama","thriller"],"ids":{"imdb":"tt123","tmdb":456},"images":{"poster":["walter.trakt.tv/poster.jpg"],"fanart":["https://walter.trakt.tv/fanart.jpg"]}},"episode":{"season":2,"number":3,"title":"The Third One","runtime":49,"images":{"screenshot":["walter.trakt.tv/still.jpg"]}}}"""
                path.startsWith("users/bob/history?") ->
                    """[{"movie":{"title":"Example Film","year":2023,"rating":7.5,"runtime":110,"genres":["comedy"],"ids":{"tmdb":99}},"watched_at":"2026-12-04T12:00:00Z"}]"""
                else -> null
            }
        }.orEmpty()
        assertEquals(listOf("Alice Example", "bob"), activity.map { it.friend })
        assertEquals("alice", activity.first().slug)
        assertEquals("S2E3", activity.first().episode)
        assertTrue(activity.first().watching)
        assertFalse(activity.last().watching)
        assertEquals("tmdb:99", activity.last().id)
        // Richer friend-card fields survive parsing (episode title/still, date, meta).
        val alice = activity.first()
        assertEquals("The Third One", alice.episodeTitle)
        assertEquals(2, alice.season)
        assertEquals(3, alice.episodeNumber)
        assertEquals("https://walter.trakt.tv/still.jpg", alice.episodeStill)
        assertEquals("https://walter.trakt.tv/fanart.jpg", alice.backdrop)
        assertEquals("456", alice.tmdbId)
        assertEquals("2026-12-05T18:30:00Z", alice.timestamp)
        assertEquals(2024, alice.year)
        assertEquals(8.44, alice.rating)
        assertEquals(49, alice.runtimeMinutes)
        assertEquals(listOf("drama", "thriller"), alice.genres)
        val bob = activity.last()
        assertEquals("2026-12-04T12:00:00Z", bob.timestamp)
        assertEquals(2023, bob.year)
        assertEquals(110, bob.runtimeMinutes)
        assertEquals(null, bob.episodeTitle)
        assertEquals(null, bob.episodeStill)
    }
}
