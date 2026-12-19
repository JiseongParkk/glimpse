package com.example.glimpse.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.glimpse.R
import com.example.glimpse.ui.ActionState
import com.example.glimpse.ui.GlimpseViewModel

private const val MIN_PASSWORD_LENGTH = 8

/**
 * Sign-in, sign-up with email code, and password reset (screen S01).
 * Passwords live only in composition memory and are never saved to instance state.
 */
@Composable
fun AuthFlow(model: GlimpseViewModel) {
    var route by rememberSaveable { mutableStateOf("login") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf<Int?>(null) }
    val go = { next: String ->
        model.clearAuthErrors()
        notice = null
        route = next
    }
    BackHandler(enabled = route != "login") { go(if (route == "reset") "forgot" else "login") }

    // An unconfirmed account trying to sign in continues with the code step.
    val signIn = model.signInState
    LaunchedEffect(signIn) {
        if (signIn is ActionState.Failed && signIn.code == "USER_NOT_CONFIRMED") {
            go("confirm")
            model.resendCode(email) {}
        }
    }

    AuthScaffold {
        if (model.pendingInvite != null) Notice(stringResource(R.string.invite_sign_in_first))
        notice?.let { Notice(stringResource(it)) }
        when (route) {
            "signup" -> SignUp(model, email, { email = it }, password, { password = it },
                onCodeSent = { go("confirm") }, onBack = { go("login") })
            "confirm" -> Confirm(model, email, password, { password = it },
                onBack = { go("login") }, onResent = { notice = R.string.code_resent })
            "forgot" -> Forgot(model, email, { email = it },
                onCodeSent = { go("reset") }, onBack = { go("login") })
            "reset" -> Reset(model, email, onDone = {
                password = ""
                go("login")
                notice = R.string.password_reset_done
            }, onBack = { go("forgot") })
            else -> Login(model, email, { email = it }, password, { password = it },
                onSignUp = { go("signup") }, onForgot = { go("forgot") })
        }
    }
}

@Composable
private fun AuthScaffold(content: @Composable () -> Unit) {
    Scaffold { insets ->
        Box(Modifier.fillMaxSize().padding(insets).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                Text(stringResource(R.string.tagline), color = MaterialTheme.colorScheme.onSurfaceVariant)
                content()
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp)) {
        Text(text, Modifier.padding(12.dp).fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AuthError(state: ActionState) {
    if (state is ActionState.Failed && state.code != "USER_NOT_CONFIRMED") {
        Text(state.message, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun EmailField(value: String, onChange: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.trim()) },
        label = { Text(stringResource(R.string.email)) }, singleLine = true, enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PasswordField(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    onDone: (() -> Unit)? = null,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange,
        label = { Text(stringResource(label)) }, singleLine = true, enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        supportingText = if (supporting != null) { { Text(supporting) } } else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value = value, onValueChange = { onChange(it.filter(Char::isDigit).take(8)) },
        label = { Text(stringResource(R.string.verification_code)) }, singleLine = true, enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun validEmail(email: String) = email.contains('@') && email.substringAfter('@').contains('.')

private fun validPassword(password: String) =
    password.length >= MIN_PASSWORD_LENGTH && password.any(Char::isLowerCase) && password.any(Char::isDigit)

@Composable
private fun Login(
    model: GlimpseViewModel,
    email: String,
    onEmail: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    onSignUp: () -> Unit,
    onForgot: () -> Unit,
) {
    val busy = model.signInState == ActionState.Busy
    val canSubmit = !busy && validEmail(email) && password.isNotEmpty()
    val submit = { if (canSubmit) model.signIn(email, password) }
    Text(stringResource(R.string.sign_in_title), style = MaterialTheme.typography.titleLarge)
    EmailField(email, onEmail, !busy)
    PasswordField(password, onPassword, R.string.password, !busy, onDone = submit)
    AuthError(model.signInState)
    Button(onClick = submit, enabled = canSubmit, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.signing_in else R.string.sign_in))
    }
    TextButton(onClick = onSignUp, enabled = !busy) { Text(stringResource(R.string.go_sign_up)) }
    TextButton(onClick = onForgot, enabled = !busy) { Text(stringResource(R.string.go_forgot_password)) }
}

@Composable
private fun SignUp(
    model: GlimpseViewModel,
    email: String,
    onEmail: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    onCodeSent: () -> Unit,
    onBack: () -> Unit,
) {
    var repeat by remember { mutableStateOf("") }
    val busy = model.authState == ActionState.Busy
    val mismatch = repeat.isNotEmpty() && repeat != password
    val canSubmit = !busy && validEmail(email) && validPassword(password) && repeat == password
    val submit = { if (canSubmit) model.signUp(email, password, onCodeSent) }
    Text(stringResource(R.string.sign_up_title), style = MaterialTheme.typography.titleLarge)
    EmailField(email, onEmail, !busy)
    PasswordField(password, onPassword, R.string.password, !busy,
        supporting = stringResource(R.string.password_rule))
    PasswordField(repeat, { repeat = it }, R.string.password_repeat, !busy, onDone = submit,
        supporting = if (mismatch) stringResource(R.string.password_mismatch) else null)
    AuthError(model.authState)
    Button(onClick = submit, enabled = canSubmit, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.working else R.string.sign_up))
    }
    TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.back_to_sign_in)) }
}

