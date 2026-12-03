package com.example.glimpse.ui.album

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.data.Album
import com.example.glimpse.data.InviteLinks
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.GlimpseViewModel
import com.example.glimpse.ui.InviteState
import com.example.glimpse.ui.main.RenameAlbumDialog
import com.example.glimpse.ui.Loadable
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Confirmation before joining, so opening a link never adds an album silently (SD-01). */
@Composable
internal fun JoinInviteDialog(model: GlimpseViewModel, onJoined: (albumId: String) -> Unit) {
    val state = model.joinState
    val busy = state == ActionState.Busy
    AlertDialog(
        onDismissRequest = model::dismissInvite,
        title = { Text(stringResource(R.string.join_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.join_message))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state is ActionState.Failed) Text(state.message, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { model.acceptInvite(onJoined) }, enabled = !busy) {
                Text(stringResource(R.string.join_action))
            }
        },
        dismissButton = {
            TextButton(onClick = model::dismissInvite, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** For links that a messenger does not open in the app: paste the link instead. */
@Composable
internal fun JoinWithLinkButton(model: GlimpseViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true; text = ""; invalid = false }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.join_with_link))
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.join_with_link)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; invalid = false },
                label = { Text(stringResource(R.string.invite_link)) },
                isError = invalid,
                supportingText = {
                    Text(stringResource(if (invalid) R.string.invite_link_invalid else R.string.invite_link_hint))
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                val token = InviteLinks.parseToken(text)
                if (token == null) {
                    invalid = true
                } else {
                    open = false
                    model.offerInvite(token)
                }
            }, enabled = text.isNotBlank()) { Text(stringResource(R.string.next)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Screen S07: owners issue and revoke invite links, members leave. */
@Composable
internal fun AlbumSettingsScreen(model: GlimpseViewModel, album: Album, onBack: () -> Unit, onLeft: () -> Unit) {
    LaunchedEffect(album.id) { model.openSettings(album.id) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var confirmRevoke by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val isOwner = album.role == "OWNER"

    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.back_to_album)) }
                Text(stringResource(R.string.album_settings), style = MaterialTheme.typography.headlineMedium)
                Text(album.title, style = MaterialTheme.typography.titleMedium)
                when (val detail = model.detail) {
                    Loadable.Loading -> CircularProgressIndicator()
                    is Loadable.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(detail.message, color = MaterialTheme.colorScheme.error)
                        OutlinedButton(onClick = { model.openSettings(album.id) }) { Text(stringResource(R.string.retry)) }
                    }
                    is Loadable.Ready -> Text(
                        stringResource(R.string.member_count, detail.value.memberCount),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isOwner) {
                    OutlinedButton(onClick = { model.openRename(album.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("앨범 이름 변경")
                    }
                    InviteSection(model, album, onRevoke = { confirmRevoke = true })
                    Text(stringResource(R.string.delete_album), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.delete_album_hint))
                    val deleting = model.deleteAlbumState
                    if (deleting == ActionState.Busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (deleting is ActionState.Failed) Text(deleting.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = deleting != ActionState.Busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.delete_album)) }
                    Text(stringResource(R.string.owner_cannot_leave), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.leave_album), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.leave_album_hint))
                    val leave = model.leaveState
                    if (leave is ActionState.Failed) Text(leave.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(
                        onClick = { confirmLeave = true },
                        enabled = leave != ActionState.Busy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.leave_album)) }
                }
            }
        }
    }

    if (isOwner && model.renameTarget == album.id) {
        RenameAlbumDialog(album.id, album.title, model.renameState, model::dismissRename, model::renameAlbum)
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.leave_confirm_title)) },
            text = { Text(stringResource(R.string.leave_album_hint)) },
            confirmButton = {
                TextButton(onClick = { confirmLeave = false; model.leaveAlbum(album.id, onLeft) }) {
                    Text(stringResource(R.string.leave_album), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_album_title, album.title)) },
            text = { Text(stringResource(R.string.delete_album_message)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; model.deleteAlbum(album.id, onLeft) }) {
                    Text(stringResource(R.string.delete_album), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (confirmRevoke) {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text(stringResource(R.string.revoke_confirm_title)) },
            text = { Text(stringResource(R.string.revoke_confirm_message)) },
            confirmButton = {
                TextButton(onClick = { confirmRevoke = false; model.revokeInvite(album.id) }) {
                    Text(stringResource(R.string.revoke_invite), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRevoke = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun InviteSection(model: GlimpseViewModel, album: Album, onRevoke: () -> Unit) {
    val context = LocalContext.current
    Text(stringResource(R.string.invite_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.invite_hint))
    when (val state = model.invite) {
        InviteState.None -> Button(onClick = { model.createInvite(album.id) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.create_invite))
        }
        InviteState.Busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        is InviteState.Failed -> {
            Text(state.message, color = MaterialTheme.colorScheme.error)
            Button(onClick = { model.createInvite(album.id) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.retry))
            }
        }
        is InviteState.Ready -> if (state.revoked) {
            Text(stringResource(R.string.invite_revoked))
            Button(onClick = { model.createInvite(album.id) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.create_new_invite))
            }
        } else {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                SelectionContainer {
                    Text(state.invite.url, Modifier.padding(12.dp).fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(stringResource(R.string.invite_expires, formatExpiry(state.invite.expiresAt)),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val shareText = stringResource(R.string.invite_share_text, album.title, state.invite.url)
            Button(onClick = { shareInvite(context, shareText) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.share_invite))
            }
            OutlinedButton(onClick = onRevoke, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.revoke_invite))
            }
        }
    }
}

/** "2026-11-21T10:00:00Z" → "11월 21일 19:00" in the device time zone. */
private fun formatExpiry(iso: String): String {
    val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return try {
        val date = parser.parse(iso) ?: return iso
        SimpleDateFormat("M월 d일 HH:mm", Locale.KOREAN).format(date)
    } catch (_: ParseException) {
        iso
    }
}

private fun shareInvite(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    try {
        context.startActivity(Intent.createChooser(send, null))
    } catch (_: ActivityNotFoundException) {
        // No app can share text; the link stays selectable on screen.
    }
}
