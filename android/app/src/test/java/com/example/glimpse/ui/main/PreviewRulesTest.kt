package com.example.glimpse.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewRulesTest {
    @Test
    fun recentMonthsEndsWithTheCurrentMonth() {
        assertEquals(listOf(7, 8, 9, 10, 11, 12), recentMonths(12))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), recentMonths(6))
    }

    @Test
    fun recentMonthsWrapsAroundTheNewYear() {
        assertEquals(listOf(8, 9, 10, 11, 12, 1), recentMonths(1))
        assertEquals(listOf(10, 11, 12, 1, 2, 3), recentMonths(3))
    }

    @Test
    fun recentMonthsHonoursTheRequestedCount() {
        assertEquals(listOf(5), recentMonths(5, count = 1))
        assertEquals(listOf(12, 1, 2), recentMonths(2, count = 3))
        assertEquals((1..12).toList(), recentMonths(12, count = 12))
    }

    @Test
    fun recentMonthsRejectsValuesOutOfRange() {
        assertThrows(IllegalArgumentException::class.java) { recentMonths(0) }
        assertThrows(IllegalArgumentException::class.java) { recentMonths(13) }
        assertThrows(IllegalArgumentException::class.java) { recentMonths(6, count = 0) }
        assertThrows(IllegalArgumentException::class.java) { recentMonths(6, count = 13) }
    }

    @Test
    fun albumTitleIgnoresSpacesAtBothEnds() {
        assertEquals(5, albumTitleLength("  제주 여행  "))
        assertTrue(isValidAlbumTitle("  제주 여행  "))
    }

    @Test
    fun albumTitleMustNotBeBlank() {
        assertFalse(isValidAlbumTitle(""))
        assertFalse(isValidAlbumTitle("   "))
    }

    @Test
    fun albumTitleAllowsUpToFiftyCharacters() {
        assertEquals(50, PREVIEW_TITLE_MAX_LENGTH)
        assertTrue(isValidAlbumTitle("가".repeat(50)))
        assertFalse(isValidAlbumTitle("가".repeat(51)))
        // Spaces around a 50-character title do not push it over the limit.
        assertTrue(isValidAlbumTitle(" " + "가".repeat(50) + " "))
    }
}
