package com.nuvio.app.features.watchprogress

import platform.Foundation.NSUserDefaults

actual object WatchProgressStorage {
    private const val payloadKey = "watch_progress_payload"

    // Same keys as Android: learned verified identity routes/aliases must
    // survive restart so unified identity/progress behaves identically.
    actual fun loadSeriesRoutes(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("verified_series_routes")

    actual fun saveSeriesRoutes(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = "verified_series_routes")
    }

    actual fun loadMovieAliases(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("verified_movie_aliases")

    actual fun saveMovieAliases(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = "verified_movie_aliases")
    }

    actual fun loadPayload(profileId: Int): String? =
        NSUserDefaults.standardUserDefaults.stringForKey("${payloadKey}_$profileId")

    actual fun savePayload(profileId: Int, payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = "${payloadKey}_$profileId")
    }
}
