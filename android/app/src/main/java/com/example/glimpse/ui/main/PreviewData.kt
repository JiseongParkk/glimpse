package com.example.glimpse.ui.main

import androidx.compose.ui.graphics.Color

/**
 * Sample data for the preview UI. Used only in preview mode (no server).
 * When the server features are connected, these lists are replaced by real data.
 */
data class DemoPhoto(val label: String, val day: String, val url: String)

data class DemoAlbum(val id: String, val title: String, val members: Int?, val photos: List<DemoPhoto>)

data class DemoRequest(val id: Int, val from: String, val kind: String)

val DemoPalette = listOf(
    Color(0xFF7DB9F5),
    Color(0xFFF28CA3),
    Color(0xFF4FD1C5),
    Color(0xFFF6C177),
    Color(0xFFB9A6FF),
    Color(0xFF8BD17C),
)

/** Nicknames that can be found by search. Empty until the server is connected. */
val DemoUsers: List<String> = emptyList()

/** Starts empty: albums come from the user's own creations (no sample albums). */
fun initialDemoAlbums(): List<DemoAlbum> = emptyList()
