package com.cairnapp.cairnreader.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import com.cairnapp.cairnreader.features.login.LoginModel
import com.cairnapp.cairnreader.features.login.LoginScreen
import com.cairnapp.cairnreader.features.main.MainTabs
import com.cairnapp.cairnreader.services.Connectivity
import com.cairnapp.cairnreader.services.SystemService

/** What the root shows for the session's state. */
sealed interface RootScreen {
    data object Loading : RootScreen
    data object SignedOut : RootScreen
    data class SignedIn(val session: UserSession) : RootScreen

    companion object {
        operator fun invoke(model: SessionModel): RootScreen {
            val session = model.session
            return when {
                model.isLoading -> Loading
                session != null -> SignedIn(session)
                else -> SignedOut
            }
        }
    }
}

/**
 * Progress while the saved session is checked, Login when signed out, the tabs when signed in. The
 * offline banner sits above all three. Also asks for local network access when the server needs it.
 *
 * Window insets: the app draws edge to edge, and whatever is drawn at an edge consumes that edge's
 * insets (the banner the top, `MainTabs` the edge its navigation bar or rail is on). A screen
 * handles the rest with its own `Scaffold` and app bar, and must apply the padding they give it.
 */
@Composable
fun RootView(
    sessionModel: SessionModel,
    connectivity: Connectivity,
    systemService: SystemService,
    localNetworkAccess: LocalNetworkAccess,
    loginModel: LoginModel,
) {
    val isOnline by connectivity.isOnline.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LocalNetworkPermission(localNetworkAccess, isOnline, snackbar)
    val top = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
    Surface(Modifier.fillMaxSize()) {
        Column {
            if (!isOnline) OfflineBanner(Modifier.windowInsetsPadding(top))
            Box(
                if (isOnline) Modifier.fillMaxSize() else Modifier.fillMaxSize().consumeWindowInsets(top),
                contentAlignment = Alignment.Center,
            ) {
                when (val screen = RootScreen(sessionModel)) {
                    RootScreen.Loading -> CircularProgressIndicator()
                    RootScreen.SignedOut -> LoginScreen(loginModel)
                    // The key and the store owner end navigation state and screen models with the account.
                    is RootScreen.SignedIn -> key(screen.session.user.id) {
                        CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
                            MainTabs(screen.session, sessionModel, connectivity, systemService)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.BottomCenter) { SnackbarHost(snackbar) }
    }
}
