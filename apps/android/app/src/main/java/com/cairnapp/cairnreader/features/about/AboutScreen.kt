package com.cairnapp.cairnreader.features.about

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.SystemService
import kotlinx.coroutines.CancellationException

/** The app's and the server's versions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(systemService: SystemService, onBack: () -> Unit) {
    val serverVersion by produceState(stringResource(R.string.loading), systemService) {
        value = serverVersionText(systemService)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.about)) },
                navigationIcon = {
                    IconButton(onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            ListItem(supportingContent = { Text(appVersion(LocalContext.current)) }) {
                Text(stringResource(R.string.app_version))
            }
            ListItem(supportingContent = { Text(serverVersion) }) { Text(stringResource(R.string.server_version)) }
        }
    }
}

internal fun appVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

/**
 * The server's version, "Unknown" when it reports none (the cloud backend may not), or "Unavailable"
 * when it could not be read.
 */
internal suspend fun serverVersionText(service: SystemService): String = try {
    service.serverVersion() ?: "Unknown"
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e("about", "Fetching the server version failed", e)
    "Unavailable"
}
