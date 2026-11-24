package com.example.glimpse.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Screen S06 original download (FR-09, AT-08). */
class DownloadApiTest {
    private val transport = FakeTransport()
    private val session = Session(CognitoAuth(testConfig, transport) { 0L }) { 0L }
    private val api = GlimpseApi(testConfig.apiBaseUrl, transport, session)
    private val albumId = "0b6f2c44-6e1a-4c55-9a1e-2b2f9c0d1e11"
    private val original = "the confirmed original"

    private fun signIn() {
        transport.respond(200, tokenResponse("access-1"))
        session.signIn("a@example.com", "pw")
        transport.requests.clear()
    }

    private fun ticketResponse(checksum: String = sha256Base64(original.toByteArray())) =
        """{"downloadUrl":"https://s3.example/p1?sig=x","expiresAt":"x","fileName":"glimpse-p1.png",
            "mimeType":"image/png","checksumSha256":"$checksum"}"""

    @Test
    fun fetchesTheOriginalWithoutTokenAndChecksIt() {
        signIn()
        transport.respond(200, ticketResponse())
        transport.respond(200, original)
        val photo = api.fetchOriginal(api.downloadTicket(albumId, "p1"))

        assertEquals("https://api.example.test/v1/albums/$albumId/photos/p1/download", transport.requests[0].url)
        assertTrue(transport.requests[0].headers.containsKey("Authorization"))
        val s3 = transport.requests[1]
        assertEquals("GET", s3.method)
        assertEquals("https://s3.example/p1?sig=x", s3.url)
        assertFalse(s3.headers.containsKey("Authorization"))
        assertEquals("glimpse-p1.png", photo.fileName)
        assertEquals("image/png", photo.mimeType)
        assertArrayEquals(original.toByteArray(), photo.bytes)
    }

    @Test
    fun differentBytesAreRefused() {
        signIn()
        transport.respond(200, ticketResponse(checksum = sha256Base64("something else".toByteArray())))
        transport.respond(200, original)
        val error = assertThrows(GlimpseException::class.java) { api.fetchOriginal(api.downloadTicket(albumId, "p1")) }
        assertEquals("CHECKSUM_MISMATCH", error.code)
        assertTrue(error.retryable)
    }

    @Test
    fun expiredLinkIsRetryable() {
        signIn()
        transport.respond(200, ticketResponse())
        transport.respond(403, "<Error>AccessDenied</Error>")
        val error = assertThrows(GlimpseException::class.java) { api.fetchOriginal(api.downloadTicket(albumId, "p1")) }
        assertEquals("DOWNLOAD_FAILED", error.code)
        assertTrue(error.retryable)
    }

    @Test
    fun nonMemberGetsTheServerMessage() {
        signIn()
        transport.respond(404, """{"code":"NOT_FOUND","message":"앨범을 찾을 수 없습니다.","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) { api.downloadTicket(albumId, "p1") }
        assertEquals("NOT_FOUND", error.code)
    }
}
