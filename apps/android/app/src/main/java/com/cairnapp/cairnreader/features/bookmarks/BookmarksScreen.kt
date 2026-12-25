package com.cairnapp.cairnreader.features.bookmarks

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.articlelist.ArticleListPlaceholder
import com.cairnapp.cairnreader.features.articlelist.ArticleListView
import com.cairnapp.cairnreader.features.main.Route
import kotlinx.coroutines.launch

/**
 * Bookmarks, pushed from You: the favourites (or search results) in [ArticleListView], with search
 * and pull-to-refresh, and no swipe action.
 */
@Composable
fun BookmarksScreen(session: UserSession, onNavigate: (Route) -> Unit, onBack: () -> Unit) {
    val model = viewModel { BookmarksModel(session) }
    val list = model.list
    // The model's scope, here and below: opening an article must not cancel the request.
    LifecycleResumeEffect(model) {
        model.viewModelScope.launch { model.appear() }
        onPauseOrDispose {}
    }

    ArticleListView(
        title = stringResource(R.string.bookmarks),
        articles = list.articles,
        search = list,
        searchPrompt = stringResource(R.string.search_bookmarks),
        placeholder = ArticleListPlaceholder(
            list.isLoading, model.showsError, stringResource(R.string.bookmarks_error),
            stringResource(R.string.bookmarks_empty), R.drawable.ic_bookmark,
        ),
        onRefresh = { model.viewModelScope.launch { list.refresh() } },
        canLoadMore = list.canLoadMore,
        isLoadingMore = list.isLoadingMore,
        onLastRowAppear = { model.viewModelScope.launch { list.loadMore() } },
        onSelect = { onNavigate(Route.Article(it)) },
        notice = model.notice,
        onBack = onBack,
    )
}
