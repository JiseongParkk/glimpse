package com.example.glimpse.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.glimpse.ui.main.DemoAlbum
import com.example.glimpse.ui.main.DemoPhoto
import com.example.glimpse.ui.main.GlassSessionState
import com.example.glimpse.ui.album.uploadDay
import com.example.glimpse.data.Album
import com.example.glimpse.data.AlbumDetail
import com.example.glimpse.data.AlbumActivity
import com.example.glimpse.data.AlbumPhoto
import com.example.glimpse.data.CandidatePhoto
import com.example.glimpse.data.DownloadedPhoto
import com.example.glimpse.data.FACE_CONSENT_VERSION
import com.example.glimpse.data.FaceProfile
import com.example.glimpse.data.GlimpseException
import com.example.glimpse.data.GlimpseRepository
import com.example.glimpse.data.Invite
import com.example.glimpse.data.MatchDecision
import com.example.glimpse.data.PhotoFile
import com.example.glimpse.data.SearchResult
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
    data class Failed(val message: String, val code: String = "") : ActionState
}

sealed interface InviteState {
    data object None : InviteState
    data object Busy : InviteState
    data class Ready(val invite: Invite, val revoked: Boolean = false) : InviteState
    data class Failed(val message: String) : InviteState
}

/** Saving one photo's original; every state names the photo it belongs to. */
sealed interface DownloadState {
    val photoId: String?

    data object Idle : DownloadState {
        override val photoId: String? = null
    }
    data class Busy(override val photoId: String) : DownloadState
    data class Ready(override val photoId: String, val file: DownloadedPhoto) : DownloadState
    data class ChoosingLocation(override val photoId: String, val file: DownloadedPhoto) : DownloadState
    data class Saved(override val photoId: String) : DownloadState
    data class Failed(override val photoId: String, val message: String) : DownloadState
}

