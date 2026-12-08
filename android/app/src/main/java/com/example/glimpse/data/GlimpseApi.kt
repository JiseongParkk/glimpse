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

    fun renameAlbum(albumId: String, title: String): String =
        call("PUT", "/albums/${segment(albumId)}/title", JSONObject().put("title", title)).getString("title")

    fun listPhotos(albumId: String): List<AlbumPhoto> {
        val path = "/albums/${segment(albumId)}/photos?limit=100"
        val photos = linkedMapOf<String, AlbumPhoto>()
        var cursor: String? = null
        do {
            val page = call("GET", path + (cursor?.let { "&nextToken=${segment(it)}" } ?: ""))
            val items = page.optJSONArray("items") ?: org.json.JSONArray()
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                val id = item.getString("photoId")
                photos[id] = AlbumPhoto(id, item.getString("status"), item.getString("createdAt"),
                    item.getString("displayUrl"), item.optBoolean("uploadedByMe", false),
                    if (item.isNull("uploaderName")) null else item.getString("uploaderName"),
                    if (item.isNull("organizeDate")) null else item.getString("organizeDate"))
            }
            cursor = if (page.isNull("nextToken")) null else page.getString("nextToken").ifEmpty { null }
        } while (cursor != null)
        return photos.values.toList()
    }

    fun setPhotoDate(albumId: String, photoId: String, day: String?) {
        call("PUT", "/albums/${segment(albumId)}/photos/${segment(photoId)}/date",
            JSONObject().put("organizeDate", day ?: JSONObject.NULL))
    }

    fun downloadTicket(albumId: String, photoId: String): DownloadTicket {
        val json = call("GET", "/albums/${segment(albumId)}/photos/${segment(photoId)}/download")
        return DownloadTicket(
            url = json.getString("downloadUrl"),
            fileName = json.optString("fileName", "glimpse-$photoId.jpg"),
            mimeType = json.optString("mimeType", "image/jpeg"),
            checksumSha256 = json.getString("checksumSha256"),
        )
    }

    /** Fetches the original from S3 (signed URL, no token) and refuses anything but the confirmed bytes. */
    fun fetchOriginal(ticket: DownloadTicket): DownloadedPhoto {
        val response = try {
            transport.execute("GET", ticket.url, emptyMap(), null)
        } catch (_: IOException) {
            throw GlimpseException.network()
        }
        if (response.status !in 200..299) {
            throw GlimpseException("DOWNLOAD_FAILED", "원본을 받지 못했어요. 다시 시도해 주세요.", retryable = true, status = response.status)
        }
        if (sha256Base64(response.body) != ticket.checksumSha256) {
            throw GlimpseException("CHECKSUM_MISMATCH", "받은 파일이 원본과 달라요. 다시 시도해 주세요.", retryable = true)
        }
        return DownloadedPhoto(ticket.fileName, ticket.mimeType, response.body)
    }

    /** Who shared photos and, for members who consented, how many photos they appear in. */
    fun albumActivity(albumId: String): AlbumActivity {
        val json = call("GET", "/albums/${segment(albumId)}/activity")
        val rows = json.optJSONArray("members")
        val members = (0 until (rows?.length() ?: 0)).map { index ->
            val row = rows!!.getJSONObject(index)
            MemberActivity(
                name = if (row.isNull("name")) null else row.optString("name").ifBlank { null },
                isMe = row.optBoolean("isMe", false),
                uploadCount = row.optInt("uploadCount", 0),
                faceRegistered = row.optBoolean("faceRegistered", false),
                // isNull is also true when the key is missing.
                appearanceCount = if (row.isNull("appearanceCount")) null else row.getInt("appearanceCount"),
                matching = row.optBoolean("matching", false),
            )
        }
        return AlbumActivity(
            memberCount = json.optInt("memberCount", members.size),
            sharedMemberCount = json.optInt("sharedMemberCount", 0),
            photoCount = json.optInt("photoCount", 0),
            analyzingCount = json.optInt("analyzingCount", 0),
            members = members,
        )
    }

    /** Queues a photo whose analysis FAILED once more; returns the photo's new status. */
    fun retryAnalysis(albumId: String, photoId: String): String =
        call("POST", "/albums/${segment(albumId)}/photos/${segment(photoId)}/analysis", JSONObject())
            .optString("status", "QUEUED")

    /** Hides the photo at once; the server removes the file and face data afterwards (202). */
    fun deletePhoto(albumId: String, photoId: String) {
        call("DELETE", "/albums/${segment(albumId)}/photos/${segment(photoId)}")
    }

    /** Owner only. Every member loses access at once; cleanup continues on the server. */
    fun deleteAlbum(albumId: String) {
        call("DELETE", "/albums/${segment(albumId)}")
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

    fun faceProfile(albumId: String): FaceProfile =
        parseProfile(call("GET", "/albums/${segment(albumId)}/face-profile"))

    /** Upload URL for the caller's own face reference photo (never shown to other members). */
    fun requestReferenceUpload(albumId: String, file: PhotoFile): Pair<String, UploadTicket> {
        val json = call(
            "POST", "/albums/${segment(albumId)}/face-profile/uploads",
            JSONObject().put("mimeType", file.mimeType).put("byteSize", file.bytes.size),
        )
        val headers = json.optJSONObject("requiredHeaders")
        val referenceId = json.getString("referenceId")
        return referenceId to UploadTicket(
            photoId = referenceId,
            uploadUrl = json.getString("uploadUrl"),
            method = json.optString("method", "PUT"),
            headers = headers?.keys()?.asSequence()?.associateWith { headers.getString(it) } ?: emptyMap(),
        )
    }

    fun registerProfile(albumId: String, referenceId: String, consentVersion: String): FaceProfile =
        parseProfile(
            call(
                "PUT", "/albums/${segment(albumId)}/face-profile",
                JSONObject().put("referenceId", referenceId).put("consentVersion", consentVersion).put("accepted", true),
            )
        )

    fun deleteProfile(albumId: String) {
        call("DELETE", "/albums/${segment(albumId)}/face-profile")
    }

    fun search(albumId: String): SearchResult {
        val json = call("POST", "/albums/${segment(albumId)}/searches", JSONObject())
        val items = json.optJSONArray("items")
        val photos = if (items == null) emptyList() else (0 until items.length()).map { index ->
            val item = items.getJSONObject(index)
            FoundPhoto(
                id = item.getString("photoId"),
                similarity = if (item.isNull("similarity")) null else item.getDouble("similarity"),
                displayUrl = item.getString("displayUrl"),
                confirmed = item.optBoolean("confirmed", false),
            )
        }
        val found = json.optJSONArray("candidates")
        val candidates = if (found == null) emptyList() else (0 until found.length()).map { index ->
            val item = found.getJSONObject(index)
            val box = item.optJSONObject("faceBox")?.let {
                MatchedFace(it.optDouble("left").toFloat(), it.optDouble("top").toFloat(),
                    it.optDouble("width").toFloat(), it.optDouble("height").toFloat())
            }?.takeIf { listOf(it.left, it.top, it.width, it.height).none(Float::isNaN) }
            CandidatePhoto(item.getString("photoId"), item.getString("displayUrl"), box)
        }
        return SearchResult(
            photos = photos,
            truncated = json.optBoolean("truncated", false),
            pendingCount = json.optInt("pendingCount", 0),
            candidates = candidates,
            candidateCount = json.optInt("candidateCount", candidates.size),
        )
    }

    /** Confirm or reject a candidate, add a photo by hand (CONFIRMED), or undo (null). Returns "in my photos". */
    fun decideMatch(albumId: String, photoId: String, decision: MatchDecision?): Boolean =
        call(
            "PUT", "/albums/${segment(albumId)}/face-profile/matches/${segment(photoId)}",
            JSONObject().put("decision", decision?.name ?: JSONObject.NULL),
        ).optBoolean("inMyPhotos", false)

    private fun parseProfile(json: JSONObject) = FaceProfile(
        status = json.optString("status", "NONE"),
        consentedAt = json.optString("consentedAt").ifEmpty { null },
        currentConsentVersion = json.optString("currentConsentVersion", FACE_CONSENT_VERSION),
    )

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
