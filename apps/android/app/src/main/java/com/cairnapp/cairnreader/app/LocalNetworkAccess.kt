package com.cairnapp.cairnreader.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.ServerConfig
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Whether the user has to be asked before the app can reach its server: Android 17 blocks addresses on
 * the local network until then, where a self-hosted server often is. Lives as long as the process, so
 * that each server is asked about once per launch.
 */
class LocalNetworkAccess(
    server: ServerConfig,
    private val lookupTimeout: Duration = 5.seconds,
    /** Blocks; throws [UnknownHostException]. A literal address is returned without a query. */
    private val lookup: (host: String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    val serverURL: Flow<String> = server.urls

    /** Runs lookups. They cannot be interrupted, so one that times out is left to end by itself. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val asked = mutableSetOf<String>()

    /** True the first time it is called for a server on the local network. */
    suspend fun shouldAsk(url: String): Boolean = url !in asked && isLocalNetwork(url) && asked.add(url)

    /**
     * Whether [url]'s host is a `.local` name (resolving one needs the permission too) or has an
     * address on the local network. False when it cannot be resolved in time.
     */
    private suspend fun isLocalNetwork(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host?.trimEnd('.') ?: return false
        if (host.endsWith(".local")) return true
        val addresses = scope.async {
            try {
                lookup(host)
            } catch (_: UnknownHostException) {
                emptyList()
            }
        }
        return withTimeoutOrNull(lookupTimeout) { addresses.await() }.orEmpty().any(::isLocalNetwork)
    }

    companion object {
        /** Whether [address] is private (RFC 1918, or `fc00::/7` for IPv6) or link-local. Loopback is not. */
        fun isLocalNetwork(address: InetAddress): Boolean =
            address.isSiteLocalAddress || address.isLinkLocalAddress ||
                address.address.let { it.size == 16 && it[0].toInt() and 0xfe == 0xfc }
    }
}

/**
 * Asks for access to the local network when the app's server needs it: at launch, after the server
 * changes, and when the device comes online, as the server's name may not have resolved before.
 */
@Composable
fun LocalNetworkPermission(access: LocalNetworkAccess, isOnline: Boolean, snackbar: SnackbarHostState) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val refused = stringResource(R.string.local_network_refused)
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) scope.launch { snackbar.showSnackbar(refused, duration = SnackbarDuration.Long) }
    }
    val serverURL by access.serverURL.collectAsStateWithLifecycle(null)
    LaunchedEffect(serverURL, isOnline) {
        val url = serverURL ?: return@LaunchedEffect
        val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return@LaunchedEffect
        if (access.shouldAsk(url)) request.launch(permission)
    }
}
