package com.nuvio.app.features.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibraryHomePinsTest {
    @Test fun olderPayloadsKeepTheirLayoutAndStartWithoutPins() {
        val state = decodeLibraryDisplaySettings("""{"layout_mode":"VERTICAL","sort_option":"TITLE_ASC"}""")
        assertEquals(LibraryLayoutMode.VERTICAL, state.layoutMode)
        assertEquals(LibrarySortOption.TITLE_ASC, state.sortOption)
        assertTrue(state.homePins.isEmpty())
    }

    @Test fun pinsWithTheSameSectionKeyStaySeparateAcrossLibrarySources() {
        val pins = setOf(libraryHomePinKey(LibrarySourceMode.TRAKT, "watchlist"),
            libraryHomePinKey(LibrarySourceMode.SIMKL, "watchlist"))
        assertEquals(2, pins.size)
        val state = LibraryDisplaySettingsUiState(homePins = pins)
        assertEquals(state, decodeLibraryDisplaySettings(encodeLibraryDisplaySettings(state)))
    }
}
