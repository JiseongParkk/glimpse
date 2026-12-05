package com.example.glimpse.ui.main

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel

/** Longest album title, the same limit as the server and the connected screens. */
const val PREVIEW_TITLE_MAX_LENGTH = 50

/**
 * Preview-mode data. It lives in a ViewModel so a screen rotation keeps the
 * created albums, friends, requests and profile photo. Nothing is sent to a server.
 */
class PreviewViewModel : ViewModel() {
    val state = GlassSessionState()
}

class GlassSessionState {
    var nickname by mutableStateOf("나")
    val albums = mutableStateListOf<DemoAlbum>().apply { addAll(initialDemoAlbums()) }
    val requests = mutableStateListOf<DemoRequest>()
    val friends = mutableStateListOf<String>()
    var profilePhoto by mutableStateOf<ImageBitmap?>(null)
    private var nextId by mutableIntStateOf(1)

    /** Adds a new empty album at the top. The title is trimmed before saving. */
    fun createAlbum(title: String) {
        albums.add(0, DemoAlbum(nextId.toString(), title.trim(), 1, emptyList()))
        nextId += 1
    }

    fun renameAlbum(albumId: String, title: String) {
        val index = albums.indexOfFirst { it.id == albumId }
        if (index >= 0) albums[index] = albums[index].copy(title = title)
    }

    fun accept(request: DemoRequest) {
        requests.remove(request)
        if (request.kind == "친구 요청") friends.add(request.from)
    }

    fun reject(request: DemoRequest) {
        requests.remove(request)
    }
}
