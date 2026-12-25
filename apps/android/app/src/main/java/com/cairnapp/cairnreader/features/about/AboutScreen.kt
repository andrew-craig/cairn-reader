package com.cairnapp.cairnreader.features.about

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.services.SystemService

@Composable
fun AboutScreen(systemService: SystemService, onBack: () -> Unit) {
    Text(stringResource(R.string.about))
}
