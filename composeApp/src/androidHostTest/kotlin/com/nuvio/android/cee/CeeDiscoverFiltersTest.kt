package com.nuvio.android.cee

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CeeDiscoverFiltersTest {
    @Test fun genreResolvesProviderIdAndLanguagesForEachMediaType() {
        assertEquals("62", CeeDiscoverFilters.categoryId("Drama"))
        val arabic = CeeDiscoverFilters.languages("Drama").single { it.id == "9" }
        assertTrue(arabic.movies > 0)
        assertTrue(arabic.series > 0)
        assertTrue(CeeDiscoverFilters.languages("unrecognized genre").isEmpty())
    }

    @Test fun emptyGenresHiddenPerMediaType() {
        val movies = CeeDiscoverFilters.categoryNames(series = false)
        val series = CeeDiscoverFilters.categoryNames(series = true)
        // Series-only rows must not appear in Discover movies.
        assertFalse("Program" in movies)
        assertFalse("Soap" in movies)
        assertTrue("Program" in series)
        // Film-Noir has movies only.
        assertTrue("Film-Noir" in movies)
        assertFalse("Film-Noir" in series)
        assertTrue("اكشن" in movies && "اكشن" in series)
    }
}
