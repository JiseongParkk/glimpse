package com.example.glimpse

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.glimpse.data.InviteLinks
import com.example.glimpse.ui.InviteInbox
import com.example.glimpse.ui.album.AlbumsApp
import com.example.glimpse.ui.theme.GlimpseTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
