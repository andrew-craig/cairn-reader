package com.cairnapp.cairnreader.features.account

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.SessionModel

@Composable
fun AccountScreen(sessionModel: SessionModel, onBack: () -> Unit) {
    Text(stringResource(R.string.account))
}
