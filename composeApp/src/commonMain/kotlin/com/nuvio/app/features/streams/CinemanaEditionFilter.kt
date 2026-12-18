package com.nuvio.app.features.streams

// Uzak Şehir's Arabic dub is split into shorter episodes with its own numbering.
// A dub's episode coordinates do not identify the original Turkish episode.
internal val dubbedEditionLabel = Regex(
    """(?i)(?:^|[^\p{L}])(?:مدبلج(?:ة|ه)?|مدبلجين|دبلجة|dubbed|dublaj(?:lı)?)(?=$|[^\p{L}])"""
)

internal fun AddonStreamGroup.filterIncompatibleUzakSehirDub(
    type: String,
    parentMetaId: String?,
    videoId: String,
): AddonStreamGroup {
    if (type != "series") return this
    if (!isUzakSehir(parentMetaId, videoId)) return this
    return copy(streams = streams.filterNot { stream ->
        listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints.filename, stream.sourceName)
            .any(dubbedEditionLabel::containsMatchIn)
    })
}
internal fun isUzakSehir(parentMetaId: String?, videoId: String): Boolean =
    listOfNotNull(parentMetaId, videoId).any {
        it == "cinemana-series:1196261" || it.startsWith("cinemana-series:1196261:") ||
            it.matches(Regex("""(?:tmdb:(?:tv:|series:)?274556|(?:imdb:)?tt34063491|tvdb:452840)(?::\d+:\d+)?"""))
    }
