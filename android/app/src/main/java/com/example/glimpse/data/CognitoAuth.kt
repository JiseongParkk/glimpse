package com.example.glimpse.data

import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

data class AuthTokens(val accessToken: String, val refreshToken: String?, val expiresAtMillis: Long)

/**
 * Calls the public Cognito Identity Provider endpoints directly over HTTPS.
 * None of these calls needs AWS credentials; the app client has no secret.
 *
 * Sign-in uses USER_PASSWORD_AUTH, which the dev App Client allows
 * (infra/template.yaml). The password travels only over TLS to Cognito.
 * Moving to SRP or the hosted UI is a follow-up before any public release.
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

    /** Creates an unconfirmed account; Cognito emails a verification code. */
    fun signUp(email: String, password: String) {
        invoke("SignUp", JSONObject().put("Username", email).put("Password", password)
            .put("UserAttributes", org.json.JSONArray().put(JSONObject().put("Name", "email").put("Value", email))))
    }

    fun confirmSignUp(email: String, code: String) {
        invoke("ConfirmSignUp", JSONObject().put("Username", email).put("ConfirmationCode", code))
    }

    fun resendCode(email: String) {
        invoke("ResendConfirmationCode", JSONObject().put("Username", email))
    }

    fun forgotPassword(email: String) {
        invoke("ForgotPassword", JSONObject().put("Username", email))
    }

    fun confirmForgotPassword(email: String, code: String, newPassword: String) {
        invoke("ConfirmForgotPassword", JSONObject().put("Username", email)
            .put("ConfirmationCode", code).put("Password", newPassword))
    }

    private fun initiate(flow: String, parameters: Map<String, String>, refreshToken: String?): AuthTokens {
        val json = invoke(
            "InitiateAuth",
            JSONObject().put("AuthFlow", flow).put("AuthParameters", JSONObject(parameters)),
            isRefresh = refreshToken != null,
        )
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

    private fun invoke(action: String, request: JSONObject, isRefresh: Boolean = false): JSONObject {
        request.put("ClientId", config.cognitoClientId)
        val response = try {
            transport.execute(
                "POST",
                endpoint,
                mapOf(
                    "Content-Type" to "application/x-amz-json-1.1",
                    "X-Amz-Target" to "AWSCognitoIdentityProviderService.$action",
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
            throw cognitoError(json.optString("__type").substringAfterLast('#'), isRefresh)
        }
        return json
    }

    private fun cognitoError(type: String, isRefresh: Boolean): GlimpseException = when (type) {
        "NotAuthorizedException" ->
            if (isRefresh) GlimpseException.sessionExpired()
            else GlimpseException("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않아요.", retryable = false)
        "UserNotFoundException" ->
            GlimpseException("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않아요.", retryable = false)
        "UserNotConfirmedException" ->
            GlimpseException("USER_NOT_CONFIRMED", "이메일 인증이 끝나지 않은 계정이에요. 메일로 받은 코드를 입력해 주세요.", retryable = false)
        "PasswordResetRequiredException" ->
            GlimpseException("PASSWORD_RESET_REQUIRED", "비밀번호를 재설정해야 하는 계정이에요.", retryable = false)
        "UsernameExistsException" ->
            GlimpseException("EMAIL_EXISTS", "이미 가입된 이메일이에요. 로그인하거나 비밀번호를 재설정해 주세요.", retryable = false)
        "InvalidPasswordException" ->
            GlimpseException("WEAK_PASSWORD", "비밀번호는 8자 이상이고 영문 소문자와 숫자를 포함해야 해요.", retryable = false)
        "CodeMismatchException" ->
            GlimpseException("WRONG_CODE", "인증 코드가 올바르지 않아요. 메일의 코드를 다시 확인해 주세요.", retryable = false)
        "ExpiredCodeException" ->
            GlimpseException("CODE_EXPIRED", "인증 코드가 만료됐어요. 코드를 다시 받아 주세요.", retryable = false)
        "InvalidParameterException" ->
            GlimpseException("INVALID_INPUT", "입력한 값을 다시 확인해 주세요.", retryable = false)
        "TooManyRequestsException", "LimitExceededException", "TooManyFailedAttemptsException" ->
            GlimpseException("TOO_MANY_REQUESTS", "요청이 많아요. 잠시 후 다시 시도해 주세요.", retryable = true)
        "CodeDeliveryFailureException" ->
            GlimpseException("CODE_NOT_SENT", "인증 메일을 보내지 못했어요. 잠시 후 다시 시도해 주세요.", retryable = true)
        else -> GlimpseException.unexpected()
    }
}
