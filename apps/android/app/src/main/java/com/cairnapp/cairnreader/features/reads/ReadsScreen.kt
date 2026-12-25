package com.cairnapp.cairnreader.features.reads

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.addlink.AddLinkModel
import com.cairnapp.cairnreader.features.addlink.AddLinkSheet
import com.cairnapp.cairnreader.features.articlelist.ArticleListPlaceholder
import com.cairnapp.cairnreader.features.articlelist.ArticleListView
import com.cairnapp.cairnreader.features.articlelist.ArticleRowAction
import com.cairnapp.cairnreader.features.main.Route
import com.cairnapp.cairnreader.services.Connectivity
import kotlinx.coroutines.launch

/**
 * The Reads tab: the store's rows (or search results) in [ArticleListView], with search,
 * pull-to-refresh, full-swipe archive, the cached-data notice and the add-link sheet.
 */
@Composable
fun ReadsScreen(
    model: ReadsModel, session: UserSession, connectivity: Connectivity, onNavigate: (Route) -> Unit,
) {
    var isAddingLink by rememberSaveable { mutableStateOf(false) }
    val window = model.window
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, window, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.observe(window) }
    }
    // The model's scope, here and below: leaving the tab must not cancel the wait for a sync.
    LifecycleResumeEffect(model) {
        model.viewModelScope.launch { model.appear() }
        onPauseOrDispose {}
    }

    ArticleListView(
        title = stringResource(R.string.reads),
        articles = model.articles,
        search = model.search,
        searchPrompt = stringResource(R.string.search_reads),
        placeholder = ArticleListPlaceholder(
            model.isLoading, model.showsError, stringResource(R.string.reads_error),
            stringResource(R.string.reads_empty), R.drawable.ic_read,
        ),
        onRefresh = { model.viewModelScope.launch { model.refresh() } },
        canLoadMore = model.canLoadMore,
        isLoadingMore = model.isSyncingMore,
        onLastRowAppear = { model.viewModelScope.launch { model.loadMore() } },
        onSelect = { onNavigate(Route.Article(it)) },
        pending = model.pendingIDs,
        notice = model.notice,
        rowAction = ArticleRowAction(
            stringResource(R.string.archive), R.drawable.ic_archive, CairnTheme.colors.success,
            SwipeToDismissBoxValue.EndToStart,
        ) { model.viewModelScope.launch { model.archive(it) } },
    ) {
        IconButton(onClick = { isAddingLink = true }) {
            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add_link))
        }
    }

    if (isAddingLink) {
        AddLinkSheet(
            session.read, AddLinkModel.Mode.LINK, connectivity,
            onAdded = { model.viewModelScope.launch { model.refresh() } },
            onDismiss = { isAddingLink = false },
        )
    }
}
