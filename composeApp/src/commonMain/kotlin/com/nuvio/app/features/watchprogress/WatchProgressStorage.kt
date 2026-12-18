package com.nuvio.app.features.watchprogress

internal expect object WatchProgressStorage {
    fun loadSeriesRoutes(): String?
    fun saveSeriesRoutes(payload: String)
    fun loadMovieAliases(): String?
    fun saveMovieAliases(payload: String)
    fun loadPayload(profileId: Int): String?
    fun savePayload(profileId: Int, payload: String)
}
