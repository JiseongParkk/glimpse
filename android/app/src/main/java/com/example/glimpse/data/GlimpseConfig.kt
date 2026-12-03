package com.example.glimpse.data

import com.example.glimpse.BuildConfig

/**
 * Deployment values from `android/local.properties` (see docs/android-upload.md).
 * None of them is a secret; an empty value keeps the app in local preview mode.
 */
data class GlimpseConfig(
    val apiBaseUrl: String,
    val cognitoRegion: String,
    val cognitoClientId: String,
) {
    val isConfigured: Boolean
        get() = apiBaseUrl.startsWith("https://") && cognitoRegion.isNotBlank() && cognitoClientId.isNotBlank()

    companion object {
        fun fromBuildConfig() = GlimpseConfig(
            apiBaseUrl = BuildConfig.GLIMPSE_API_BASE_URL.trim().trimEnd('/'),
            cognitoRegion = BuildConfig.GLIMPSE_COGNITO_REGION.trim(),
            cognitoClientId = BuildConfig.GLIMPSE_COGNITO_CLIENT_ID.trim(),
        )
    }
}
