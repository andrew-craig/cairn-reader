package com.cairnapp.cairnreader.features.subscriptions

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.services.Connectivity

@Composable
fun SubscriptionListScreen(
    session: UserSession, connectivity: Connectivity, kind: SubscriptionListModel.Kind, onBack: () -> Unit,
) {
    Text(
        stringResource(
            when (kind) {
                SubscriptionListModel.Kind.RSS -> R.string.rss
                SubscriptionListModel.Kind.SOCIAL -> R.string.social
                SubscriptionListModel.Kind.NEWSLETTERS -> R.string.newsletters
            },
        ),
    )
}
