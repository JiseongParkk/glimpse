package com.example.glimpse.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.glimpse.data.Album
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.data.GlimpseException
import com.example.glimpse.data.GlimpseRepository
import com.example.glimpse.data.PhotoFile
import com.example.glimpse.data.UploadStep
import com.example.glimpse.ui.photo.ThumbnailCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val message: String) : Loadable<Nothing>
}

sealed interface ActionState {
    data object Idle : ActionState
    data object Busy : ActionState
    data class Failed(val message: String) : ActionState
}

sealed interface UploadState {
    data object Idle : UploadState
    data object Reading : UploadState
    data class InProgress(val step: UploadStep) : UploadState
    data object Done : UploadState
    data class Failed(val message: String, val retryable: Boolean) : UploadState
}

/** Screen state that must outlive rotation, including an upload in progress. */
class GlimpseViewModel(private val repository: GlimpseRepository) : ViewModel() {
    val isRemote: Boolean get() = repository.isRemote

    var signedIn by mutableStateOf(repository.isSignedIn)
        private set
    var signInState by mutableStateOf<ActionState>(ActionState.Idle)
        private set
    var albums by mutableStateOf<Loadable<List<Album>>>(Loadable.Loading)
        private set
    var createState by mutableStateOf<ActionState>(ActionState.Idle)
        private set
    var photosAlbumId by mutableStateOf<String?>(null)
        private set
    var photos by mutableStateOf<Loadable<List<AlbumPhoto>>>(Loadable.Loading)
        private set
    var upload by mutableStateOf<UploadState>(UploadState.Idle)
        private set

    private var photosJob: Job? = null

    init {
        if (signedIn) refreshAlbums()
    }

    fun signIn(email: String, password: String) {
        if (signInState == ActionState.Busy) return
        signInState = ActionState.Busy
        viewModelScope.launch {
            signInState = try {
                repository.signIn(email, password)
                signedIn = true
                refreshAlbums()
                ActionState.Idle
            } catch (error: GlimpseException) {
                ActionState.Failed(error.message)
            }
        }
    }

    fun signOut() {
        repository.signOut()
        ThumbnailCache.clear()
        photosJob?.cancel()
        signedIn = repository.isSignedIn
        albums = Loadable.Loading
        photos = Loadable.Loading
        photosAlbumId = null
        upload = UploadState.Idle
        createState = ActionState.Idle
    }

    fun refreshAlbums() {
        albums = Loadable.Loading
        viewModelScope.launch {
            albums = try {
                Loadable.Ready(repository.albums())
            } catch (error: GlimpseException) {
                handle(error)
                Loadable.Failed(error.message)
            }
        }
    }

    fun createAlbum(title: String, requestId: String, onCreated: (String) -> Unit) {
        if (createState == ActionState.Busy) return
        createState = ActionState.Busy
        viewModelScope.launch {
            createState = try {
                val albumId = repository.createAlbum(title, requestId)
                albums = Loadable.Ready(repository.albums())
                onCreated(albumId)
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message)
            }
        }
    }

    fun resetCreateState() {
        if (createState != ActionState.Busy) createState = ActionState.Idle
    }

    fun loadPhotos(albumId: String) {
        photosJob?.cancel()
        photosAlbumId = albumId
        photos = Loadable.Loading
        photosJob = viewModelScope.launch {
            photos = try {
                Loadable.Ready(repository.photos(albumId))
            } catch (error: GlimpseException) {
                handle(error)
                Loadable.Failed(error.message)
            }
        }
    }

    /** [read] runs on a background thread; the same [requestId] is reused when the user retries. */
    fun upload(albumId: String, requestId: String, read: () -> PhotoFile) {
        if (upload is UploadState.Reading || upload is UploadState.InProgress) return
        upload = UploadState.Reading
        viewModelScope.launch {
            upload = try {
                val file = withContext(Dispatchers.IO) {
                    try {
                        read()
                    } catch (error: GlimpseException) {
                        throw error
                    } catch (_: Exception) {
                        throw GlimpseException("READ_FAILED", "사진을 읽지 못했어요. 다른 사진을 선택해 주세요.", false)
                    }
                }
                repository.upload(albumId, file, requestId) { step -> upload = UploadState.InProgress(step) }
                loadPhotos(albumId)
                UploadState.Done
            } catch (error: GlimpseException) {
                handle(error)
                UploadState.Failed(error.message, error.retryable)
            }
        }
    }

    private var uploadKey: String? = null

    /** Clears the previous result when the user picks a different photo; rotation keeps it. */
    fun prepareUpload(selectionKey: String) {
        if (selectionKey == uploadKey) return
        uploadKey = selectionKey
        if (upload !is UploadState.Reading && upload !is UploadState.InProgress) upload = UploadState.Idle
    }

    private fun handle(error: GlimpseException) {
        if (error.code == "SESSION_EXPIRED") signOut()
    }
}
