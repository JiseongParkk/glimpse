package com.example.glimpse.data

import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

data class AuthTokens(val accessToken: String, val refreshToken: String?, val expiresAtMillis: Long)

/**
 * Calls the public Cognito InitiateAuth endpoint directly over HTTPS.
 *
 * M1 uses USER_PASSWORD_AUTH, which the dev App Client allows (infra/template.yaml).
 * The password travels only over TLS to Cognito. Moving to SRP or the hosted UI
 * is a follow-up before any public release.
 */
class CognitoAuth(
    private val config: GlimpseConfig,
    private val transport: HttpTransport,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val endpoint get() = "https://cognito-idp.${config.cognitoRegion}.amazonaws.com/"

    fun signIn(email: String, password: String): AuthTokens =
        initiate("USER_PASSWORD_AUTH", mapOf("USERNAME" to email, "PASSWORD" to password), refreshToken = null)

    fun refresh(refreshToken: String): AuthTokens =
        initiate("REFRESH_TOKEN_AUTH", mapOf("REFRESH_TOKEN" to refreshToken), refreshToken)

    private fun initiate(flow: String, parameters: Map<String, String>, refreshToken: String?): AuthTokens {
        val request = JSONObject()
            .put("AuthFlow", flow)
            .put("ClientId", config.cognitoClientId)
            .put("AuthParameters", JSONObject(parameters))
        val response = try {
            transport.execute(
                "POST",
                endpoint,
                mapOf(
                    "Content-Type" to "application/x-amz-json-1.1",
                    "X-Amz-Target" to "AWSCognitoIdentityProviderService.InitiateAuth",
                ),
                request.toString().toByteArray(Charsets.UTF_8),
            )
        } catch (_: IOException) {
            throw GlimpseException.network()
        }
        val json = try {
            JSONObject(response.text.ifBlank { "{}" })
        } catch (_: JSONException) {
            throw GlimpseException.unexpected(response.status)
        }
        if (response.status != 200) {
            throw cognitoError(json.optString("__type").substringAfterLast('#'), isRefresh = refreshToken != null)
        }
        val result = json.optJSONObject("AuthenticationResult")
            ?: throw GlimpseException(
                "AUTH_CHALLENGE", "추가 인증이 필요한 계정이에요. 팀 관리자에게 문의해 주세요.", retryable = false
            )
        return AuthTokens(
            accessToken = result.getString("AccessToken"),
            refreshToken = result.optString("RefreshToken").ifEmpty { refreshToken },
            expiresAtMillis = clock() + result.optLong("ExpiresIn", 3600) * 1000,
        )
    }

    private fun cognitoError(type: String, isRefresh: Boolean): GlimpseException = when {
        isRefresh && type == "NotAuthorizedException" -> GlimpseException.sessionExpired()
        type == "NotAuthorizedException" || type == "UserNotFoundException" ->
            GlimpseException("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않아요.", retryable = false)
        type == "UserNotConfirmedException" ->
            GlimpseException("USER_NOT_CONFIRMED", "이메일 인증이 끝나지 않은 계정이에요.", retryable = false)
        type == "PasswordResetRequiredException" ->
            GlimpseException("PASSWORD_RESET_REQUIRED", "비밀번호를 재설정해야 하는 계정이에요.", retryable = false)
        type == "TooManyRequestsException" || type == "LimitExceededException" ->
            GlimpseException("TOO_MANY_REQUESTS", "요청이 많아요. 잠시 후 다시 시도해 주세요.", retryable = true)
        else -> GlimpseException.unexpected()
    }
}
