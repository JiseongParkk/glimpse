package com.example.glimpse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeleteApiTest {
    private val transport = FakeTransport()
    private val session = Session(CognitoAuth(testConfig, transport) { 0L }) { 0L }
    private val api = GlimpseApi(testConfig.apiBaseUrl, transport, session)
    private val albumId = "0b6f2c44-6e1a-4c55-9a1e-2b2f9c0d1e11"

    private fun signIn() {
        transport.respond(200, tokenResponse("access-1"))
        session.signIn("a@example.com", "pw")
        transport.requests.clear()
    }

    @Test
    fun photoListTellsWhichPhotosAreMine() {
        signIn()
        transport.respond(200, """{"items":[
            {"photoId":"p1","status":"READY","createdAt":"x","displayUrl":"https://s3/p1","uploadedByMe":true},
            {"photoId":"p2","status":"QUEUED","createdAt":"x","displayUrl":"https://s3/p2"}]}""")
        val photos = api.listPhotos(albumId)
        assertTrue(photos[0].uploadedByMe)
        assertFalse(photos[1].uploadedByMe)
    }

    @Test
    fun deletePhotoSendsDeleteToPhotoPath() {
        signIn()
        transport.respond(202, """{"photoId":"p1","status":"DELETING"}""")
        api.deletePhoto(albumId, "p1")
        val request = transport.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("https://api.example.test/v1/albums/$albumId/photos/p1", request.url)
    }

    @Test
    fun deletingSomeoneElsesPhotoShowsServerMessage() {
        signIn()
        transport.respond(403, """{"code":"FORBIDDEN","message":"사진을 올린 사람이나 앨범 소유자만 삭제할 수 있습니다.","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) { api.deletePhoto(albumId, "p1") }
        assertEquals("FORBIDDEN", error.code)
    }

    @Test
    fun deleteAlbumSendsDeleteToAlbumPath() {
        signIn()
        transport.respond(202, """{"albumId":"$albumId","status":"DELETING"}""")
        api.deleteAlbum(albumId)
        val request = transport.requests.single()
        assertEquals("DELETE", request.method)
        assertEquals("https://api.example.test/v1/albums/$albumId", request.url)
    }
}
