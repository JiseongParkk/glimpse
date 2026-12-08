package com.example.glimpse.data

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceApiTest {
    private val transport = FakeTransport()
    private val session = Session(CognitoAuth(testConfig, transport) { 0L }) { 0L }
    private val api = GlimpseApi(testConfig.apiBaseUrl, transport, session)
    private val repository = RemoteGlimpseRepository(session, api)
    private val albumId = "0b6f2c44-6e1a-4c55-9a1e-2b2f9c0d1e11"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 9)

    private fun signIn() {
        transport.respond(200, tokenResponse("access-1"))
        session.signIn("a@example.com", "pw")
        transport.requests.clear()
    }

    @Test
    fun profileWithoutRegistrationIsNone() {
        signIn()
        transport.respond(200, """{"status":"NONE","currentConsentVersion":"$FACE_CONSENT_VERSION"}""")
        val profile = api.faceProfile(albumId)
        assertEquals("NONE", profile.status)
        assertFalse(profile.isReady)
        assertNull(profile.consentedAt)
        assertEquals("https://api.example.test/v1/albums/$albumId/face-profile", transport.requests.single().url)
    }

    @Test
    fun registerUploadsReferenceThenSendsConsent() = runTest {
        signIn()
        transport.respond(201, """{"referenceId":"abc123","uploadUrl":"https://bucket.s3.test/ref?sig=1","method":"PUT","requiredHeaders":{"Content-Type":"image/jpeg"}}""")
        transport.respond(200)
        transport.respond(200, """{"status":"READY","consentVersion":"$FACE_CONSENT_VERSION","consentedAt":"2026-11-21T12:00:00Z","currentConsentVersion":"$FACE_CONSENT_VERSION"}""")
        val steps = mutableListOf<UploadStep>()

        val profile = repository.registerFace(albumId, PhotoFile("me.jpg", "image/jpeg", jpeg)) { steps += it }

        assertTrue(profile.isReady)
        assertEquals(listOf(UploadStep.REQUESTING, UploadStep.UPLOADING, UploadStep.CONFIRMING), steps)
        val (request, put, register) = transport.requests
        assertEquals("https://api.example.test/v1/albums/$albumId/face-profile/uploads", request.url)
        assertEquals(jpeg.size, JSONObject(request.text!!).getInt("byteSize"))
        assertEquals("https://bucket.s3.test/ref?sig=1", put.url)
        assertNull(put.headers["Authorization"])
        assertEquals("PUT", register.method)
        val body = JSONObject(register.text!!)
        assertEquals("abc123", body.getString("referenceId"))
        assertEquals(FACE_CONSENT_VERSION, body.getString("consentVersion"))
        assertTrue(body.getBoolean("accepted"))
    }

    @Test
    fun noFaceIsReportedWithServerMessage() = runTest {
        signIn()
        transport.respond(201, """{"referenceId":"abc123","uploadUrl":"https://bucket.s3.test/ref","requiredHeaders":{}}""")
        transport.respond(200)
        transport.respond(400, """{"code":"NO_FACE_FOUND","message":"얼굴을 찾지 못했습니다.","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) {
            kotlinx.coroutines.runBlocking { repository.registerFace(albumId, PhotoFile("x.jpg", "image/jpeg", jpeg)) {} }
        }
        assertEquals("NO_FACE_FOUND", error.code)
        assertEquals("얼굴을 찾지 못했습니다.", error.message)
    }

    @Test
    fun searchParsesRankedPhotosAndPendingCount() {
        signIn()
        transport.respond(200, """{"items":[{"photoId":"p1","similarity":99.1,"createdAt":"x","displayUrl":"https://s3/p1"},{"photoId":"p2","similarity":96.5,"createdAt":"x","displayUrl":"https://s3/p2"}],"truncated":false,"pendingCount":3,"indexRevision":4}""")
        val result = api.search(albumId)
        assertEquals(listOf("p1", "p2"), result.photos.map { it.id })
        assertEquals(3, result.pendingCount)
        assertFalse(result.truncated)
        assertEquals("POST", transport.requests.single().method)
    }

    @Test
    fun searchParsesCandidatesWithFaceBoxAndHandAddedPhotos() {
        signIn()
        transport.respond(200, """{"items":[{"photoId":"p1","similarity":98.0,"confirmed":false,"createdAt":"x","displayUrl":"https://s3/p1"},{"photoId":"p2","similarity":null,"confirmed":true,"createdAt":"x","displayUrl":"https://s3/p2"}],"candidates":[{"photoId":"c1","createdAt":"x","displayUrl":"https://s3/c1","faceBox":{"left":0.1,"top":0.2,"width":0.3,"height":0.4}},{"photoId":"c2","createdAt":"x","displayUrl":"https://s3/c2","faceBox":null}],"candidateCount":14,"truncated":false,"pendingCount":0,"indexRevision":1}""")
        val result = api.search(albumId)
        assertEquals(98.0, result.photos[0].similarity!!, 0.0)
        assertNull(result.photos[1].similarity)
        assertTrue(result.photos[1].confirmed)
        assertEquals(listOf("c1", "c2"), result.candidates.map { it.id })
        assertEquals(MatchedFace(0.1f, 0.2f, 0.3f, 0.4f), result.candidates[0].faceBox)
        assertNull(result.candidates[1].faceBox)
        assertEquals(14, result.candidateCount)
    }

    @Test
    fun oldServerWithoutCandidatesStillParses() {
        signIn()
        transport.respond(200, """{"items":[],"truncated":false,"pendingCount":0}""")
        val result = api.search(albumId)
        assertTrue(result.candidates.isEmpty())
        assertEquals(0, result.candidateCount)
    }

    @Test
    fun decisionsArePutPerPhotoAndUndoSendsNull() {
        signIn()
        transport.respond(200, """{"photoId":"c1","decision":"CONFIRMED","inMyPhotos":true}""")
        transport.respond(200, """{"photoId":"c1","decision":null,"inMyPhotos":false}""")
        assertTrue(api.decideMatch(albumId, "c1", MatchDecision.CONFIRMED))
        assertFalse(api.decideMatch(albumId, "c1", null))
        val (confirm, undo) = transport.requests
        assertEquals("PUT", confirm.method)
        assertEquals("https://api.example.test/v1/albums/$albumId/face-profile/matches/c1", confirm.url)
        assertEquals("CONFIRMED", JSONObject(confirm.text!!).getString("decision"))
        assertTrue(JSONObject(undo.text!!).isNull("decision"))
        assertTrue(JSONObject(undo.text!!).has("decision"))
    }

    @Test
    fun searchWithoutProfileAsksToRegister() {
        signIn()
        transport.respond(409, """{"code":"PROFILE_REQUIRED","message":"내 사진을 찾으려면 먼저 얼굴을 등록해 주세요.","retryable":false}""")
        assertEquals("PROFILE_REQUIRED", assertThrows(GlimpseException::class.java) { api.search(albumId) }.code)
    }

    @Test
    fun deleteProfileUsesDelete() {
        signIn()
        transport.respond(202, """{"status":"REVOKED"}""")
        api.deleteProfile(albumId)
        assertEquals("DELETE", transport.requests.single().method)
    }
}
