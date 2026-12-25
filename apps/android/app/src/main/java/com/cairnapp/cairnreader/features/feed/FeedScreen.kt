package com.cairnapp.cairnreader.features.feed

import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.features.articlelist.ArticleListPlaceholder
import com.cairnapp.cairnreader.features.articlelist.ArticleListView
import com.cairnapp.cairnreader.features.articlelist.ArticleRowAction
import com.cairnapp.cairnreader.features.main.Route
import kotlinx.coroutines.launch

/**
 * The Feed tab: `list=feed` pages (or search results) in [ArticleListView], with search,
 * pull-to-refresh, full-swipe Save to Reads and the cached-data notice.
 */
@Composable
fun FeedScreen(model: FeedModel, onNavigate: (Route) -> Unit) {
    val list = model.list
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.observeSaved() }
    }
    // The model's scope, here and below: leaving the tab must not cancel the request.
    LifecycleResumeEffect(model) {
        model.viewModelScope.launch { model.appear() }
        onPauseOrDispose {}
    }

    ArticleListView(
        title = stringResource(R.string.feed),
        articles = list.articles,
        search = list,
        searchPrompt = stringResource(R.string.search_feed),
        placeholder = ArticleListPlaceholder(
            list.isLoading, model.showsError, stringResource(R.string.feed_error),
            stringResource(R.string.feed_empty), R.drawable.ic_feed,
        ),
        onRefresh = { model.viewModelScope.launch { list.refresh() } },
        canLoadMore = list.canLoadMore,
        isLoadingMore = list.isLoadingMore,
        onLastRowAppear = { model.viewModelScope.launch { list.loadMore() } },
        onSelect = { onNavigate(Route.Article(it)) },
        notice = model.notice,
        rowAction = ArticleRowAction(
            stringResource(R.string.save_to_reads), R.drawable.ic_read, CairnTheme.colors.info,
            SwipeToDismissBoxValue.StartToEnd,
        ) { model.viewModelScope.launch { model.saveToReads(it) } },
    )
}
