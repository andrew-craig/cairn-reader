package com.cairnapp.cairnreader.features.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.ServerConfig
import kotlinx.coroutines.launch

/**
 * The sheet behind the login screen's "Powered by" link: point the app at a self-hosted Cairn server,
 * or reset to the default. The field is a draft, so dismissing leaves the saved server alone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSheet(model: LoginModel, onSaved: () -> Unit, onDismiss: () -> Unit) {
    var draft by rememberSaveable { mutableStateOf(model.serverURL) }
    val sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val hide: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }
    val save: () -> Unit = {
        model.viewModelScope.launch {
            model.serverURL = draft
            model.saveServer()
            onSaved()
            hide()
        }
    }

    ModalBottomSheet(onDismiss, sheetState = sheetState) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.server),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                draft,
                { draft = it },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.server)) },
                placeholder = { Text(stringResource(R.string.server_placeholder)) },
                supportingText = { Text(stringResource(R.string.server_note)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            Button(onClick = save, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save)) }
            TextButton(
                onClick = {
                    model.viewModelScope.launch {
                        model.resetServer()
                        hide()
                    }
                },
                Modifier.fillMaxWidth(),
                enabled = !model.isDefaultServer,
            ) { Text(stringResource(R.string.server_reset)) }
            Text(
                stringResource(R.string.server_default, ServerConfig.DEFAULT_URL),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
