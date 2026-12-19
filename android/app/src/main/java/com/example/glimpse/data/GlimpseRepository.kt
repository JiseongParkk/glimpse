package com.example.glimpse.data

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface GlimpseRepository {
    /** False in local preview mode, where nothing is sent to a server. */
    val isRemote: Boolean
    val isSignedIn: Boolean
    val accountEmail: String? get() = null

    suspend fun signIn(email: String, password: String)
    fun signOut()
    suspend fun albums(): List<Album>
    suspend fun createAlbum(title: String, requestId: String): String
    suspend fun photos(albumId: String): List<AlbumPhoto>

    /** Request URL → PUT original → complete. Safe to call again with the same [requestId]. */
    suspend fun upload(albumId: String, file: PhotoFile, requestId: String, onStep: (UploadStep) -> Unit)

    // Accounts and sharing (M2). Preview mode has no server, so these are unavailable there.
    suspend fun signUp(email: String, password: String): Unit = throw previewOnly()
    suspend fun confirmSignUp(email: String, code: String): Unit = throw previewOnly()
    suspend fun resendCode(email: String): Unit = throw previewOnly()
    suspend fun forgotPassword(email: String): Unit = throw previewOnly()
    suspend fun confirmForgotPassword(email: String, code: String, newPassword: String): Unit = throw previewOnly()
    suspend fun renameAlbum(albumId: String, title: String): String = throw previewOnly()

    suspend fun albumDetail(albumId: String): AlbumDetail = throw previewOnly()
    suspend fun createInvite(albumId: String): Invite = throw previewOnly()
    suspend fun revokeInvite(albumId: String, inviteId: String): Unit = throw previewOnly()
    suspend fun acceptInvite(token: String): Album = throw previewOnly()
    suspend fun leaveAlbum(albumId: String): Unit = throw previewOnly()

    // Face profile and search (M3).
    suspend fun faceProfile(albumId: String): FaceProfile = throw previewOnly()

    /** Upload the reference photo and register it with consent. Steps reuse [UploadStep]. */
    suspend fun registerFace(albumId: String, file: PhotoFile, onStep: (UploadStep) -> Unit): FaceProfile =
        throw previewOnly()

    suspend fun deleteFace(albumId: String): Unit = throw previewOnly()
    suspend fun searchMyPhotos(albumId: String): SearchResult = throw previewOnly()

    /** "나 맞아요" / "아니에요" / "여기 나도 있어요", or undo with null. True when now in my photos. */
    suspend fun decideMatch(albumId: String, photoId: String, decision: MatchDecision?): Boolean =
        throw previewOnly()

    /** The confirmed original, checked against its checksum (screen S06, AT-08). */
    suspend fun downloadPhoto(albumId: String, photoId: String): DownloadedPhoto = throw previewOnly()

    suspend fun albumActivity(albumId: String): AlbumActivity = throw previewOnly()

    /** Analyze a FAILED photo again (uploader or owner). Returns the photo's new status. */
    suspend fun retryAnalysis(albumId: String, photoId: String): String = throw previewOnly()

    suspend fun setPhotoDate(albumId: String, photoId: String, day: String?): Unit = throw previewOnly()

    // Deletion (M4).
    suspend fun deletePhoto(albumId: String, photoId: String): Unit = throw previewOnly()
    suspend fun deleteAlbum(albumId: String): Unit = throw previewOnly()
}

private fun previewOnly() =
    GlimpseException("PREVIEW_MODE", "서버에 연결한 뒤 사용할 수 있어요.", retryable = false)

class RemoteGlimpseRepository(private val session: Session, private val api: GlimpseApi) : GlimpseRepository {
    override val isRemote = true
    override val isSignedIn: Boolean get() = session.isSignedIn
    override val accountEmail: String? get() = session.email

    override suspend fun signIn(email: String, password: String) = io { session.signIn(email, password) }

    override fun signOut() = session.signOut()

    override suspend fun albums() = io { api.listAlbums() }

    override suspend fun createAlbum(title: String, requestId: String) = io { api.createAlbum(title, requestId) }

    override suspend fun photos(albumId: String) = io { api.listPhotos(albumId) }

    override suspend fun upload(albumId: String, file: PhotoFile, requestId: String, onStep: (UploadStep) -> Unit) {
        onStep(UploadStep.REQUESTING)
        val ticket = try {
            io { api.requestUpload(albumId, file, requestId) }
        } catch (error: GlimpseException) {
            // A retry after an earlier attempt already finished: nothing left to do.
            if (error.code == "ALREADY_COMPLETED") return
            throw error
        }
        onStep(UploadStep.UPLOADING)
        io { api.putToStorage(ticket, file.bytes) }
        onStep(UploadStep.CONFIRMING)
        io { api.complete(albumId, ticket.photoId, requestId) }
    }

    override suspend fun signUp(email: String, password: String) = io { session.signUp(email, password) }

    override suspend fun confirmSignUp(email: String, code: String) = io { session.confirmSignUp(email, code) }