@Composable
private fun Confirm(
    model: GlimpseViewModel,
    email: String,
    password: String,
    onPassword: (String) -> Unit,
    onBack: () -> Unit,
    onResent: () -> Unit,
) {
    var code by rememberSaveable { mutableStateOf("") }
    val busy = model.authState == ActionState.Busy
    val canSubmit = !busy && code.length >= 6 && password.isNotEmpty()
    Text(stringResource(R.string.confirm_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.confirm_hint, email))
    CodeField(code, { code = it }, !busy)
    // After a rotation or when arriving from sign-in, the password may need re-entering.
    PasswordField(password, onPassword, R.string.password, !busy,
        onDone = { if (canSubmit) model.confirmSignUp(email, code, password) })
    AuthError(model.authState)
    Button(onClick = { model.confirmSignUp(email, code, password) }, enabled = canSubmit,
        modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.working else R.string.confirm_and_sign_in))
    }
    TextButton(onClick = { model.resendCode(email, onResent) }, enabled = !busy) {
        Text(stringResource(R.string.resend_code))
    }
    TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.back_to_sign_in)) }
}

@Composable
private fun Forgot(
    model: GlimpseViewModel,
    email: String,
    onEmail: (String) -> Unit,
    onCodeSent: () -> Unit,
    onBack: () -> Unit,
) {
    val busy = model.authState == ActionState.Busy
    Text(stringResource(R.string.forgot_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.forgot_hint))
    EmailField(email, onEmail, !busy)
    AuthError(model.authState)
    Button(onClick = { model.forgotPassword(email, onCodeSent) }, enabled = !busy && validEmail(email),
        modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.working else R.string.send_code))
    }
    TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.back_to_sign_in)) }
}

@Composable
private fun Reset(model: GlimpseViewModel, email: String, onDone: () -> Unit, onBack: () -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    val busy = model.authState == ActionState.Busy
    val canSubmit = !busy && code.length >= 6 && validPassword(newPassword)
    Text(stringResource(R.string.reset_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.confirm_hint, email))
    CodeField(code, { code = it }, !busy)
    PasswordField(newPassword, { newPassword = it }, R.string.new_password, !busy,
        supporting = stringResource(R.string.password_rule))
    AuthError(model.authState)
    Button(onClick = { model.resetPassword(email, code, newPassword, onDone) }, enabled = canSubmit,
        modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.working else R.string.reset_password))
    }
    TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.back)) }
}

/** Reuse the existing Cognito email-code recovery flow from the signed-in profile. */
@Composable
internal fun ProfilePasswordReset(model: GlimpseViewModel, onBack: () -> Unit) {
    val email = model.signedInEmail
    var sent by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (sent) Reset(model, email, onDone = onBack, onBack = onBack)
        else {
            Text(stringResource(R.string.reset_title))
            Text(email)
            AuthError(model.authState)
            Button(enabled = email.isNotBlank() && model.authState != ActionState.Busy,
                onClick = { model.forgotPassword(email) { sent = true } }) { Text(stringResource(R.string.send_code)) }
            TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
    }
}
