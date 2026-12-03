package com.example.glimpse.data

/**
 * Holds tokens in memory only. They are never written to disk in M1, so signing
 * out or closing the app leaves nothing behind (design sections 16, 19).
 */
class Session(
    private val auth: CognitoAuth,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var tokens: AuthTokens? = null

    @Volatile var email: String? = null
        private set

    val isSignedIn: Boolean get() = tokens != null

    fun signIn(email: String, password: String) {
        tokens = auth.signIn(email.trim(), password)
        this.email = email.trim()
    }

    fun signOut() {
        email = null
        tokens = null
    }

    fun signUp(email: String, password: String) = auth.signUp(email.trim(), password)

    fun confirmSignUp(email: String, code: String) = auth.confirmSignUp(email.trim(), code.trim())

    fun resendCode(email: String) = auth.resendCode(email.trim())

    fun forgotPassword(email: String) = auth.forgotPassword(email.trim())

    fun confirmForgotPassword(email: String, code: String, newPassword: String) =
        auth.confirmForgotPassword(email.trim(), code.trim(), newPassword)

    /** A valid access token, refreshed when it is about to expire or when [forceRefresh] is set. */
    @Synchronized
    fun accessToken(forceRefresh: Boolean = false): String {
        val current = tokens ?: throw GlimpseException.sessionExpired()
        if (!forceRefresh && current.expiresAtMillis - clock() > REFRESH_MARGIN_MILLIS) {
            return current.accessToken
        }
        val refreshToken = current.refreshToken ?: run {
            tokens = null
            throw GlimpseException.sessionExpired()
        }
        try {
            return auth.refresh(refreshToken).also { tokens = it }.accessToken
        } catch (error: GlimpseException) {
            if (error.code == "SESSION_EXPIRED") tokens = null
            throw error
        }
    }

    private companion object {
        const val REFRESH_MARGIN_MILLIS = 60_000L
    }
}
