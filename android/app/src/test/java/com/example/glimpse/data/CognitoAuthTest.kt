package com.example.glimpse.data

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CognitoAuthTest {
    private val transport = FakeTransport()
    private var now = 1_000_000L
    private val auth = CognitoAuth(testConfig, transport) { now }

    @Test
    fun signInSendsInitiateAuthAndReadsTokens() {
        transport.respond(200, tokenResponse("access-1", expiresIn = 3600))
        val tokens = auth.signIn("a@example.com", "pw")

        assertEquals(AuthTokens("access-1", "refresh-1", now + 3_600_000), tokens)
        val request = transport.requests.single()
        assertEquals("https://cognito-idp.ap-northeast-2.amazonaws.com/", request.url)
        assertEquals("AWSCognitoIdentityProviderService.InitiateAuth", request.headers["X-Amz-Target"])
        val body = JSONObject(request.text!!)
        assertEquals("USER_PASSWORD_AUTH", body.getString("AuthFlow"))
        assertEquals("client-123", body.getString("ClientId"))
        assertEquals("a@example.com", body.getJSONObject("AuthParameters").getString("USERNAME"))
    }

    @Test
    fun refreshKeepsTheExistingRefreshToken() {
        transport.respond(200, tokenResponse("access-2", refresh = null))
        val tokens = auth.refresh("refresh-1")
        assertEquals("refresh-1", tokens.refreshToken)
        assertEquals("REFRESH_TOKEN_AUTH", JSONObject(transport.requests.single().text!!).getString("AuthFlow"))
    }

    @Test
    fun wrongPasswordIsAUserFacingError() {
        transport.respond(400, """{"__type":"NotAuthorizedException","message":"Incorrect username or password."}""")
        val error = assertThrows(GlimpseException::class.java) { auth.signIn("a@example.com", "bad") }
        assertEquals("INVALID_CREDENTIALS", error.code)
        assertFalse(error.retryable)
    }

    @Test
    fun expiredRefreshTokenMeansSessionExpired() {
        transport.respond(400, """{"__type":"NotAuthorizedException"}""")
        assertEquals("SESSION_EXPIRED", assertThrows(GlimpseException::class.java) { auth.refresh("old") }.code)
    }

    @Test
    fun networkFailureIsRetryable() {
        transport.fail(IOException("offline"))
        val error = assertThrows(GlimpseException::class.java) { auth.signIn("a@example.com", "pw") }
        assertEquals("NETWORK", error.code)
        assertTrue(error.retryable)
    }

    @Test
    fun challengeWithoutTokensIsReported() {
        transport.respond(200, """{"ChallengeName":"NEW_PASSWORD_REQUIRED"}""")
        assertEquals("AUTH_CHALLENGE", assertThrows(GlimpseException::class.java) { auth.signIn("a@example.com", "pw") }.code)
    }
}
