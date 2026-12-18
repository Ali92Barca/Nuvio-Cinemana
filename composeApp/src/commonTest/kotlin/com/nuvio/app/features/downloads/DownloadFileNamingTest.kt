package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadFileNamingTest {
    @Test
    fun seriesGetsOwnFolderAndClearEpisodeNameKeepingArabic() {
        assertEquals(
            "مناعة/مناعة S01E01.mkv",
            buildDownloadRelativePath(
                title = "مناعة",
                seasonNumber = 1,
                episodeNumber = 1,
                fallbackTitle = "",
                sourceUrl = "https://example.com/video.mkv?token=x",
                sourceFileName = null,
            ),
        )
        assertEquals(
            "Friends/Friends S10E12.mp4",
            buildDownloadRelativePath("Friends", 10, 12, "", "https://e.com/v", null),
        )
    }

    @Test
    fun movieGetsOwnFolderTitleAndYearWithoutEpisodeSuffix() {
        assertEquals(
            "Dune (2024)/Dune (2024).mkv",
            buildDownloadRelativePath(
                title = "Dune",
                seasonNumber = null,
                episodeNumber = null,
                fallbackTitle = "",
                sourceUrl = "https://e.com/dune.mkv",
                sourceFileName = "Dune.2024.1080p.mkv",
            ),
        )
        assertEquals(
            "فيلم عربي/فيلم عربي.mp4",
            buildDownloadRelativePath("فيلم: عربي?", null, null, "", "https://e.com/v.mp4", null),
        )
    }

    @Test
    fun collisionOnlyAddsSuffix() {
        assertEquals(
            "Dune (2024)/Dune (2024) (2).mkv",
            uniqueDownloadRelativePath(
                "Dune (2024)/Dune (2024).mkv",
                listOf("Dune (2024)/Dune (2024).mkv"),
            ),
        )
    }

    @Test
    fun subtitleNamesShareVideoBasename() {
        assertEquals(
            "مناعة S01E01.srt",
            DownloadSubtitles.subtitleFileName("مناعة S01E01", "ar", "srt", first = true, used = emptySet()),
        )
        assertEquals(
            "مناعة S01E01.en.srt",
            DownloadSubtitles.subtitleFileName(
                "مناعة S01E01", "en", "srt", first = false, used = setOf("مناعة S01E01.srt"),
            ),
        )
    }
}
