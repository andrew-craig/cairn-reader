package com.cairnapp.cairnreader.features.you

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.features.main.Route

@Composable
fun YouScreen(model: YouModel, sessionModel: SessionModel, onNavigate: (Route) -> Unit) {
    val rows = listOf(
        R.string.bookmarks to Route.Bookmarks,
        R.string.rss to Route.Rss,
        R.string.social to Route.Social,
        R.string.newsletters to Route.Newsletters,
        R.string.account to Route.Account,
        R.string.about to Route.About,
    )
    Column(Modifier.safeDrawingPadding()) {
        for ((title, route) in rows) TextButton(onClick = { onNavigate(route) }) { Text(stringResource(title)) }
    }
}
