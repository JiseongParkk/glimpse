package com.example.glimpse.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Hand-off point for an invite link opened from another app. MainActivity puts
 * the token here and the album screen moves it into the ViewModel. Memory only.
 */
object InviteInbox {
    var token by mutableStateOf<String?>(null)
}
