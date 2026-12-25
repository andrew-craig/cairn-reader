package com.cairnapp.cairnreader.features.you

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.SessionModel
import com.cairnapp.cairnreader.features.login.FormError
import com.cairnapp.cairnreader.features.main.Route
import java.text.NumberFormat
import kotlinx.coroutines.launch

/**
 * The profile hub: the account name, the counted lists, then Account and About. [model] is owned by
 * `MainTabs`, which follows the outbox's favourite changes into it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun YouScreen(model: YouModel, sessionModel: SessionModel, onNavigate: (Route) -> Unit) {
    // Also when the app returns to the foreground on this tab. The fetch is the model's: leaving the tab
    // does not cancel it.
    LifecycleStartEffect(model) {
        model.isVisible = true
        model.viewModelScope.launch { model.refreshIfStale() }
        onStopOrDispose { model.isVisible = false }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(title = { Text(stringResource(R.string.you)) }, scrollBehavior = scrollBehavior)
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                sessionModel.user?.email ?: stringResource(R.string.anonymous_user),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(R.string.bookmarks, model.bookmarksCount) { onNavigate(Route.Bookmarks) }
            Row(R.string.rss, model.rssCount) { onNavigate(Route.Rss) }
            Row(R.string.social, model.socialCount) { onNavigate(Route.Social) }
            Row(R.string.newsletters, model.newslettersCount) { onNavigate(Route.Newsletters) }
            model.errorMessage?.let {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { FormError(it) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(R.string.account) { onNavigate(Route.Account) }
            Row(R.string.about) { onNavigate(Route.About) }
        }
    }
}

@Composable
private fun Row(title: Int, count: Int? = null, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        trailingContent = count?.let {
            {
                Text(
                    NumberFormat.getIntegerInstance().format(it),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        },
    ) { Text(stringResource(title)) }
}
