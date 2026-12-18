package com.nuvio.app.features.mdblist

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MdbListBrowseTest {
    @Test fun preservesMediaTypeAndServerCursorInMixedList() {
        val page = parseMdbBrowseItems("""
            {"movies":[{"id":99,"title":"Movie"}],"shows":[{"id":99,"title":"Series"}],
             "pagination":{"next_cursor":"next+page","has_more":true}}
        """.trimIndent())
        assertEquals(listOf("tmdb:movie:99", "tmdb:tv:99"), page.items.map { it.id })
        assertEquals(MdbBrowseCursor(token = "next+page"), page.next)
    }

    @Test fun respectsFinalPageAndSkipsEpisodeRowsWithoutGuessingIdentity() {
        val page = parseMdbBrowseItems("""
            {"items":[{"id":1,"title":"Episode","type":"episode"},{"id":2,"title":"Film","type":"movie"}],
             "pagination":{"offset":0,"limit":50,"total":2,"has_more":false}}
        """.trimIndent())
        assertEquals(listOf("Film"), page.items.map { it.name })
        assertNull(page.next)
    }
}
