package com.example.glimpse.ui.album

import com.example.glimpse.data.AlbumPhoto
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** API timestamps are UTC, while a manually chosen calendar date has no time zone. */
internal fun uploadDay(timestamp: String): String {
    val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
    utc.timeZone = TimeZone.getTimeZone("UTC")
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    return runCatching { utc.parse(timestamp)?.let { day.format(it) } }.getOrNull() ?: timestamp.take(10)
}

internal fun photoDateGroups(photos: List<AlbumPhoto>): Map<String, List<AlbumPhoto>> =
    photos.sortedWith(compareByDescending<AlbumPhoto> { it.createdAt }.thenBy { it.id })
        .groupBy { it.organizeDate ?: uploadDay(it.createdAt) }.toSortedMap(reverseOrder())
