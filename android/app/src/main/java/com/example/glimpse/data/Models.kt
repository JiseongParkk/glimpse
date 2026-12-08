package com.example.glimpse.data

data class Album(val id: String, val title: String, val status: String, val role: String)

data class AlbumPhoto(
    val id: String,
    val status: String,
    val createdAt: String,
    val displayUrl: String,
    val uploadedByMe: Boolean = false,
    /** The uploader's name in this album, or null when the server does not know it. */
    val uploaderName: String? = null,
    val organizeDate: String? = null,
)

/** Where to fetch an original and what it must be: the confirmed version's checksum (AT-08). */
data class DownloadTicket(val url: String, val fileName: String, val mimeType: String, val checksumSha256: String)

/** An original that arrived intact and is ready to be written where the user chose. */
class DownloadedPhoto(val fileName: String, val mimeType: String, val bytes: ByteArray)

data class UploadTicket(val photoId: String, val uploadUrl: String, val method: String, val headers: Map<String, String>)

enum class UploadStep { REQUESTING, UPLOADING, CONFIRMING }

data class AlbumDetail(val album: Album, val memberCount: Int)

/**
 * One current member in the album activity. [appearanceCount] is null for members who did not
 * register a face: they are never looked for, so there is no count (not zero).
 */
data class MemberActivity(
    val name: String?,
    val isMe: Boolean,
    val uploadCount: Int,
    val faceRegistered: Boolean,
    val appearanceCount: Int?,
    val matching: Boolean,
)

data class AlbumActivity(
    val memberCount: Int,
    val sharedMemberCount: Int,
    val photoCount: Int,
    val analyzingCount: Int,
    val members: List<MemberActivity>,
)

data class Invite(val id: String, val url: String, val expiresAt: String)

/** The consent text shown in the app; must match the server's current version (design section 19). */
const val FACE_CONSENT_VERSION = "glimpse-face-2026-11-v2"

/** status: NONE, READY, REVOKING or REVOKED. */
data class FaceProfile(val status: String, val consentedAt: String?, val currentConsentVersion: String) {
    val isReady: Boolean get() = status == "READY"
}

/** [similarity] is null for a photo the member added by hand ("여기 나도 있어요"). */
data class FoundPhoto(
    val id: String,
    val similarity: Double?,
    val displayUrl: String,
    val confirmed: Boolean = false,
)

/** Where the matched face is, as fractions of the photo's width and height. */
data class MatchedFace(val left: Float, val top: Float, val width: Float, val height: Float)

/** "혹시 이 사진에도 있나요?" (issue #22). No score: the member decides. */
data class CandidatePhoto(val id: String, val displayUrl: String, val faceBox: MatchedFace?)

/** Server side values for a candidate decision; null undoes it. */
enum class MatchDecision { CONFIRMED, REJECTED }

/**
 * [pendingCount] photos are not analyzed yet and so cannot appear in [photos].
 * [candidates] holds the best few of [candidateCount] photos to confirm or reject.
 */
data class SearchResult(
    val photos: List<FoundPhoto>,
    val truncated: Boolean,
    val pendingCount: Int,
    val candidates: List<CandidatePhoto> = emptyList(),
    val candidateCount: Int = candidates.size,
)

/** Invite links look like `glimpse://invite?token=…`; a bare token is accepted too. */
object InviteLinks {
    private val tokenPattern = Regex("^[A-Za-z0-9_-]{20,128}$")
    private val tokenParameter = Regex("[?&]token=([A-Za-z0-9_-]{20,128})(?:[&#]|$)")

    /** The token in [text], or null when it is not an invite link. */
    fun parseToken(text: String): String? {
        val trimmed = text.trim()
        if (tokenPattern.matches(trimmed)) return trimmed
        return tokenParameter.find(trimmed)?.groupValues?.get(1)
    }
}
