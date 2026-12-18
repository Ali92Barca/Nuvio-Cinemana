package com.nuvio.app

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.navigation.DetailEpisodeFocus
import com.nuvio.app.navigation.DetailRoute
import com.nuvio.app.navigation.NuvioNavigator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class OpenPreviewNavigationTest {
    private val ironMan = DetailRoute(type = "movie", id = "tt0371746", title = "Iron Man")

    @Test
    fun openingTheTitleAlreadyOnScreenDoesNotPushADuplicateDetailRoute() {
        val backStack = NavBackStack<NavKey>(ironMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openPreview(MetaPreview(id = "tt0371746", type = "movie", name = "Iron Man"))

        assertEquals(listOf<NavKey>(ironMan), backStack.toList())
    }

    @Test
    fun oneBackReturnsToThePreviousPageAfterReopeningTheSameTitle() {
        val previous = DetailRoute(type = "movie", id = "tt0848228", title = "The Avengers")
        val backStack = NavBackStack<NavKey>(previous, ironMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openPreview(MetaPreview(id = "tt0371746", type = "movie", name = "Iron Man"))
        navigator.popBackStack(expectedRoute = ironMan)

        assertEquals(listOf<NavKey>(previous), backStack.toList())
    }

    @Test
    fun collectionClickOnAPageKeyedByItsTmdbIdDoesNotPushAfterResolution() = runTest {
        val previous = DetailRoute(type = "movie", id = "tt0848228", title = "The Avengers")
        val tmdbIronMan = DetailRoute(type = "movie", id = "tmdb:1726", title = "Iron Man")
        val backStack = NavBackStack<NavKey>(previous, tmdbIronMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openMeta(
            MetaPreview(id = "tmdb:1726", type = "movie", name = "Iron Man"),
            tmdbToImdb = { _, _ -> "tt0371746" },
        )
        navigator.popBackStack(expectedRoute = tmdbIronMan)

        assertEquals(listOf<NavKey>(previous), backStack.toList())
    }

    @Test
    fun collectionClickThatResolvesToTheCurrentTitleDoesNotPushADuplicateRoute() = runTest {
        val previous = DetailRoute(type = "movie", id = "tt0848228", title = "The Avengers")
        val backStack = NavBackStack<NavKey>(previous, ironMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openMeta(
            MetaPreview(id = "tmdb:1726", type = "movie", name = "Iron Man"),
            tmdbToImdb = { _, _ -> "tt0371746" },
        )

        assertEquals(listOf<NavKey>(previous, ironMan), backStack.toList())
    }

    @Test
    fun collectionClickOnAnotherTmdbTitlePushesTheResolvedRoute() = runTest {
        val backStack = NavBackStack<NavKey>(ironMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openMeta(
            MetaPreview(id = "tmdb:10138", type = "movie", name = "Iron Man 2"),
            tmdbToImdb = { _, _ -> "tt1228705" },
        )

        assertEquals(
            listOf<NavKey>(ironMan, DetailRoute(type = "movie", id = "tt1228705", title = "Iron Man 2")),
            backStack.toList(),
        )
    }

    @Test
    fun friendEpisodeTapPushesDetailRouteWithExactEpisodeFocus() {
        val backStack = NavBackStack<NavKey>(DetailRoute(type = "series", id = "tt0903747", title = "Other"))
        val navigator = NuvioNavigator(backStack)
        val focus = DetailEpisodeFocus(videoId = "tt1234567:2:5", seasonNumber = 2, episodeNumber = 5)

        navigator.openPreview(
            MetaPreview(id = "tt1234567", type = "series", name = "Show", episodeFocus = focus),
        )

        assertEquals(
            DetailRoute(type = "series", id = "tt1234567", title = "Show", episodeFocus = focus),
            backStack.last(),
        )
    }

    @Test
    fun sameShowWithDifferentEpisodeFocusIsNotADuplicate() {
        val first = DetailRoute(
            type = "series",
            id = "tt1234567",
            title = "Show",
            episodeFocus = DetailEpisodeFocus("tt1234567:1:1", 1, 1),
        )
        val backStack = NavBackStack<NavKey>(first)
        val navigator = NuvioNavigator(backStack)
        val secondFocus = DetailEpisodeFocus("tt1234567:2:5", 2, 5)

        navigator.openPreview(
            MetaPreview(id = "tt1234567", type = "series", name = "Show", episodeFocus = secondFocus),
        )
        // Reopening the exact same episode still does not stack a duplicate.
        navigator.openPreview(
            MetaPreview(id = "tt1234567", type = "series", name = "Show", episodeFocus = secondFocus),
        )

        assertEquals(listOf<NavKey>(first, first.copy(episodeFocus = secondFocus)), backStack.toList())
    }

    @Test
    fun openingAnotherTitlePushesItsDetailRoute() {
        val backStack = NavBackStack<NavKey>(ironMan)
        val navigator = NuvioNavigator(backStack)

        navigator.openPreview(MetaPreview(id = "tt1228705", type = "movie", name = "Iron Man 2"))

        assertEquals(
            listOf<NavKey>(ironMan, DetailRoute(type = "movie", id = "tt1228705", title = "Iron Man 2")),
            backStack.toList(),
        )
    }
}
