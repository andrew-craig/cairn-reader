package com.cairnapp.cairnreader.features.login

import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.ServerConfig

class LoginModel(
    private val auth: AuthService,
    private val server: ServerConfig,
    private val onSignedIn: suspend () -> Unit,
) : ViewModel()
