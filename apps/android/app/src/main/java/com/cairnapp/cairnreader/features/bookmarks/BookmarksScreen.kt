package com.cairnapp.cairnreader.features.bookmarks

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.main.Route

@Composable
fun BookmarksScreen(session: UserSession, onNavigate: (Route) -> Unit, onBack: () -> Unit) {
    Text(stringResource(R.string.bookmarks))
}
