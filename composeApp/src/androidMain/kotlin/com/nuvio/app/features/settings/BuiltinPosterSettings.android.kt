package com.nuvio.app.features.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.MutableStateFlow
import com.nuvio.app.features.tmdb.WikidataFranchiseLookup
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal object BuiltinPosterPreference {
    private var preferences: SharedPreferences? = null
    val arabic = MutableStateFlow(true)
    private val imdbPattern = Regex("tt[0-9]+")

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences("builtin_catalog_posters", Context.MODE_PRIVATE)
        arabic.value = preferences?.getBoolean("arabic", true) ?: true
        WikidataFranchiseLookup.enabled.value = preferences?.getBoolean("wikidata_franchises", true) ?: true
        WikidataFranchiseLookup.suggestNextMovie.value = preferences?.getBoolean("suggest_next_movie", true) ?: true
    }

    fun chooseArabic(value: Boolean) {
        preferences?.edit()?.putBoolean("arabic", value)?.apply()
        arabic.value = value
    }

    fun chooseWikidata(value: Boolean) {
        preferences?.edit()?.putBoolean("wikidata_franchises", value)?.apply()
        WikidataFranchiseLookup.enabled.value = value
    }

    fun chooseNextMovie(value: Boolean) {
        preferences?.edit()?.putBoolean("suggest_next_movie", value)?.apply()
        WikidataFranchiseLookup.suggestNextMovie.value = value
    }

    fun url(imdb: String?): String? {
        val id = imdb?.takeIf(imdbPattern::matches) ?: return null
        val suffix = if (arabic.value) "?lang=ar" else ""
        return "https://btttr.cc/poster/imdb/poster-default/$id.jpg$suffix"
    }
}

@Composable
internal actual fun BuiltinPosterSettings(isTablet: Boolean) {
    val arabic by BuiltinPosterPreference.arabic.collectAsState()
    SettingsSwitchRow(
        title = stringResource(Res.string.mobile_poster_arabic_title),
        description = stringResource(Res.string.mobile_poster_arabic_description),
        checked = arabic,
        isTablet = isTablet,
        onCheckedChange = BuiltinPosterPreference::chooseArabic,
    )
    SettingsGroupDivider(isTablet = isTablet)
    val relatedEnabled by WikidataFranchiseLookup.enabled.collectAsState()
    SettingsSwitchRow(
        title = stringResource(Res.string.mobile_related_title),
        description = stringResource(Res.string.mobile_related_description),
        checked = relatedEnabled,
        isTablet = isTablet,
        onCheckedChange = BuiltinPosterPreference::chooseWikidata,
    )
    SettingsGroupDivider(isTablet = isTablet)
    val nextEnabled by WikidataFranchiseLookup.suggestNextMovie.collectAsState()
    SettingsSwitchRow(
        title = stringResource(Res.string.mobile_next_movie_title),
        description = stringResource(Res.string.mobile_next_movie_description),
        checked = nextEnabled,
        isTablet = isTablet,
        onCheckedChange = BuiltinPosterPreference::chooseNextMovie,
    )
}