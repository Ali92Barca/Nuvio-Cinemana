package com.nuvio.app.features.anime

private const val MANUAL_CLIENT_KEY = "manual_client_id"

internal fun bundledAnimeClientId(provider: AnimeTrackingProvider): String = when (provider) {
    AnimeTrackingProvider.ANILIST -> AnimeTrackingConfig.ANILIST_CLIENT_ID
    AnimeTrackingProvider.MY_ANIME_LIST -> AnimeTrackingConfig.MAL_CLIENT_ID
}

internal fun animeClientId(provider: AnimeTrackingProvider): String =
    bundledAnimeClientId(provider).ifBlank {
        AnimeTrackingAuthStorage.loadSecret(provider, MANUAL_CLIENT_KEY).orEmpty().trim()
    }

internal fun saveManualAnimeClientId(provider: AnimeTrackingProvider, id: String) {
    AnimeTrackingAuthStorage.saveSecret(provider, MANUAL_CLIENT_KEY, id.takeIf { it.isNotBlank() })
}
