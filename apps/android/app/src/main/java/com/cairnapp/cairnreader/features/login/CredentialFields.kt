package com.cairnapp.cairnreader.features.login

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.cairnapp.cairnreader.R
import kotlin.reflect.KProperty

// The fields shared by Login and Account, set up for password managers.

@Composable
fun EmailField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(
        value,
        onValueChange,
        Modifier.fillMaxWidth().semantics { contentType = ContentType.Username + ContentType.EmailAddress },
        enabled = enabled,
        label = { Text(stringResource(R.string.email)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = ImeAction.Next,
        ),
    )
}

/**
 * [type] is [ContentType.Password], or [ContentType.NewPassword] where a password manager should suggest
 * one. With [onDone] this is the form's last field, and the keyboard submits it.
 */
@Composable
fun PasswordField(
    label: String, state: TextFieldState, enabled: Boolean, type: ContentType, onDone: (() -> Unit)? = null,
) {
    var isVisible by rememberSaveable { mutableStateOf(false) }
    OutlinedSecureTextField(
        state,
        Modifier.fillMaxWidth().semantics { contentType = type },
        enabled = enabled,
        label = { Text(label) },
        trailingIcon = {
            IconButton(onClick = { isVisible = !isVisible }, enabled = enabled) {
                Icon(
                    painterResource(if (isVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                    stringResource(if (isVisible) R.string.hide_password else R.string.show_password),
                )
            }
        },
        textObfuscationMode = if (isVisible) TextObfuscationMode.Visible else TextObfuscationMode.System,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false, keyboardType = KeyboardType.Password,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        onKeyboardAction = onDone?.let { { _ -> it() } },
    )
}

// A model's password as the text of the state its field needs. Never saved with the activity.
operator fun TextFieldState.getValue(thisRef: Any?, property: KProperty<*>): String = text.toString()
operator fun TextFieldState.setValue(thisRef: Any?, property: KProperty<*>, value: String) =
    setTextAndPlaceCursorAtEnd(value)

/** Why the form was refused, announced by TalkBack when it appears. */
@Composable
fun FormError(message: String) {
    Text(
        message,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}
