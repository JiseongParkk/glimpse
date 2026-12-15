package com.example.glimpse.ui.main

/*
 * Small rules of the preview screens, kept free of any Android or Compose code
 * so they can be checked by plain unit tests (see PreviewRulesTest).
 */

/** Longest album title, the same limit as the server and the connected screens. */
const val PREVIEW_TITLE_MAX_LENGTH = 50

/** Length that counts for an album title: spaces at both ends are ignored. */
fun albumTitleLength(raw: String): Int = raw.trim().length

/** A title is valid when, after trimming, it has 1 to [PREVIEW_TITLE_MAX_LENGTH] characters. */
fun isValidAlbumTitle(raw: String): Boolean = albumTitleLength(raw) in 1..PREVIEW_TITLE_MAX_LENGTH

/**
 * The last [count] months ending with [currentMonth], oldest first, as month numbers 1 to 12.
 * It wraps around the new year: for January it returns 8, 9, 10, 11, 12, 1.
 */
fun recentMonths(currentMonth: Int, count: Int = 6): List<Int> {
    require(currentMonth in 1..12) { "currentMonth must be 1..12, was $currentMonth" }
    require(count in 1..12) { "count must be 1..12, was $count" }
    return (count - 1 downTo 0).map { back -> (currentMonth - 1 - back + 12) % 12 + 1 }
}
