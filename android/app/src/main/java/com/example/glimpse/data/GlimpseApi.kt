package com.example.glimpse.data

import java.io.IOException
import java.net.URLEncoder
import org.json.JSONException
import org.json.JSONObject

/** Client for the M1 API (backend/README.md). Every call blocks; call it off the main thread. */
class GlimpseApi(
    private val baseUrl: String,
    private val transport: HttpTransport,
    private val session: Session,
) {
    fun listAlbums(): List<Album> {
        val items = call("GET", "/albums?limit=100").optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            Album(item.getString("albumId"), item.getString("title"), item.getString("status"), item.getString("role"))
        }
    }

    fun createAlbum(title: String, requestId: String): String =
        call("POST", "/albums", JSONObject().put("title", title).put("requestId", requestId))
            .getString("albumId")

    fun listPhotos(albumId: String): List<AlbumPhoto> {
        val items = call("GET", "/albums/${segment(albumId)}/photos?limit=100").optJSONArray("items")
            ?: return emptyList()
        return (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            AlbumPhoto(
                item.getString("photoId"),
                item.getString("status"),
                item.getString("createdAt"),
                item.getString("displayUrl"),
            )
        }
    }

    fun requestUpload(albumId: String, file: PhotoFile, requestId: String): UploadTicket {
        val body = JSONObject()
            .put("fileName", file.name)
            .put("mimeType", file.mimeType)
            .put("byteSize", file.bytes.size)
            .put("checksumSha256", file.checksumSha256)
            .put("requestId", requestId)
        val json = call("POST", "/albums/${segment(albumId)}/photos/uploads", body)
        val headers = json.optJSONObject("requiredHeaders")
        return UploadTicket(
            photoId = json.getString("photoId"),
            uploadUrl = json.getString("uploadUrl"),
            method = json.optString("method", "PUT"),
            headers = headers?.keys()?.asSequence()?.associateWith { headers.getString(it) } ?: emptyMap(),
        )
    }

    /** Sends the original straight to S3. The URL carries its own signature, so no token is attached. */
    fun putToStorage(ticket: UploadTicket, bytes: ByteArray) {
        val response = try {
            transport.execute(ticket.method, ticket.uploadUrl, ticket.headers, bytes)
        } catch (_: IOException) {
            throw GlimpseException.network()
        }
        if (response.status !in 200..299) {
            throw GlimpseException("UPLOAD_FAILED", "사진을 올리지 못했어요. 다시 시도해 주세요.", retryable = true, status = response.status)
        }
    }

    fun albumDetail(albumId: String): AlbumDetail {
        val json = call("GET", "/albums/${segment(albumId)}")
        return AlbumDetail(
            Album(json.getString("albumId"), json.getString("title"), json.getString("status"), json.getString("role")),
            json.optInt("memberCount", 1),
        )
    }

    fun createInvite(albumId: String): Invite {
        val json = call("POST", "/albums/${segment(albumId)}/invites")
        return Invite(json.getString("inviteId"), json.getString("inviteUrl"), json.getString("expiresAt"))
    }

    fun revokeInvite(albumId: String, inviteId: String) {
        call("DELETE", "/albums/${segment(albumId)}/invites/${segment(inviteId)}")
    }

    /** Returns the joined album. Joining again is harmless and returns the same album. */
    fun acceptInvite(token: String): Album {
        val json = call("POST", "/invitations/accept", JSONObject().put("token", token))
        return Album(json.getString("albumId"), json.getString("title"), "ACTIVE", json.getString("role"))
    }

    fun leaveAlbum(albumId: String) {
        call("DELETE", "/albums/${segment(albumId)}/members/me")
    }

    fun complete(albumId: String, photoId: String, requestId: String): String =
        call(
            "POST",
            "/albums/${segment(albumId)}/photos/${segment(photoId)}/complete",
            JSONObject().put("requestId", requestId),
        ).getString("status")

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        var response = send(method, path, body, session.accessToken())
        if (response.status == 401) {
            response = send(method, path, body, session.accessToken(forceRefresh = true))
        }
        if (response.status == 401) {
            session.signOut()
            throw GlimpseException.sessionExpired()
        }
        val json = try {
            JSONObject(response.text.ifBlank { "{}" })
        } catch (_: JSONException) {
            throw GlimpseException.unexpected(response.status)
        }
        if (response.status !in 200..299) {
            val code = json.optString("code").ifEmpty { "HTTP_${response.status}" }
            val message = json.optString("message").takeIf { it.isNotBlank() && json.has("code") }
                ?: throw GlimpseException.unexpected(response.status)
            throw GlimpseException(code, message, json.optBoolean("retryable", response.status >= 500), response.status)
        }
        return json
    }

    private fun send(method: String, path: String, body: JSONObject?, token: String): HttpResponse {
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            put("Accept", "application/json")
            if (body != null) put("Content-Type", "application/json; charset=utf-8")
        }
        return try {
            transport.execute(method, baseUrl + path, headers, body?.toString()?.toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
            throw GlimpseException.network()
        }
    }

    private fun segment(value: String) = URLEncoder.encode(value, "UTF-8")
}
