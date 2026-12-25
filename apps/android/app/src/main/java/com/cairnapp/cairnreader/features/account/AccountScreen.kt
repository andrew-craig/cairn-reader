package com.cairnapp.cairnreader.features.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.features.login.EmailField
import com.cairnapp.cairnreader.features.login.FormError
import com.cairnapp.cairnreader.features.login.PasswordField
import kotlinx.coroutines.launch

/** Saving a device account or changing an email account's password, and logging out. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(sessionModel: SessionModel, onBack: () -> Unit) {
    val model = viewModel { AccountModel(sessionModel.auth, onAccountChanged = sessionModel::login) }
    val snackbar = remember { SnackbarHostState() }
    var isConfirmingLogout by rememberSaveable { mutableStateOf(false) }

    val alert = model.alert
    LaunchedEffect(alert) {
        if (alert is AccountModel.Alert.Success) {
            snackbar.showSnackbar(alert.message)
            model.alert = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.account)) },
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()).widthIn(max = 600.dp).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val email = sessionModel.user?.email
            Column {
                Text(stringResource(R.string.account))
                Text(
                    email ?: stringResource(R.string.anonymous),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            HorizontalDivider()
            if (email == null) SaveAccount(model) else ChangePassword(model)
            HorizontalDivider()
            OutlinedButton(
                onClick = { isConfirmingLogout = true },
                Modifier.fillMaxWidth(),
                enabled = !model.isWorking,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.log_out)) }
        }
    }

    if (isConfirmingLogout) {
        AlertDialog(
            onDismissRequest = { isConfirmingLogout = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        isConfirmingLogout = false
                        model.viewModelScope.launch { sessionModel.logout() }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.log_out)) }
            },
            dismissButton = {
                TextButton(onClick = { isConfirmingLogout = false }) { Text(stringResource(R.string.cancel)) }
            },
            title = { Text(stringResource(R.string.log_out_question)) },
        )
    }
}

@Composable
private fun SaveAccount(model: AccountModel) {
    val autofill = LocalAutofillManager.current
    val save: () -> Unit = { model.viewModelScope.launch { model.saveAccount { autofill?.commit() } } }
    val enabled = !model.isWorking
    SectionTitle(stringResource(R.string.save_account))
    EmailField(model.email, { model.email = it }, enabled)
    PasswordField(
        stringResource(R.string.password), model.passwordState, enabled, ContentType.NewPassword,
        onDone = save,
    )
    Error(model)
    Button(onClick = save, Modifier.fillMaxWidth(), enabled) { Text(stringResource(R.string.save)) }
}

@Composable
private fun ChangePassword(model: AccountModel) {
    val autofill = LocalAutofillManager.current
    val change: () -> Unit = { model.viewModelScope.launch { model.changePassword { autofill?.commit() } } }
    val enabled = !model.isWorking
    SectionTitle(stringResource(R.string.change_password))
    PasswordField(
        stringResource(R.string.current_password), model.currentPasswordState, enabled, ContentType.Password,
    )
    PasswordField(
        stringResource(R.string.new_password), model.newPasswordState, enabled, ContentType.NewPassword,
    )
    PasswordField(
        stringResource(R.string.confirm_new_password), model.confirmPasswordState, enabled, ContentType.NewPassword,
        onDone = change,
    )
    Error(model)
    Button(onClick = change, Modifier.fillMaxWidth(), enabled) { Text(stringResource(R.string.change_password)) }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Error(model: AccountModel) {
    (model.alert as? AccountModel.Alert.Error)?.let { FormError(it.message) }
}
