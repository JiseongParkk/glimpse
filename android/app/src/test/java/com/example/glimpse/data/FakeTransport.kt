package com.example.glimpse.data

class RecordedRequest(val method: String, val url: String, val headers: Map<String, String>, val body: ByteArray?) {
    val text: String? get() = body?.toString(Charsets.UTF_8)
}

/** Answers requests from a queue of responses and records what was sent. */
class FakeTransport : HttpTransport {
    val requests = mutableListOf<RecordedRequest>()
    private val responses = ArrayDeque<(RecordedRequest) -> HttpResponse>()

    fun respond(status: Int, body: String = "") {
        responses.addLast { HttpResponse(status, body.toByteArray()) }
    }

    fun fail(error: Exception) {
        responses.addLast { throw error }
    }

    override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
        val request = RecordedRequest(method, url, headers, body)
        requests += request
        val next = responses.removeFirstOrNull() ?: error("Unexpected request: $method $url")
        return next(request)
    }
}

val testConfig = GlimpseConfig("https://api.example.test/v1", "ap-northeast-2", "client-123")

fun tokenResponse(access: String, refresh: String? = "refresh-1", expiresIn: Int = 3600): String {
    val refreshPart = if (refresh == null) "" else ""","RefreshToken":"$refresh""""
    return """{"AuthenticationResult":{"AccessToken":"$access","ExpiresIn":$expiresIn$refreshPart}}"""
}
