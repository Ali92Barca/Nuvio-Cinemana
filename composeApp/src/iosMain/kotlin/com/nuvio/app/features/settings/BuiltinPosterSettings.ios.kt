package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nuvio.app.features.tmdb.WikidataFranchiseLookup
import kotlinx.coroutines.flow.MutableStateFlow
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.mobile_next_movie_description
import nuvio.composeapp.generated.resources.mobile_next_movie_title
import nuvio.composeapp.generated.resources.mobile_poster_arabic_description
import nuvio.composeapp.generated.resources.mobile_poster_arabic_title
import nuvio.composeapp.generated.resources.mobile_related_description
import nuvio.composeapp.generated.resources.mobile_related_title
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSUserDefaults

/** iOS counterpart of the Android BuiltinPosterPreference. */
internal object BuiltinPosterPreference {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val imdbPattern = Regex("tt[0-9]+")

    val arabic = MutableStateFlow(
        defaults.objectForKey("builtin_poster_arabic")?.let { defaults.boolForKey("builtin_poster_arabic") } ?: true,
    )

    init {
        defaults.objectForKey("builtin_wikidata_franchises")?.let {
            WikidataFranchiseLookup.enabled.value = defaults.boolForKey("builtin_wikidata_franchises")
        }
        defaults.objectForKey("builtin_suggest_next_movie")?.let {
            WikidataFranchiseLookup.suggestNextMovie.value =
                defaults.boolForKey("builtin_suggest_next_movie")
        }
    }

    fun chooseArabic(value: Boolean) {
        defaults.setBool(value, forKey = "builtin_poster_arabic")
        arabic.value = value
    }

    fun chooseWikidata(value: Boolean) {
        defaults.setBool(value, forKey = "builtin_wikidata_franchises")
        WikidataFranchiseLookup.enabled.value = value
    }

    fun chooseNextMovie(value: Boolean) {
        defaults.setBool(value, forKey = "builtin_suggest_next_movie")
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
