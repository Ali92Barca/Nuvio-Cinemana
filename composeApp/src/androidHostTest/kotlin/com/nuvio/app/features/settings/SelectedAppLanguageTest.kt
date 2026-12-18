package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression test for Arabic reverting to the device language after exiting
 * the landscape player: the stored language must be forced into the base
 * context and handled configurations, while the device choice forces
 * nothing. These cover the pure tag/RTL decision behind that forcing.
 */
class SelectedAppLanguageTest {
    @Test
    fun deviceAndInvalidSelectionsForceNoLanguage() {
        assertNull(normalizedSelectedLanguageTag(null))
        assertNull(normalizedSelectedLanguageTag(""))
        assertNull(normalizedSelectedLanguageTag("   "))
        assertNull(normalizedSelectedLanguageTag("device"))
        assertNull(normalizedSelectedLanguageTag(" DEVICE "))
        assertNull(normalizedSelectedLanguageTag("a"))
        assertNull(normalizedSelectedLanguageTag("not a tag!"))
        assertNull(normalizedSelectedLanguageTag("ar-"))
    }

    @Test
    fun storedTagsAreNormalized() {
        assertEquals("ar", normalizedSelectedLanguageTag("ar"))
        assertEquals("ar", normalizedSelectedLanguageTag(" AR "))
        assertEquals("ar-EG", normalizedSelectedLanguageTag("ar_EG"))
        assertEquals("en", normalizedSelectedLanguageTag("en"))
        assertEquals("pt-BR", normalizedSelectedLanguageTag("PT-br"))
        assertTrue(normalizedSelectedLanguageTag("he") in setOf("he", "iw"))
    }

    @Test
    fun adoptedLanguagePrefersStoredThenFrameworkThenLegacy() {
        assertEquals("ar", adoptedLanguageTag("ar", "en", "fr"))
        assertEquals("ar", adoptedLanguageTag(null, "ar", "fr"))
        assertEquals("ar", adoptedLanguageTag(null, null, "ar"))
        assertEquals("ar", adoptedLanguageTag("", "ar-EG", null)?.take(2))
        assertNull(adoptedLanguageTag(null, null, null))
        // Explicit in-app device choice forces nothing, even if a
        // framework per-app locale exists.
        assertNull(adoptedLanguageTag("device", "ar", "ar"))
        assertNull(adoptedLanguageTag(" DEVICE ", "ar", null))
    }

    @Test
    fun arabicAndHebrewAreRtlAndOthersAreNot() {
        assertTrue(isRtlLanguageTag("ar"))
        assertTrue(isRtlLanguageTag("ar-EG"))
        assertTrue(isRtlLanguageTag("he"))
        assertFalse(isRtlLanguageTag("en"))
        assertFalse(isRtlLanguageTag("pt-BR"))
        assertFalse(isRtlLanguageTag("device"))
        assertFalse(isRtlLanguageTag(null))
        assertFalse(isRtlLanguageTag("not a tag!"))
    }
}