data class PhotoDateDraft(
    val albumId: String,
    val photos: List<AlbumPhoto>,
    val changes: Map<String, String?> = emptyMap(),
    val saving: Boolean = false,
    val error: String? = null,
)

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
    var signedInEmail by mutableStateOf(repository.accountEmail.orEmpty())
        private set
    var glassSession = GlassSessionState()
        private set

    suspend fun glassAlbum(album: Album): DemoAlbum {
        val photos = repository.photos(album.id).map { photo ->
            DemoPhoto(photo.id, photo.organizeDate ?:
                uploadDay(photo.createdAt), photo.displayUrl)
        }
        return DemoAlbum(album.id, album.title,
            repository.albumDetail(album.id).memberCount, photos)
    }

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
    private var photosJob: Job? = null

    fun signIn(email: String, password: String) {
        if (signInState == ActionState.Busy) return
        signInState = ActionState.Busy
        viewModelScope.launch {
            signInState = try {
                repository.signIn(email, password)
                signedInEmail = email.trim()
                signedIn = true
                refreshAlbums()
                ActionState.Idle
            } catch (error: GlimpseException) {
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    // ----- Account creation and recovery (M2, screen S01) -----

    var authState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    fun clearAuthErrors() {
        if (authState != ActionState.Busy) authState = ActionState.Idle
        if (signInState != ActionState.Busy) signInState = ActionState.Idle
    }

    private fun runAuth(block: suspend () -> Unit, onSuccess: () -> Unit) {
        if (authState == ActionState.Busy) return
        authState = ActionState.Busy
        viewModelScope.launch {
            authState = try {
                block()
                onSuccess()
                ActionState.Idle
            } catch (error: GlimpseException) {
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    fun signUp(email: String, password: String, onCodeSent: () -> Unit) =
        runAuth({ repository.signUp(email, password) }, onCodeSent)

    /** Confirms the email code, then signs in with the password the user just chose. */
    fun confirmSignUp(email: String, code: String, password: String) = runAuth({
        repository.confirmSignUp(email, code)
        repository.signIn(email, password)
    }) {
        signedInEmail = email.trim()
        signedIn = true
        refreshAlbums()
    }

    fun resendCode(email: String, onSent: () -> Unit) = runAuth({ repository.resendCode(email) }, onSent)

    fun forgotPassword(email: String, onCodeSent: () -> Unit) =
        runAuth({ repository.forgotPassword(email) }, onCodeSent)

    fun resetPassword(email: String, code: String, newPassword: String, onDone: () -> Unit) =
        runAuth({ repository.confirmForgotPassword(email, code, newPassword) }, onDone)

    // ----- Invites and joining (M2, SD-01) -----

    /** Token from an invite link. Kept in memory only, until the user accepts or dismisses it. */
    var pendingInvite by mutableStateOf<String?>(null)
        private set
    var joinState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    fun offerInvite(token: String) {
        pendingInvite = token
        joinState = ActionState.Idle
    }

    fun dismissInvite() {
        if (joinState == ActionState.Busy) return
        pendingInvite = null
        joinState = ActionState.Idle
    }

    fun acceptInvite(onJoined: (albumId: String) -> Unit) {
        val token = pendingInvite ?: return
        if (joinState == ActionState.Busy) return
        joinState = ActionState.Busy
        viewModelScope.launch {
            joinState = try {
                val album = repository.acceptInvite(token)
                pendingInvite = null
                albums = try {
                    Loadable.Ready(repository.albums())
                } catch (_: GlimpseException) {
                    Loadable.Ready(listOf(album))
                }
                onJoined(album.id)
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    // ----- Album settings (M2, screen S07) -----

    var detailAlbumId by mutableStateOf<String?>(null)
        private set
    var detail by mutableStateOf<Loadable<AlbumDetail>>(Loadable.Loading)
        private set
    var invite by mutableStateOf<InviteState>(InviteState.None)
        private set
    var leaveState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    var renameTarget by mutableStateOf<String?>(null)
        private set
    var renameState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    fun openRename(albumId: String) {
        if (renameState == ActionState.Busy) return
        renameState = ActionState.Idle
        renameTarget = albumId
    }

    fun dismissRename() {
        if (renameState != ActionState.Busy) renameTarget = null
    }

    fun renameAlbum(title: String) {
        val albumId = renameTarget ?: return
        if (renameState == ActionState.Busy) return
        val session = glassSession
        renameState = ActionState.Busy
        viewModelScope.launch {
            try {
                val saved = repository.renameAlbum(albumId, title)
                if (glassSession !== session) return@launch
                (albums as? Loadable.Ready)?.let { current ->
                    albums = Loadable.Ready(current.value.map { if (it.id == albumId) it.copy(title = saved) else it })
                }
                renameTarget = null
                renameState = ActionState.Idle
            } catch (error: GlimpseException) {
                if (glassSession !== session) return@launch
                renameState = ActionState.Failed(error.message, error.code)
                handle(error)
            }
        }
    }

    fun openSettings(albumId: String) {
        if (detailAlbumId != albumId) {
            detailAlbumId = albumId
            invite = InviteState.None
            leaveState = ActionState.Idle
            deleteAlbumState = ActionState.Idle
        }
        detail = Loadable.Loading
        viewModelScope.launch {
            detail = try {
                Loadable.Ready(repository.albumDetail(albumId))
            } catch (error: GlimpseException) {
                handle(error)
                Loadable.Failed(error.message)
            }
        }
    }

    fun createInvite(albumId: String) {
        if (invite == InviteState.Busy) return
        invite = InviteState.Busy
        viewModelScope.launch {
            invite = try {
                InviteState.Ready(repository.createInvite(albumId))
            } catch (error: GlimpseException) {
                handle(error)
                InviteState.Failed(error.message)
            }
        }
    }

    fun revokeInvite(albumId: String) {
        val current = invite as? InviteState.Ready ?: return
        invite = InviteState.Busy
        viewModelScope.launch {
            invite = try {
                repository.revokeInvite(albumId, current.invite.id)
                current.copy(revoked = true)
            } catch (error: GlimpseException) {
                handle(error)
                InviteState.Failed(error.message)
            }
        }
    }

    fun leaveAlbum(albumId: String, onLeft: () -> Unit) {
        if (leaveState == ActionState.Busy) return
        leaveState = ActionState.Busy
        viewModelScope.launch {
            leaveState = try {
                repository.leaveAlbum(albumId)
                ThumbnailCache.clear()
                photosAlbumId = null
                detailAlbumId = null
                faceAlbumId = null
                search = null
                onLeft()
                refreshAlbums()
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    // ----- Deletion (M4, UC-10 and UC-12) -----

    var deleteAlbumState by mutableStateOf<ActionState>(ActionState.Idle)
        private set
    var deletePhotoState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    fun deleteAlbum(albumId: String, onDeleted: () -> Unit) {
        if (deleteAlbumState == ActionState.Busy) return
        deleteAlbumState = ActionState.Busy
        viewModelScope.launch {
            deleteAlbumState = try {
                repository.deleteAlbum(albumId)
                ThumbnailCache.clear()
                photosAlbumId = null
                detailAlbumId = null
                faceAlbumId = null
                search = null
                onDeleted()
                refreshAlbums()
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    fun resetDeletePhoto() {
        if (deletePhotoState != ActionState.Busy) deletePhotoState = ActionState.Idle
        if (retryAnalysisState != ActionState.Busy) retryAnalysisState = ActionState.Idle
    }

    var retryAnalysisState by mutableStateOf<ActionState>(ActionState.Idle)
        private set

    /** Queue a FAILED photo for analysis again; the grid shows "분석 대기" right away. */
    fun retryAnalysis(albumId: String, photoId: String) {
        if (retryAnalysisState == ActionState.Busy) return
        retryAnalysisState = ActionState.Busy
        viewModelScope.launch {
            retryAnalysisState = try {
                val status = repository.retryAnalysis(albumId, photoId)
                (photos as? Loadable.Ready)?.let { current ->
                    if (photosAlbumId == albumId) {
                        photos = Loadable.Ready(current.value.map { if (it.id == photoId) it.copy(status = status) else it })
                    }
                }
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    /** The photo leaves the list at once; the server finishes removing it in the background. */
    fun deletePhoto(albumId: String, photoId: String, onDeleted: () -> Unit) {
        if (deletePhotoState == ActionState.Busy) return
        deletePhotoState = ActionState.Busy
        viewModelScope.launch {
            deletePhotoState = try {
                repository.deletePhoto(albumId, photoId)
                (photos as? Loadable.Ready)?.let { current ->
                    if (photosAlbumId == albumId) photos = Loadable.Ready(current.value.filter { it.id != photoId })
                }
                (search as? Loadable.Ready)?.let { current ->
                    search = Loadable.Ready(current.value.copy(photos = current.value.photos.filter { it.id != photoId }))
                }
                if (photosAlbumId == albumId) loadActivity(albumId)
                onDeleted()
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    // ----- Saving an original (screen S06, FR-09) -----

    var download by mutableStateOf<DownloadState>(DownloadState.Idle)
        private set

    /** Fetch and check the original first; the screen then asks where to save it. */
    fun downloadPhoto(albumId: String, photoId: String) {
        if (download is DownloadState.Busy) return
        download = DownloadState.Busy(photoId)
        viewModelScope.launch {
            download = try {
                DownloadState.Ready(photoId, repository.downloadPhoto(albumId, photoId))
            } catch (error: GlimpseException) {
                handle(error)
                DownloadState.Failed(photoId, error.message)
            }
        }
    }

    /** Called right before the save dialog opens, so rotation does not open it twice. */
    fun downloadLocationRequested() {
        (download as? DownloadState.Ready)?.let { download = DownloadState.ChoosingLocation(it.photoId, it.file) }
    }

    /**
     * [write] stores the bytes where the user chose (null: the user cancelled). "Saved" is shown
     * only after the write succeeded (design section 16).
     */
    fun saveDownload(write: ((ByteArray) -> Unit)?) {
        val pending = download as? DownloadState.ChoosingLocation ?: return
        if (write == null) {
            download = DownloadState.Idle
            return
        }
        download = DownloadState.Busy(pending.photoId)
        viewModelScope.launch {
            download = try {
                withContext(Dispatchers.IO) { write(pending.file.bytes) }
                DownloadState.Saved(pending.photoId)
            } catch (_: Exception) {
                DownloadState.Failed(pending.photoId, "기기에 저장하지 못했어요. 저장 공간을 확인하고 다시 시도해 주세요.")
            }
        }
    }

    fun resetDownload() {
        if (download !is DownloadState.Busy) download = DownloadState.Idle
    }

    // ----- Face profile and my-photo search (M3, screens S05 and S03 "내 사진") -----

    var faceAlbumId by mutableStateOf<String?>(null)
        private set
    var faceProfile by mutableStateOf<Loadable<FaceProfile>>(Loadable.Loading)
        private set
    var faceRegistration by mutableStateOf<UploadState>(UploadState.Idle)
        private set
    var faceDeleteState by mutableStateOf<ActionState>(ActionState.Idle)
        private set
    /** Null until a search has been started for [faceAlbumId]. */
    var search by mutableStateOf<Loadable<SearchResult>?>(null)
        private set

    /** Load the caller's profile for this album; results from another album are cleared. */
    fun openFace(albumId: String) {
        if (faceAlbumId != albumId) {
            faceAlbumId = albumId
            search = null
            lastDecision = null
            decisionError = null
            manualAdd = ManualAddState.Idle
            faceRegistration = UploadState.Idle
            faceDeleteState = ActionState.Idle
        }
        faceProfile = Loadable.Loading
        viewModelScope.launch {
            faceProfile = try {
                Loadable.Ready(repository.faceProfile(albumId))
            } catch (error: GlimpseException) {
                handle(error)
                Loadable.Failed(error.message)
            }
        }
    }

    fun registerFace(albumId: String, read: () -> PhotoFile) {
        if (faceRegistration is UploadState.Reading || faceRegistration is UploadState.InProgress) return
        faceRegistration = UploadState.Reading
        viewModelScope.launch {
            faceRegistration = try {
                val file = withContext(Dispatchers.IO) {
                    try {
                        read()
                    } catch (error: GlimpseException) {
                        throw error
                    } catch (_: Exception) {
                        throw GlimpseException("READ_FAILED", "사진을 읽지 못했어요. 다른 사진을 선택해 주세요.", false)
                    }
                }
                val profile = repository.registerFace(albumId, file) { step ->
                    faceRegistration = UploadState.InProgress(step)
                }
                faceProfile = Loadable.Ready(profile)
                search = null
                UploadState.Done
            } catch (error: GlimpseException) {
                handle(error)
                UploadState.Failed(error.message, error.retryable)
            }
        }
    }

    fun resetFaceRegistration() {
        if (faceRegistration !is UploadState.Reading && faceRegistration !is UploadState.InProgress) {
            faceRegistration = UploadState.Idle
        }
    }

    fun deleteFace(albumId: String) {
        if (faceDeleteState == ActionState.Busy) return
        faceDeleteState = ActionState.Busy
        viewModelScope.launch {
            faceDeleteState = try {
                repository.deleteFace(albumId)
                faceProfile = Loadable.Ready(FaceProfile("REVOKED", null, FACE_CONSENT_VERSION))
                search = null
                faceRegistration = UploadState.Idle
                ActionState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ActionState.Failed(error.message, error.code)
            }
        }
    }

    fun searchMyPhotos(albumId: String) {
        if (search == Loadable.Loading) return
        search = Loadable.Loading
        viewModelScope.launch {
            search = try {
                Loadable.Ready(repository.searchMyPhotos(albumId))
            } catch (error: GlimpseException) {
                handle(error)
                // The profile changed elsewhere (revoked, left): show the registration prompt again.
                if (error.code == "PROFILE_REQUIRED") openFace(albumId)
                Loadable.Failed(error.message)
            }
        }
    }

    // ----- "혹시 이 사진에도 있나요?" candidates (issue #22) -----

    /** The last swipe or button press on a candidate, kept so it can be undone. */
    var lastDecision by mutableStateOf<CandidateDecision?>(null)
        private set
    var decisionError by mutableStateOf<String?>(null)
        private set
    private val deciding = mutableSetOf<String>()

    /**
     * "나 맞아요" (CONFIRMED) or "아니에요" (REJECTED). The card leaves at once and a confirmed
     * photo joins my photos; a failed request puts everything back.
     */
    fun decideCandidate(albumId: String, candidate: CandidatePhoto, decision: MatchDecision) {
        val current = (search as? Loadable.Ready)?.value ?: return
        if (faceAlbumId != albumId || !deciding.add(candidate.id)) return
        decisionError = null
        search = Loadable.Ready(applyDecision(current, candidate, decision))
        lastDecision = CandidateDecision(albumId, candidate, decision)
        viewModelScope.launch {
            try {
                repository.decideMatch(albumId, candidate.id, decision)
                val after = (search as? Loadable.Ready)?.value
                // Only the best ten are sent at a time: fetch the next ones once these are done.
                if (after != null && after.candidates.isEmpty() && after.candidateCount > 0) refreshCandidates(albumId)
            } catch (error: GlimpseException) {
                handle(error)
                (search as? Loadable.Ready)?.let { search = Loadable.Ready(revertDecision(it.value, candidate, decision)) }
                if (lastDecision?.candidate?.id == candidate.id) lastDecision = null
                decisionError = error.message
            } finally {
                deciding.remove(candidate.id)
            }
        }
    }

    /** Undo the last candidate decision: the card comes back on top. */
    fun undoDecision() {
        val last = lastDecision ?: return
        if (faceAlbumId != last.albumId || search !is Loadable.Ready) {
            lastDecision = null // the result it belonged to is gone (new face, new search)
            return
        }
        if (!deciding.add(last.candidate.id)) return
        lastDecision = null
        decisionError = null
        (search as? Loadable.Ready)?.let { search = Loadable.Ready(revertDecision(it.value, last.candidate, last.decision)) }
        viewModelScope.launch {
            try {
                repository.decideMatch(last.albumId, last.candidate.id, null)
            } catch (error: GlimpseException) {
                handle(error)
                (search as? Loadable.Ready)?.let {
                    search = Loadable.Ready(applyDecision(it.value, last.candidate, last.decision))
                }
                decisionError = error.message
            } finally {
                deciding.remove(last.candidate.id)
            }
        }
    }

    fun dismissDecisionError() {
        decisionError = null
    }

    var manualAdd by mutableStateOf<ManualAddState>(ManualAddState.Idle)
        private set

    /** "여기 나도 있어요" from the photo viewer: a photo the search missed goes into my photos. */
    fun addToMyPhotos(albumId: String, photo: AlbumPhoto) {
        if (manualAdd is ManualAddState.Busy) return
        manualAdd = ManualAddState.Busy(photo.id)
        viewModelScope.launch {
            manualAdd = try {
                repository.decideMatch(albumId, photo.id, MatchDecision.CONFIRMED)
                if (faceAlbumId == albumId) refreshSearch(albumId) // keeps the tab counts right
                ManualAddState.Added(photo.id)
            } catch (error: GlimpseException) {
                handle(error)
                if (error.code == "PROFILE_REQUIRED") openFace(albumId)
                ManualAddState.Failed(photo.id, error.message)
            }
        }
    }

    /** Undo "여기 나도 있어요" right after it was pressed. */
    fun undoAddToMyPhotos(albumId: String, photoId: String) {
        if (manualAdd !is ManualAddState.Added) return
        manualAdd = ManualAddState.Busy(photoId)
        viewModelScope.launch {
            manualAdd = try {
                repository.decideMatch(albumId, photoId, null)
                if (faceAlbumId == albumId) refreshSearch(albumId)
                ManualAddState.Idle
            } catch (error: GlimpseException) {
                handle(error)
                ManualAddState.Failed(photoId, error.message)
            }
        }
    }

    fun resetManualAdd() {
        if (manualAdd !is ManualAddState.Busy) manualAdd = ManualAddState.Idle
    }

    /** True when [photoId] is already in my photos as far as the last search knows. */
    fun isInMyPhotos(albumId: String, photoId: String): Boolean =
        faceAlbumId == albumId && (search as? Loadable.Ready)?.value?.photos?.any { it.id == photoId } == true

    /** Search again, keeping the last result on screen until the new one arrives. */
    private fun refreshSearch(albumId: String) {
        if (search !is Loadable.Ready) searchMyPhotos(albumId) else refreshCandidates(albumId)
    }

    private fun refreshCandidates(albumId: String) {
        viewModelScope.launch {
            try {
                val fresh = repository.searchMyPhotos(albumId)
                if (faceAlbumId == albumId && search is Loadable.Ready) search = Loadable.Ready(fresh)
            } catch (error: GlimpseException) {
                handle(error)
            }
        }
    }

    var dateDraft by mutableStateOf<PhotoDateDraft?>(null)
        private set
    private var dateJob: Job? = null

    fun editDates(albumId: String, rows: List<AlbumPhoto>) {
        if (dateDraft?.saving != true && rows.isNotEmpty()) dateDraft = PhotoDateDraft(albumId, rows)
    }

    fun dismissDates() {
        if (dateDraft?.saving != true) dateDraft = null
    }

    fun stageDate(ids: Set<String>, day: String?) {
        val draft = dateDraft ?: return
        if (draft.saving) return
        val changes = draft.changes.toMutableMap()
        for (photo in draft.photos.filter { it.id in ids }) {
            if (photo.organizeDate == day) changes.remove(photo.id) else changes[photo.id] = day
        }
        dateDraft = draft.copy(changes = changes, error = null)
    }

    fun commitDates() {
        val draft = dateDraft ?: return
        if (draft.saving || draft.changes.isEmpty()) return
        dateDraft = draft.copy(saving = true, error = null)
        dateJob = viewModelScope.launch {
            val saved = mutableSetOf<String>()
            var message = ""
            for ((id, day) in draft.changes) {
                try {
                    repository.setPhotoDate(draft.albumId, id, day)
                    saved.add(id)
                } catch (error: GlimpseException) {
                    if (error.code == "SESSION_EXPIRED") {
                        handle(error)
                        return@launch
                    }
                    message = error.message
                }
            }
            fun updated(photo: AlbumPhoto) =
                if (photo.id in saved) photo.copy(organizeDate = draft.changes[photo.id]) else photo
            if (photosAlbumId == draft.albumId) (photos as? Loadable.Ready)?.let { current ->
                photos = Loadable.Ready(current.value.map(::updated))
            }
            val remaining = draft.changes - saved
            dateDraft = if (remaining.isEmpty()) null else draft.copy(
                photos = draft.photos.map(::updated), changes = remaining,
                error = "날짜 변경 실패 ${remaining.size}장 · $message",
            )
        }
    }

    var batchSave by mutableStateOf<BatchSaveProgress?>(null)
        private set
    private var batchJob: Job? = null

    fun saveOriginals(albumId: String, ids: List<String>, write: (DownloadedPhoto) -> Unit) {
        if (batchSave?.busy == true || !signedIn || faceAlbumId != albumId) return
        val results = (search as? Loadable.Ready)?.value?.photos ?: return
        val targets = batchTargets(ids, results.map { it.id })
        if (targets.isEmpty()) return
        val initial = BatchSaveProgress(albumId, targets.size)
        batchSave = initial
        batchJob = viewModelScope.launch {
            try {
                saveBatch(targets, initial, save = { id ->
                    val original = repository.downloadPhoto(albumId, id)
                    withContext(Dispatchers.IO) { write(original) }
                }, onProgress = { batchSave = it })
            } catch (error: GlimpseException) {
                handle(error)
            }
        }
    }

    fun signOut() {
        dateJob?.cancel()
        dateDraft = null
        batchJob?.cancel()
        batchSave = null
        renameTarget = null
        renameState = ActionState.Idle
        signedInEmail = ""
        createdDraft = null
        glassSession = GlassSessionState()
        repository.signOut()
        ThumbnailCache.clear()
        photosJob?.cancel()
        activityJob?.cancel()
        activity = null
        signedIn = repository.isSignedIn
        albums = Loadable.Loading
        photos = Loadable.Loading
        photosAlbumId = null
        uploads = emptyList()
        uploadsAlbumId = null
        createState = ActionState.Idle
        detailAlbumId = null
        detail = Loadable.Loading
        invite = InviteState.None
        leaveState = ActionState.Idle
        joinState = ActionState.Idle
        authState = ActionState.Idle
        faceAlbumId = null
        faceProfile = Loadable.Loading
        faceRegistration = UploadState.Idle
        faceDeleteState = ActionState.Idle
        search = null
        lastDecision = null
        decisionError = null
        manualAdd = ManualAddState.Idle
        deleteAlbumState = ActionState.Idle
        deletePhotoState = ActionState.Idle
        retryAnalysisState = ActionState.Idle
        download = DownloadState.Idle
        // A pending invite stays, so the next account to sign in can still accept it.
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

    var createdDraft by mutableStateOf<String?>(null)
        private set

    fun createAlbum(title: String, requestId: String, onCreated: (String) -> Unit) {
        if (createState == ActionState.Busy) return
        createState = ActionState.Busy
        viewModelScope.launch {
            createState = try {
                val albumId = repository.createAlbum(title, requestId)
                val known = (albums as? Loadable.Ready)?.value.orEmpty()
                val fresh = try {
                    repository.albums()
                } catch (error: GlimpseException) {
                    if (error.code == "SESSION_EXPIRED") throw error
                    known
                }
                val created = Album(albumId, title, "ACTIVE", "OWNER")
                albums = Loadable.Ready(if (fresh.any { it.id == albumId }) fresh else listOf(created) + fresh)
                createdDraft = requestId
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
        loadActivity(albumId)
    }

    // ----- Album activity: who shared, who is in the photos (refreshed with the photo list) -----

    /** Null while there is nothing to show (preview mode, other album, or it failed: it is optional). */
    var activity by mutableStateOf<AlbumActivity?>(null)
        private set
    private var activityJob: Job? = null

    private fun loadActivity(albumId: String) {
        activityJob?.cancel()
        activity = null
        if (!repository.isRemote) return
        activityJob = viewModelScope.launch {
            activity = try {
                repository.albumActivity(albumId).takeIf { photosAlbumId == albumId }
            } catch (error: GlimpseException) {
                handle(error)
                null
            }
        }
    }

    // ----- Several photos at once (screen S04) -----

    /** Picked photos with their own progress; survives rotation and leaving the screen mid-upload. */
    var uploads by mutableStateOf<List<UploadItem>>(emptyList())
        private set
    var uploadRunning by mutableStateOf(false)
        private set
    private var uploadsAlbumId: String? = null

    /** A new pick for [albumId]. Ignored while uploading, so the running list never changes under it. */
    fun selectUploads(albumId: String, uris: List<String>) {
        if (uploadRunning) return
        val current = if (uploadsAlbumId == albumId) uploads else emptyList()
        uploadsAlbumId = albumId
        uploads = mergeSelection(current, uris)
    }

    fun removeUpload(uri: String) {
        if (!uploadRunning) uploads = uploads.filterNot { it.uri == uri }
    }

    /** Opening the upload screen for another album starts empty; the same album keeps its list. */
    fun openUploads(albumId: String) {
        if (!uploadRunning && uploadsAlbumId != albumId) {
            uploadsAlbumId = albumId
            uploads = emptyList()
        }
    }

    fun clearUploads() {
        if (!uploadRunning) uploads = emptyList()
    }

    /** Uploads every waiting or retryable photo, or just [only]. [read] runs on a background thread. */
    fun startUploads(albumId: String, only: String? = null, read: (String) -> PhotoFile) {
        if (uploadRunning || uploadsAlbumId != albumId) return
        uploadRunning = true
        viewModelScope.launch {
            try {
                runUploads(uploads, only, update = { uri, state ->
                    uploads = uploads.map { if (it.uri == uri) it.copy(state = state) else it }
                }) { item, onStep ->
                    val file = withContext(Dispatchers.IO) {
                        try {
                            read(item.uri)
                        } catch (error: GlimpseException) {
                            throw error
                        } catch (_: Exception) {
                            throw GlimpseException("READ_FAILED", "사진을 읽지 못했어요. 다른 사진을 선택해 주세요.", false)
                        }
                    }
                    repository.upload(albumId, file, item.requestId, onStep)
                }
            } catch (error: GlimpseException) {
                handle(error)
            } finally {
                uploadRunning = false
            }
            // Refresh only the album still on screen; the user may have moved on meanwhile.
            if (signedIn && photosAlbumId == albumId && uploads.any { it.state == UploadState.Done }) loadPhotos(albumId)
        }
    }

    private fun handle(error: GlimpseException) {
        if (error.code == "SESSION_EXPIRED") signOut()
    }

    // Last, so every property above is initialized before the first load runs.
    init {
        if (signedIn) refreshAlbums()
    }
}
