package com.nuvio.app.features.player

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.WikidataFranchiseLookup
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PlayerScreenRuntime.NextCollectionMovie(modifier: Modifier) {
    if (!playbackSnapshot.isEnded || isLiveTv || (contentType ?: parentMetaType) != "movie") return
    val callback = args.onOpenCollectionMovie ?: return
    val enabled by WikidataFranchiseLookup.suggestNextMovie.collectAsState()
    if (!enabled) return
    val meta = metaUiState.meta ?: return
    val collection = meta.collectionItems.filter { it.type == "movie" && !it.rawReleaseDate.isNullOrBlank() }
        .sortedBy { it.rawReleaseDate }
    if (collection.size < 2) return
    val next by produceState<MetaPreview?>(null, parentMetaId, meta.id, collection) {
        val today = EpisodeReleaseDatePlatform.localIsoDateAtEpochMs(EpisodeReleaseDatePlatform.nowEpochMs())
            ?: return@produceState
        val exact = collection.indexOfFirst { it.id == meta.id || it.id == parentMetaId }
        val current = if (exact >= 0) exact else {
            val tmdbId = TmdbService.ensureTmdbId(meta.id, "movie") ?: return@produceState
            collection.indexOfFirst { it.id == "tmdb:$tmdbId" }
        }
        if (current < 0) return@produceState
        value = collection.drop(current + 1).firstOrNull { it.rawReleaseDate.orEmpty() <= today }
    }
    val movie = next ?: return
    Button(modifier = modifier, onClick = { callback(movie) }) {
        Text(stringResource(Res.string.mobile_next_movie_button, movie.name))
    }
}