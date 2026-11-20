package com.example.glimpse.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SharingTest {
    private val transport = FakeTransport()
    private val auth = CognitoAuth(testConfig, transport) { 0L }
    private val session = Session(auth) { 0L }
    private val api = GlimpseApi(testConfig.apiBaseUrl, transport, session)
    private val albumId = "0b6f2c44-6e1a-4c55-9a1e-2b2f9c0d1e11"
    private val token = "AbC_def-1234567890xyzQ"

    private fun signIn() {
        transport.respond(200, tokenResponse("access-1"))
        session.signIn("a@example.com", "pw")
        transport.requests.clear()
    }

    @Test
    fun parsesInviteLinksAndBareTokens() {
        assertEquals(token, InviteLinks.parseToken("glimpse://invite?token=$token"))
        assertEquals(token, InviteLinks.parseToken("  초대: glimpse://invite?token=$token  "))
        assertEquals(token, InviteLinks.parseToken("https://example.com/join?x=1&token=$token#top"))
        assertEquals(token, InviteLinks.parseToken(token))
        assertNull(InviteLinks.parseToken("glimpse://invite?token=short"))
        assertNull(InviteLinks.parseToken("glimpse://invite?tokens=$token"))
        assertNull(InviteLinks.parseToken("아무 글자"))
    }

    @Test
    fun createInviteAndAccept() {
        signIn()
        transport.respond(201, """{"inviteId":"abc","inviteUrl":"glimpse://invite?token=$token","expiresAt":"2026-11-21T10:00:00Z"}""")
        transport.respond(200, """{"albumId":"$albumId","title":"제주","role":"MEMBER"}""")

        assertEquals(Invite("abc", "glimpse://invite?token=$token", "2026-11-21T10:00:00Z"), api.createInvite(albumId))
        assertEquals(Album(albumId, "제주", "ACTIVE", "MEMBER"), api.acceptInvite(token))

        val (create, accept) = transport.requests
        assertEquals("https://api.example.test/v1/albums/$albumId/invites", create.url)
        assertEquals("https://api.example.test/v1/invitations/accept", accept.url)
        assertEquals(token, JSONObject(accept.text!!).getString("token"))
    }

    @Test
    fun emptyNoContentResponsesSucceed() {
        signIn()
        transport.respond(204)
        transport.respond(204)
        api.revokeInvite(albumId, "a".repeat(64))
        api.leaveAlbum(albumId)
        assertEquals("DELETE", transport.requests[0].method)
        assertEquals("https://api.example.test/v1/albums/$albumId/members/me", transport.requests[1].url)
    }

    @Test
    fun expiredInviteKeepsServerMessage() {
        signIn()
        transport.respond(409, """{"code":"INVITE_EXPIRED","message":"만료된 초대 링크입니다. 새 링크를 요청해 주세요.","retryable":false}""")
        val error = assertThrows(GlimpseException::class.java) { api.acceptInvite(token) }
        assertEquals("INVITE_EXPIRED", error.code)
        assertEquals("만료된 초대 링크입니다. 새 링크를 요청해 주세요.", error.message)
    }

    @Test
    fun albumDetailReadsMemberCount() {
        signIn()
        transport.respond(200, """{"albumId":"$albumId","title":"제주","status":"ACTIVE","role":"OWNER","memberCount":3}""")
        assertEquals(3, api.albumDetail(albumId).memberCount)
    }

    @Test
    fun signUpSendsEmailAttribute() {
        transport.respond(200, """{"UserConfirmed":false,"UserSub":"x"}""")
        session.signUp(" new@example.com ", "secret123")
        val request = transport.requests.single()
        assertEquals("AWSCognitoIdentityProviderService.SignUp", request.headers["X-Amz-Target"])
        val body = JSONObject(request.text!!)
        assertEquals("new@example.com", body.getString("Username"))
        assertEquals("client-123", body.getString("ClientId"))
        assertEquals("new@example.com", body.getJSONArray("UserAttributes").getJSONObject(0).getString("Value"))
    }

    @Test
    fun cognitoErrorsBecomeKoreanMessages() {
        val cases = mapOf(
            "UsernameExistsException" to "EMAIL_EXISTS",
            "InvalidPasswordException" to "WEAK_PASSWORD",
            "CodeMismatchException" to "WRONG_CODE",
            "ExpiredCodeException" to "CODE_EXPIRED",
            "UserNotConfirmedException" to "USER_NOT_CONFIRMED",
            "LimitExceededException" to "TOO_MANY_REQUESTS",
        )
        cases.forEach { (type, code) ->
            transport.respond(400, """{"__type":"$type","message":"english text"}""")
            val error = assertThrows(GlimpseException::class.java) { auth.confirmSignUp("a@example.com", "123456") }
            assertEquals(type, code, error.code)
        }
    }

    @Test
    fun passwordResetUsesTwoSteps() {
        transport.respond(200, "{}")
        transport.respond(200, "{}")
        session.forgotPassword("a@example.com")
        session.confirmForgotPassword("a@example.com", " 123456 ", "newpass12")
        val targets = transport.requests.map { it.headers["X-Amz-Target"] }
        assertEquals(
            listOf(
                "AWSCognitoIdentityProviderService.ForgotPassword",
                "AWSCognitoIdentityProviderService.ConfirmForgotPassword",
            ),
            targets,
        )
        assertEquals("123456", JSONObject(transport.requests[1].text!!).getString("ConfirmationCode"))
    }
}
