package com.nuvio.app.features.watchprogress

import android.content.Context
import android.content.SharedPreferences

actual object WatchProgressStorage {
    private const val preferencesName = "nuvio_watch_progress"
    private const val payloadKey = "watch_progress_payload"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadSeriesRoutes(): String? = preferences?.getString("verified_series_routes", null)
    actual fun saveSeriesRoutes(payload: String) {
        preferences?.edit()?.putString("verified_series_routes", payload)?.apply()
    }

    actual fun loadMovieAliases(): String? = preferences?.getString("verified_movie_aliases", null)

    actual fun saveMovieAliases(payload: String) {
        preferences?.edit()?.putString("verified_movie_aliases", payload)?.apply()
    }

    actual fun loadPayload(profileId: Int): String? =
        preferences?.getString("${payloadKey}_$profileId", null)

    actual fun savePayload(profileId: Int, payload: String) {
        preferences
            ?.edit()
            ?.putString("${payloadKey}_$profileId", payload)
            ?.apply()
    }
}
