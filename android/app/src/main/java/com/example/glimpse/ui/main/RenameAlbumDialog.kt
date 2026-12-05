package com.example.glimpse.ui.main

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.example.glimpse.ui.ActionState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RenameAlbumDialog(
    albumId: String,
    original: String,
    state: ActionState = ActionState.Idle,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val input = key(albumId) { rememberTextFieldState(initialText = original) }
    val title = input.text.toString().trim()
    val length = title.codePointCount(0, title.length)
    val busy = state == ActionState.Busy
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("앨범 이름 변경") },
        text = {
            OutlinedTextField(
                state = input,
                enabled = !busy,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                label = { Text("앨범 이름") },
                isError = length > PREVIEW_TITLE_MAX_LENGTH || state is ActionState.Failed,
                supportingText = {
                    if (state is ActionState.Failed) Text(state.message)
                    else Text("$length/$PREVIEW_TITLE_MAX_LENGTH")
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(title) },
                enabled = !busy && length in 1..PREVIEW_TITLE_MAX_LENGTH && title != original) {
                Text(if (busy) "저장 중…" else "저장")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("취소") } },
    )
}
