package com.cairnapp.cairnreader.features.reads

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.main.Route
import com.cairnapp.cairnreader.services.Connectivity

@Composable
fun ReadsScreen(
    model: ReadsModel, session: UserSession, connectivity: Connectivity, onNavigate: (Route) -> Unit,
) {
    Text(stringResource(R.string.reads))
}
