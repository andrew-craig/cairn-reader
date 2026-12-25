package com.cairnapp.cairnreader.features.login

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.ChecksSdkIntAtLeast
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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.services.ServerConfig
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(model: LoginModel) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showsServerSheet by rememberSaveable { mutableStateOf(false) }
    val refused = stringResource(R.string.local_network_refused)
    val requestLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) scope.launch { snackbar.showSnackbar(refused, duration = SnackbarDuration.Long) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LoginForm(model, Modifier.weight(1f))
            val chooseServer = stringResource(R.string.choose_server)
            TextButton(
                onClick = { showsServerSheet = true },
                Modifier.semantics { onClick(chooseServer, null) },
                enabled = !model.isWorking,
            ) {
                Text(
                    buildAnnotatedString {
                        append(stringResource(R.string.powered_by))
                        append(" ")
                        withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
                            append(stringResource(R.string.powered_by_name))
                        }
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

    // Once the saved server is known, as the sheet starts with it.
    if (showsServerSheet && model.savedServerURL != null) {
        ServerSheet(
            model,
            onSaved = {
                if (needsLocalNetworkPermission(context, model.serverURL)) {
                    requestLocalNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }
            },
            onDismiss = { showsServerSheet = false },
        )
    }
}

@Composable
private fun LoginForm(model: LoginModel, modifier: Modifier) {
    val autofill = LocalAutofillManager.current
    val savePassword: () -> Unit = { autofill?.commit() }
    val signIn: () -> Unit = { model.viewModelScope.launch { model.signIn(savePassword) } }
    val enabled = !model.isWorking
    Column(
        modifier.verticalScroll(rememberScrollState()).widthIn(max = 480.dp).fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.wordmark),
                color = CairnTheme.colors.brand,
                style = MaterialTheme.typography.displayLarge,
            )
            Text(
                stringResource(R.string.tagline),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        Button(
            onClick = { model.viewModelScope.launch { model.continueWithDevice() } },
            Modifier.fillMaxWidth(),
            enabled,
        ) { Text(stringResource(R.string.continue_with_device), textAlign = TextAlign.Center) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        EmailField(model.email, { model.email = it }, enabled)
        PasswordField(
            stringResource(R.string.password), model.passwordState, enabled, ContentType.Password, onDone = signIn,
        )
        // Next to what the user last touched: under the buttons it could be off the screen.
        model.errorMessage?.let { FormError(it) }
        Button(onClick = signIn, Modifier.fillMaxWidth(), enabled) { Text(stringResource(R.string.sign_in)) }
        OutlinedButton(
            onClick = { model.viewModelScope.launch { model.createAccount(savePassword) } },
            Modifier.fillMaxWidth(),
            enabled,
        ) { Text(stringResource(R.string.create_account)) }
    }
}

/** Whether Android would block requests to [serverURL] until the user allows local network access. */
@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.CINNAMON_BUN)
private fun needsLocalNetworkPermission(context: Context, serverURL: String): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN && ServerConfig.isLocalNetwork(serverURL) &&
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
