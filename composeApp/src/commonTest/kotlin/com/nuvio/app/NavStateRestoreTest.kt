package com.nuvio.app

import androidx.navigation3.runtime.NavKey
import com.nuvio.app.navigation.DownloadShowRoute
import com.nuvio.app.navigation.DownloadsRoute
import com.nuvio.app.navigation.LiveTvRoute
import com.nuvio.app.navigation.TabsRoute
import com.nuvio.app.navigation.TraktFriendsRoute
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * Nav-state restore regressions: every route that can sit on the back stack
 * must be registered in the saved-state serializers module, or saving the
 * stack on background/process death fails and the restore loses Ali's place.
 * LiveTvRoute/TraktFriendsRoute were missing.
 */
class NavStateRestoreTest {
    @Test
    fun everyRestorableRouteHasASavedStateSerializer() {
        val module = navigationSavedStateConfiguration.serializersModule
        listOf<NavKey>(
            TabsRoute,
            LiveTvRoute,
            TraktFriendsRoute,
            DownloadsRoute("Downloads"),
            DownloadShowRoute(showId = "1", title = "Show"),
        ).forEach { route ->
            assertNotNull(
                module.getPolymorphic(NavKey::class, route),
                "No saved-state serializer registered for $route",
            )
        }
    }
}
