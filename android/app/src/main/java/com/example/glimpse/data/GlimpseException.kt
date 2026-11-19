package com.example.glimpse.data

/** An error the UI can show as is. [message] is written for the user. */
class GlimpseException(
    val code: String,
    override val message: String,
    val retryable: Boolean,
    val status: Int = 0,
) : Exception(message) {
    companion object {
        fun network() = GlimpseException(
            "NETWORK", "서버에 연결하지 못했어요. 인터넷 연결을 확인하고 다시 시도해 주세요.", retryable = true
        )

        fun sessionExpired() = GlimpseException(
            "SESSION_EXPIRED", "로그인이 만료됐어요. 다시 로그인해 주세요.", retryable = false
        )

        fun unexpected(status: Int = 0) = GlimpseException(
            "UNEXPECTED", "일시적인 오류가 발생했어요. 잠시 후 다시 시도해 주세요.", retryable = true, status = status
        )
    }
}
