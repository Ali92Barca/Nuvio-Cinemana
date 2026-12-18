package com.nuvio.app.features.search

import com.nuvio.android.cee.CeeDiscoverFilters
import io.ktor.http.encodeURLParameter

private fun DiscoverUiState.ceeLanguages(): List<CeeDiscoverFilters.Language> {
    val catalog = selectedCatalog ?: return emptyList()
    if (catalog.manifestUrl != "https://cee.nuvio.invalid/manifest.json" ||
        !catalog.catalogId.startsWith("cee-discover-") || selectedGenre == null || extraSelections["year"] != null &&
        extraCatalogKey == catalog.key
    ) return emptyList()
    return CeeDiscoverFilters.languages(selectedGenre).filter {
        if (catalog.type == "series") it.series > 0 else it.movies > 0
    }
}

internal fun DiscoverUiState.providerExtraOptions(): Map<String, List<String>> {
    val catalog = selectedCatalog ?: return emptyMap()
    val yearSelected = extraCatalogKey == catalog.key && extraSelections["year"] != null
    val options = if (yearSelected) catalog.extraFilters - "sort" else catalog.extraFilters
    val languages = cinemanaLanguageOptions().keys.toList().ifEmpty { ceeLanguages().map { it.id } }
    return if (languages.isEmpty()) options else options + ("language" to languages)
}

internal fun DiscoverUiState.providerExtraLabel(name: String, value: String?): String? =
    when (name) {
        "language" -> value?.let { cinemanaLanguageOptions()[it] }
            ?: ceeLanguages().firstOrNull { it.id == value }?.name
        "year" -> value?.replace(",", "–")
        "sort" -> if (selectedCatalog?.manifestUrl in setOf(
            "https://cinemana.nuvio.invalid/manifest.json", "https://cee.nuvio.invalid/manifest.json"
        )) providerSortLabels[value] ?: value else value
        else -> value
    }

private val providerSortLabels = mapOf(
    "desc" to "تاريخ الإضافة ↓",
    "asc" to "تاريخ الإضافة ↑",
    "r_desc" to "سنة الإصدار ↓",
    "r_asc" to "سنة الإصدار ↑",
    "stars_desc" to "تقييم IMDb ↓",
    "stars_asc" to "تقييم IMDb ↑",
    "views_desc" to "المشاهدات ↓",
    "views_asc" to "المشاهدات ↑",
    "rating_desc" to "التصنيف العمري ↓",
    "rating_asc" to "التصنيف العمري ↑",
    "title_asc" to "الترتيب الأبجدي ↑",
    "title_desc" to "الترتيب الأبجدي ↓",
)

internal fun DiscoverUiState.cinemanaLanguageKey(): String? {
    val catalog = selectedCatalog ?: return null
    if (catalog.manifestUrl != "https://cinemana.nuvio.invalid/manifest.json" ||
        !catalog.catalogId.startsWith("cinemana-discover-") ||
        catalog.catalogId.startsWith("cinemana_search_")
    ) return null
    val genre = selectedGenre ?: return null
    return "${catalog.type}/${genre.encodeURLParameter()}"
}

private fun DiscoverUiState.cinemanaLanguageOptions(): Map<String, String> =
    cinemanaLanguages.takeIf {
        cinemanaLanguageKey() == cinemanaLanguagesKey &&
            (extraCatalogKey != selectedCatalogKey || extraSelections["year"] == null)
    }.orEmpty()

