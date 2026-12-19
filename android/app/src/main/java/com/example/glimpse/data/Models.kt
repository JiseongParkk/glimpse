package com.example.glimpse.data

data class Album(val id: String, val title: String, val status: String, val role: String)

data class AlbumPhoto(val id: String, val status: String, val createdAt: String, val displayUrl: String)

data class UploadTicket(val photoId: String, val uploadUrl: String, val method: String, val headers: Map<String, String>)

enum class UploadStep { REQUESTING, UPLOADING, CONFIRMING }

data class AlbumDetail(val album: Album, val memberCount: Int)

data class Invite(val id: String, val url: String, val expiresAt: String)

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
