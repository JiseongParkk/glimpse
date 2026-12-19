package com.example.glimpse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Screen S06: who uploaded a photo, and analyzing a FAILED photo again. */
class PhotoDetailsApiTest {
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
    fun photoListCarriesTheUploaderName() {
        signIn()
        transport.respond(200, """{"items":[
            {"photoId":"p1","status":"READY","createdAt":"x","displayUrl":"u","uploadedByMe":false,"uploaderName":"bob"},
            {"photoId":"p2","status":"READY","createdAt":"x","displayUrl":"u","uploadedByMe":false,"uploaderName":null},
            {"photoId":"p3","status":"READY","createdAt":"x","displayUrl":"u"}]}""")
        val photos = api.listPhotos(albumId)
        assertEquals("bob", photos[0].uploaderName)
        assertNull(photos[1].uploaderName)
        assertNull(photos[2].uploaderName)  // older servers send nothing
    }

    @Test
    fun albumActivityKeepsNotCountedApartFromZero() {
        signIn()
        transport.respond(200, """{"memberCount":3,"sharedMemberCount":2,"photoCount":10,"analyzingCount":1,"members":[
            {"name":"alice","isMe":true,"role":"OWNER","uploadCount":6,"faceRegistered":true,"appearanceCount":0,"matching":false},
            {"name":null,"isMe":false,"role":"MEMBER","uploadCount":4,"faceRegistered":false,"appearanceCount":null,"matching":false},
            {"name":"carol","isMe":false,"role":"MEMBER","uploadCount":0,"faceRegistered":true,"appearanceCount":2,"matching":true}]}""")
        val activity = api.albumActivity(albumId)
        assertEquals("https://api.example.test/v1/albums/$albumId/activity", transport.requests.single().url)
        assertEquals(listOf(3, 2, 10, 1), listOf(activity.memberCount, activity.sharedMemberCount, activity.photoCount, activity.analyzingCount))
        assertEquals(0, activity.members[0].appearanceCount)  // counted, in no photo
        assertNull(activity.members[1].appearanceCount)       // not counted at all
        assertNull(activity.members[1].name)
        assertEquals(true, activity.members[2].matching)
    }

    @Test
    fun retryAnalysisPostsToTheAnalysisPath() {
        signIn()
        transport.respond(202, """{"photoId":"p1","status":"QUEUED"}""")
        assertEquals("QUEUED", api.retryAnalysis(albumId, "p1"))
        val request = transport.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://api.example.test/v1/albums/$albumId/photos/p1/analysis", request.url)
    }

    @Test
    fun retryLimitShowsTheServerMessage() {
        signIn()
        transport.respond(409, """{"code":"RETRY_LIMIT","message":"이 사진은 더 이상 분석할 수 없습니다. 다른 사진을 올려 주세요.","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) { api.retryAnalysis(albumId, "p1") }
        assertEquals("RETRY_LIMIT", error.code)
    }
}
