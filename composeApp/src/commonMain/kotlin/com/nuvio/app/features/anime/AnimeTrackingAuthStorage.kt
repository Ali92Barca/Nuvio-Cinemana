package com.nuvio.app.features.anime

internal expect object AnimeTrackingAuthStorage {
    fun loadMetadata(provider: AnimeTrackingProvider): String?
    fun saveMetadata(provider: AnimeTrackingProvider, payload: String?)
    fun loadSettings(): String?
    fun saveSettings(payload: String?)
    fun loadSecret(provider: AnimeTrackingProvider, key: String): String?
    fun saveSecret(provider: AnimeTrackingProvider, key: String, value: String?)
    fun removeProfile(profileId: Int)

    /**
     * URL scheme this install claims for AniList/MyAnimeList callbacks.
     * Release (com.ali92barca.nuvio) uses "nuviocinemana" so its callback
     * can never be swallowed by the debug/test app (com.nuvio.enhanced.debug,
     * "nuvioenhanced") installed beside it, and vice versa. Must stay in
     * sync with the animeAuthScheme manifest placeholder in
     * androidApp/build.gradle.kts and the redirect URIs registered in the
     * AniList/MyAnimeList developer apps.
     */
    fun authScheme(): String
}
