package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Remote profile pull must never wipe local-only avatar/background pictures. */
class ProfilePictureMergeTest {
    @Test
    fun remoteNullPicturesKeepLocalOnes() {
        val remote = listOf(NuvioProfile(profileIndex = 1, name = "Ali"))
        val local = listOf(
            NuvioProfile(
                profileIndex = 1,
                avatarId = "avatar-1",
                avatarUrl = "https://example.com/avatar.png",
                profileBackgroundUrl = "https://example.com/background.png",
            ),
        )

        val merged = mergeProfilePictures(remote, local).single()

        assertEquals("avatar-1", merged.avatarId)
        assertEquals("https://example.com/avatar.png", merged.avatarUrl)
        assertEquals("https://example.com/background.png", merged.profileBackgroundUrl)
    }

    @Test
    fun remotePicturesWinOverLocalOnes() {
        val remote = listOf(
            NuvioProfile(profileIndex = 1, avatarUrl = "https://example.com/new.png"),
        )
        val local = listOf(
            NuvioProfile(profileIndex = 1, avatarUrl = "https://example.com/old.png"),
        )

        assertEquals(
            "https://example.com/new.png",
            mergeProfilePictures(remote, local).single().avatarUrl,
        )
    }

    @Test
    fun legacyBackgroundUrlMigrates() {
        val profile = NuvioProfile(
            profileIndex = 1,
            legacyBackgroundUrl = "https://example.com/legacy.png",
        ).withLegacyBackground()

        assertEquals("https://example.com/legacy.png", profile.profileBackgroundUrl)
        assertNull(NuvioProfile(profileIndex = 2).withLegacyBackground().profileBackgroundUrl)
    }
}
