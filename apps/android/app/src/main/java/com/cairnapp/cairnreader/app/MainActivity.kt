package com.cairnapp.cairnreader.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.features.login.LoginModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as CairnReaderApp
        setContent {
            CairnTheme {
                RootView(
                    app.sessionModel, app.connectivity, app.systemService, app.localNetworkAccess,
                    loginModel = viewModel {
                        LoginModel(app.sessionModel.auth, app.server, onSignedIn = app.sessionModel::login)
                    },
                )
            }
        }
    }
}
