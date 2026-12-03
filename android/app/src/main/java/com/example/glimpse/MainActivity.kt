package com.example.glimpse

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.glimpse.data.InviteLinks
import com.example.glimpse.ui.InviteInbox
import com.example.glimpse.ui.album.AlbumsApp
import com.example.glimpse.ui.theme.GlimpseTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the status and navigation bar icons must stay light,
        // also on phones that are set to light mode.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // A recreated activity already handed its link over before the rotation.
        if (savedInstanceState == null) receiveInvite(intent)
        setContent {
            GlimpseTheme {
                AlbumsApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveInvite(intent)
    }

    /** Accepts only glimpse://invite links; joining still needs the user's confirmation. */
    private fun receiveInvite(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || data.scheme != "glimpse" || data.host != "invite") return
        InviteLinks.parseToken(data.toString())?.let { InviteInbox.token = it }
    }
}
