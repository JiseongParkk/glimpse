package com.example.glimpse.data

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GlimpseApiTest {
    private val transport = FakeTransport()
    private var now = 0L
    private val session = Session(CognitoAuth(testConfig, transport) { now }) { now }
    private val api = GlimpseApi(testConfig.apiBaseUrl, transport, session)
    private val repository = RemoteGlimpseRepository(session, api)
    private val albumId = "0b6f2c44-6e1a-4c55-9a1e-2b2f9c0d1e11"
    private val photoId = "7d0e7d77-3a5c-4f8e-8f5f-1c2b3a4d5e6f"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

    private fun signIn() {
        transport.respond(200, tokenResponse("access-1"))
        session.signIn(" a@example.com ", "pw")
        transport.requests.clear()
    }

    @Test
    fun listAlbumsSendsBearerTokenAndParsesItems() {
        signIn()
        transport.respond(200, """{"items":[{"albumId":"$albumId","title":"제주","status":"ACTIVE","role":"OWNER"}],"nextToken":null}""")

        assertEquals(listOf(Album(albumId, "제주", "ACTIVE", "OWNER")), api.listAlbums())
        val request = transport.requests.single()
        assertEquals("https://api.example.test/v1/albums?limit=100", request.url)
        assertEquals("Bearer access-1", request.headers["Authorization"])
    }

    @Test
    fun koreanAlbumTitleSurvivesCreateAndReload() {
        signIn()
        val name = "전주 한옥마을 여행 1팀"
        transport.respond(201, """{"albumId":"$albumId"}""")
        assertEquals(albumId, api.createAlbum(name, "album-request-001"))
        val body = JSONObject(transport.requests.single().text!!)
        assertEquals(name, body.getString("title"))
        transport.respond(200, """{"items":[{"albumId":"$albumId","title":"$name","status":"ACTIVE","role":"OWNER"}]}""")
        assertEquals(name, api.listAlbums().single().title)
    }

    @Test
    fun unauthorizedResponseRefreshesOnceAndRetries() {
        signIn()
        transport.respond(401, """{"message":"Unauthorized"}""")
        transport.respond(200, tokenResponse("access-2"))
        transport.respond(200, """{"items":[]}""")

        assertEquals(emptyList<Album>(), api.listAlbums())
        assertEquals("Bearer access-2", transport.requests.last().headers["Authorization"])
    }

    @Test
    fun tokenCloseToExpiryIsRefreshedBeforeTheCall() {
        signIn()
        now += 3_600_000 - 30_000
        transport.respond(200, tokenResponse("access-2"))
        transport.respond(200, """{"items":[]}""")
        api.listAlbums()
        assertTrue(transport.requests.first().url.startsWith("https://cognito-idp."))
    }

    @Test
    fun secondUnauthorizedSignsOut() {
        signIn()
        transport.respond(401, "")
        transport.respond(200, tokenResponse("access-2"))
        transport.respond(401, "")
        assertEquals("SESSION_EXPIRED", assertThrows(GlimpseException::class.java) { api.listAlbums() }.code)
        assertFalse(session.isSignedIn)
    }

    @Test
    fun serverErrorKeepsTheServerMessage() {
        signIn()
        transport.respond(404, """{"code":"NOT_FOUND","message":"요청한 대상을 찾을 수 없습니다.","requestId":"r","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) { api.listPhotos(albumId) }
        assertEquals("NOT_FOUND", error.code)
        assertEquals("요청한 대상을 찾을 수 없습니다.", error.message)
        assertEquals(404, error.status)
    }

    @Test
    fun gatewayErrorWithoutJsonIsGeneric() {
        signIn()
        transport.respond(502, "<html>Bad gateway</html>")
        val error = assertThrows(GlimpseException::class.java) { api.listAlbums() }
        assertEquals("UNEXPECTED", error.code)
        assertTrue(error.retryable)
    }

    @Test
    fun uploadRunsRequestPutAndCompleteInOrder() = runTest {
        signIn()
        val file = PhotoFile("beach.jpg", "image/jpeg", jpeg)
        transport.respond(201, """{"photoId":"$photoId","uploadUrl":"https://bucket.s3.test/put?sig=1","method":"PUT","requiredHeaders":{"Content-Type":"image/jpeg"},"expiresAt":"x"}""")
        transport.respond(200)
        transport.respond(202, """{"photoId":"$photoId","status":"QUEUED"}""")
        val steps = mutableListOf<UploadStep>()

        repository.upload(albumId, file, "upload-request-1") { steps += it }

        assertEquals(listOf(UploadStep.REQUESTING, UploadStep.UPLOADING, UploadStep.CONFIRMING), steps)
        val (request, put, complete) = transport.requests
        val body = JSONObject(request.text!!)
        assertEquals("image/jpeg", body.getString("mimeType"))
        assertEquals(jpeg.size, body.getInt("byteSize"))
        assertEquals(sha256Base64(jpeg), body.getString("checksumSha256"))
        assertEquals("upload-request-1", body.getString("requestId"))

        assertEquals("PUT", put.method)
        assertEquals("https://bucket.s3.test/put?sig=1", put.url)
        assertEquals(mapOf("Content-Type" to "image/jpeg"), put.headers)
        assertTrue(put.body!!.contentEquals(jpeg))

        assertEquals("https://api.example.test/v1/albums/$albumId/photos/$photoId/complete", complete.url)
    }

    @Test
    fun uploadRetryAfterCompletionIsSuccess() = runTest {
        signIn()
        transport.respond(409, """{"code":"ALREADY_COMPLETED","message":"이미 저장이 확정된 사진입니다.","retryable":false}""")
        repository.upload(albumId, PhotoFile("a.jpg", "image/jpeg", jpeg), "upload-request-1") {}
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun failedStoragePutIsRetryable() {
        signIn()
        transport.respond(403, "<Error>AccessDenied</Error>")
        val ticket = UploadTicket(photoId, "https://bucket.s3.test/put", "PUT", emptyMap())
        val error = assertThrows(GlimpseException::class.java) { api.putToStorage(ticket, jpeg) }
        assertEquals("UPLOAD_FAILED", error.code)
        assertTrue(error.retryable)
        assertNull(transport.requests.single().headers["Authorization"])
    }
}
