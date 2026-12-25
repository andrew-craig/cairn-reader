package com.cairnapp.cairnreader.features.feed

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.features.main.Route

@Composable
fun FeedScreen(model: FeedModel, onNavigate: (Route) -> Unit) {
    Text(stringResource(R.string.feed))
}