    override suspend fun resendCode(email: String) = io { session.resendCode(email) }

    override suspend fun forgotPassword(email: String) = io { session.forgotPassword(email) }

    override suspend fun confirmForgotPassword(email: String, code: String, newPassword: String) =
        io { session.confirmForgotPassword(email, code, newPassword) }

    override suspend fun renameAlbum(albumId: String, title: String) = io { api.renameAlbum(albumId, title) }

    override suspend fun albumDetail(albumId: String) = io { api.albumDetail(albumId) }

    override suspend fun createInvite(albumId: String) = io { api.createInvite(albumId) }

    override suspend fun revokeInvite(albumId: String, inviteId: String) = io { api.revokeInvite(albumId, inviteId) }

    override suspend fun acceptInvite(token: String) = io { api.acceptInvite(token) }

    override suspend fun leaveAlbum(albumId: String) = io { api.leaveAlbum(albumId) }

    override suspend fun faceProfile(albumId: String) = io { api.faceProfile(albumId) }

    override suspend fun registerFace(albumId: String, file: PhotoFile, onStep: (UploadStep) -> Unit): FaceProfile {
        onStep(UploadStep.REQUESTING)
        val (referenceId, ticket) = io { api.requestReferenceUpload(albumId, file) }
        onStep(UploadStep.UPLOADING)
        io { api.putToStorage(ticket, file.bytes) }
        onStep(UploadStep.CONFIRMING)
        return io { api.registerProfile(albumId, referenceId, FACE_CONSENT_VERSION) }
    }

    override suspend fun deleteFace(albumId: String) = io { api.deleteProfile(albumId) }

    override suspend fun searchMyPhotos(albumId: String) = io { api.search(albumId) }

    override suspend fun decideMatch(albumId: String, photoId: String, decision: MatchDecision?) =
        io { api.decideMatch(albumId, photoId, decision) }

    override suspend fun downloadPhoto(albumId: String, photoId: String) =
        io { api.fetchOriginal(api.downloadTicket(albumId, photoId)) }

    override suspend fun setPhotoDate(albumId: String, photoId: String, day: String?) =
        io { api.setPhotoDate(albumId, photoId, day) }

    override suspend fun retryAnalysis(albumId: String, photoId: String) = io { api.retryAnalysis(albumId, photoId) }

    override suspend fun albumActivity(albumId: String) = io { api.albumActivity(albumId) }

    override suspend fun deletePhoto(albumId: String, photoId: String) = io { api.deletePhoto(albumId, photoId) }

    override suspend fun deleteAlbum(albumId: String) = io { api.deleteAlbum(albumId) }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (error: GlimpseException) {
            throw error
        } catch (_: java.io.IOException) {
            throw GlimpseException.network()
        } catch (_: org.json.JSONException) {
            throw GlimpseException.unexpected()
        }
    }
}

/** Keeps albums in memory so the screens can be tried without a deployed backend. */
class LocalPreviewRepository : GlimpseRepository {
    private val albums = mutableListOf<Album>()
    private val requests = mutableMapOf<String, String>()

    override val isRemote = false
    override val isSignedIn = true

    override suspend fun signIn(email: String, password: String) = Unit

    override fun signOut() = Unit

    override suspend fun albums(): List<Album> = synchronized(albums) { albums.toList() }

    override suspend fun createAlbum(title: String, requestId: String): String = synchronized(albums) {
        requests.getOrPut(requestId) {
            UUID.randomUUID().toString().also { albums.add(0, Album(it, title, "ACTIVE", "OWNER")) }
        }
    }

    override suspend fun renameAlbum(albumId: String, title: String): String = synchronized(albums) {
        val index = albums.indexOfFirst { it.id == albumId }
        if (index < 0) throw GlimpseException("NOT_FOUND", "앨범을 찾을 수 없어요.", retryable = false)
        albums[index] = albums[index].copy(title = title)
        title
    }

    override suspend fun photos(albumId: String): List<AlbumPhoto> = emptyList()

    override suspend fun deleteAlbum(albumId: String) = synchronized(albums) {
        albums.removeAll { it.id == albumId }
        Unit
    }

    override suspend fun upload(albumId: String, file: PhotoFile, requestId: String, onStep: (UploadStep) -> Unit) {
        throw GlimpseException("PREVIEW_MODE", "미리보기 모드에서는 사진을 올릴 수 없어요.", retryable = false)
    }
}

object GlimpseServices {
    /** One repository per process, so a screen rotation keeps the signed-in session. */
    val repository: GlimpseRepository by lazy {
        val config = GlimpseConfig.fromBuildConfig()
        if (!config.isConfigured) {
            LocalPreviewRepository()
        } else {
            val transport = UrlConnectionTransport()
            val session = Session(CognitoAuth(config, transport))
            RemoteGlimpseRepository(session, GlimpseApi(config.apiBaseUrl, transport, session))
        }
    }
}
