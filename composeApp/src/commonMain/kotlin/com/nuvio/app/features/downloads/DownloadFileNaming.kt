package com.nuvio.app.features.downloads

/**
 * Clear download layout inside the chosen location (default Download/Nuvio,
 * or the user-picked external folder):
 *  - Series: `<Series>/<Series> S01E01.<ext>` (+ same-basename subtitles)
 *  - Movie:  `<Title> (<Year>)/<Title> (<Year>).<ext>` (year when known)
 * Sanitizing keeps Arabic and other Unicode letters.
 */
internal fun sanitizeDownloadName(raw: String): String {
    val cleaned = raw.map { char ->
        when {
            char.isLetterOrDigit() -> char
            char in " -_.()[]'&+" -> char
            else -> ' '
        }
    }.joinToString("")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.', '-', '_')
    return cleaned.take(80).trim(' ', '.', '-', '_')
}

private val DownloadYearRegex = Regex("\\b(19|20)\\d{2}\\b")

internal fun downloadMovieDisplayName(title: String, fallback: String, sourceFileName: String?): String {
    val rawTitle = title.ifBlank { fallback }
    val year = DownloadYearRegex.find(rawTitle)?.value
        ?: sourceFileName?.let { DownloadYearRegex.find(it)?.value }
        ?: DownloadYearRegex.find(fallback)?.value
    val withoutYear = rawTitle
        .replace(Regex("\\(\\s*(19|20)\\d{2}\\s*\\)"), " ")
        .replace(Regex("\\[\\s*(19|20)\\d{2}\\s*]"), " ")
    val clean = sanitizeDownloadName(withoutYear).ifBlank { "Movie" }
    return if (year != null && !clean.endsWith(year)) "$clean ($year)" else clean
}

internal fun buildDownloadRelativePath(
    title: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    fallbackTitle: String,
    sourceUrl: String,
    sourceFileName: String?,
): String {
    val extension = sourceUrl.downloadFileExtension()
        ?: sourceFileName?.downloadFileExtension()
        ?: "mp4"
    return if (seasonNumber != null && episodeNumber != null) {
        val series = sanitizeDownloadName(title.ifBlank { fallbackTitle }).ifBlank { "Series" }
        val episode = "S${seasonNumber.toString().padStart(2, '0')}" +
            "E${episodeNumber.toString().padStart(2, '0')}"
        "$series/$series $episode.$extension"
    } else {
        val movie = downloadMovieDisplayName(title, fallbackTitle, sourceFileName)
        "$movie/$movie.$extension"
    }
}

/** Keeps the clear name; only a real collision gets a ` (2)` suffix. */
internal fun uniqueDownloadRelativePath(path: String, existing: Collection<String>): String {
    if (path !in existing) return path
    val directory = path.substringBeforeLast('/', "")
    val fileName = path.substringAfterLast('/')
    val base = fileName.substringBeforeLast('.')
    val extension = fileName.substringAfterLast('.', "")
    var index = 2
    while (true) {
        val candidateName = if (extension.isBlank()) "$base ($index)" else "$base ($index).$extension"
        val candidate = if (directory.isBlank()) candidateName else "$directory/$candidateName"
        if (candidate !in existing) return candidate
        index++
    }
}

private fun String.downloadFileExtension(): String? {
    val withoutQuery = substringBefore('?').substringBefore('#')
    val suffix = withoutQuery.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .trim()
    return suffix.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
}
