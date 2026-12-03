package com.example.glimpse.ui.main

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.glimpse.ui.theme.TextPrimary

/** Keep the IME's composing range intact while it combines Hangul jamo into syllables. */
@Composable
internal fun GlassNameField(state: TextFieldState, label: String, enabled: Boolean = true) {
    GlassSurface(Modifier.fillMaxWidth().height(44.dp), radius = 12.dp, contentAlignment = Alignment.CenterStart) {
        BasicTextField(
            state = state, enabled = enabled, lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done),
            textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp), cursorBrush = SolidColor(TextPrimary),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp)
                .semantics { contentDescription = label },
            decorator = { input ->
                if (state.text.isEmpty()) Text(label, color = TextMuted, fontSize = 14.sp)
                input()
            },
        )
    }
}
