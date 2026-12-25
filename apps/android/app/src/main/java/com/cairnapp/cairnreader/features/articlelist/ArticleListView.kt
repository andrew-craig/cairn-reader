package com.cairnapp.cairnreader.features.articlelist

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cairnapp.cairnreader.R
import com.cairnapp.cairnreader.app.CairnTheme
import com.cairnapp.cairnreader.models.Article
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the screen shows while it has no rows and is not showing search results. */
data class ArticleListPlaceholder(
    val isLoading: Boolean,
    val showsError: Boolean,
    val errorTitle: String,
    val emptyTitle: String,
    @DrawableRes val emptyImage: Int,
)

/** What a full swipe across a row, [direction] only, does. TalkBack offers it as an action. */
data class ArticleRowAction(
    val label: String,
    @DrawableRes val icon: Int,
    val color: Color,
    val direction: SwipeToDismissBoxValue,
    val perform: (Article) -> Unit,
)

/**
 * The whole screen of Reads, Feed and Bookmarks around their models: the app bar with the header
 * search, pull-to-refresh, an optional notice, one [ArticleRow] per article, paging when the last row
 * shows, the empty, loading and error states, and [search]'s failures as a snackbar.
 *
 * [onRefresh] starts a refresh and returns its job, which must outlive the screen: leaving mid-way
 * ends only the wait here. A screen without [onBack] is a tab's root, with a large title.
 */
@Composable
fun ArticleListView(
    title: String,
    articles: List<Article>,
    search: ArticleListModel,
    searchPrompt: String,
    placeholder: ArticleListPlaceholder,
    onRefresh: () -> Job,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLastRowAppear: () -> Unit,
    onSelect: (Article) -> Unit,
    /** Ids whose row shows the pending-save note. */
    pending: Set<String> = emptySet(),
    /** A line above the rows, e.g. that the list is cached. */
    notice: String? = null,
    rowAction: ArticleRowAction? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    var isSearching by rememberSaveable { mutableStateOf(false) }
    val searchText = rememberTextFieldState()
    LaunchedEffect(search) { snapshotFlow { searchText.text.toString() }.collect { search.query = it } }
    val closeSearch = {
        searchText.clearText()
        isSearching = false
    }
    BackHandler(isSearching, closeSearch)

    val pinned = TopAppBarDefaults.pinnedScrollBehavior()
    val collapsing = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val scrollBehavior = if (isSearching || onBack != null) pinned else collapsing

    val snackbar = remember { SnackbarHostState() }
    val message = search.alertMessage
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            search.alertMessage = null
        }
    }

    // The list keeps its place while results replace it; each query's results start at the top.
    val listState = rememberLazyListState()
    val resultsState = key(search.searchQuery) { rememberLazyListState() }

    val scope = rememberCoroutineScope()
    var isRefreshing by remember { mutableStateOf(false) }
    val refresh = {
        isRefreshing = true
        scope.launch {
            onRefresh().join()
            isRefreshing = false
        }
        Unit
    }

    Scaffold(
        topBar = {
            AnimatedContent(isSearching, transitionSpec = { fadeIn() togetherWith fadeOut() }) { searching ->
                if (searching) {
                    HeaderSearch(searchText, searchPrompt, closeSearch, pinned)
                } else {
                    val barActions: @Composable RowScope.() -> Unit = {
                        IconButton(onClick = { isSearching = true }) {
                            Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search))
                        }
                        actions()
                    }
                    if (onBack == null) {
                        LargeTopAppBar({ Text(title) }, actions = barActions, scrollBehavior = collapsing)
                    } else {
                        TopAppBar(
                            { Text(title) },
                            navigationIcon = {
                                IconButton(onBack) {
                                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                                }
                            },
                            actions = barActions,
                            scrollBehavior = pinned,
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        // Includes the keyboard, so the last results can be scrolled above it.
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val direction = LocalLayoutDirection.current
        PullToRefreshBox(
            isRefreshing,
            refresh,
            Modifier.fillMaxSize().padding(
                start = padding.calculateStartPadding(direction),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction),
            ),
        ) {
            // Inside the pull: a collapsed bar expands before a pull down refreshes.
            Column(Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)) {
                val bottom = PaddingValues(bottom = padding.calculateBottomPadding())
                if (articles.isEmpty()) {
                    Box(Modifier.padding(bottom)) {
                        if (search.isShowingResults) {
                            EmptyState(
                                stringResource(R.string.no_results, search.query.trim()),
                                R.drawable.ic_search,
                                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                                stringResource(R.string.no_results_description),
                            )
                        } else {
                            Placeholder(placeholder, onRetry = refresh)
                        }
                    }
                } else {
                    // Above the list, not its first row: one inserted over the top row would be out of sight.
                    if (notice != null) {
                        Text(
                            notice,
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Rows(
                        articles, pending, if (search.isShowingResults) resultsState else listState, bottom,
                        canLoadMore, isLoadingMore, onLastRowAppear, onSelect, rowAction,
                    )
                }
            }
        }
    }
}

/** Scrollable, so that it can be pulled to refresh and fits any font size. */
@Composable
private fun Placeholder(placeholder: ArticleListPlaceholder, onRetry: () -> Unit) {
    val modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
    when {
        placeholder.isLoading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        placeholder.showsError -> EmptyState(
            placeholder.errorTitle,
            R.drawable.ic_wifi_off,
            modifier,
            stringResource(R.string.list_error_description),
        ) {
            Button(onRetry) { Text(stringResource(R.string.retry)) }
        }
        else -> EmptyState(placeholder.emptyTitle, placeholder.emptyImage, modifier)
    }
}

@Composable
private fun Rows(
    articles: List<Article>,
    pending: Set<String>,
    state: LazyListState,
    contentPadding: PaddingValues,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLastRowAppear: () -> Unit,
    onSelect: (Article) -> Unit,
    rowAction: ArticleRowAction?,
) {
    // The list holds on to its first row by key, so newer rows would land out of sight above it. At the
    // top, stay at the top. An effect that runs before the layout, not `LaunchedEffect`.
    DisposableEffect(state, articles.first().id) {
        if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        onDispose {}
    }
    LazyColumn(Modifier.fillMaxSize(), state, contentPadding) {
        items(articles, key = { it.id }) { article ->
            Column(Modifier.animateItem()) {
                SwipeableRow(article, rowAction) {
                    ArticleRow(
                        article,
                        onClick = { onSelect(article) },
                        Modifier.semantics {
                            if (rowAction != null) {
                                customActions = listOf(
                                    CustomAccessibilityAction(rowAction.label) {
                                        rowAction.perform(article)
                                        true
                                    },
                                )
                            }
                        },
                        pending = article.id in pending,
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
            // Again once it can load: the last row may already show when the first page lands.
            if (canLoadMore && article.id == articles.last().id) {
                LaunchedEffect(articles.size) { onLastRowAppear() }
            }
        }
        if (isLoadingMore) {
            item(key = "loading", contentType = "loading") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }
    }
}

/** The row leaves only when the model drops its article; still here a moment after the swipe, it springs back. */
@Composable
internal fun SwipeableRow(article: Article, action: ArticleRowAction?, content: @Composable () -> Unit) {
    if (action == null) return content()

    // Not saved: a row that comes back (a refused save) must not come back swiped away.
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled) { distance -> distance / 2 } }
    val perform by rememberUpdatedState { action.perform(article) }
    LaunchedEffect(state.settledValue) {
        if (state.settledValue != SwipeToDismissBoxValue.Settled) {
            perform()
            delay(1.seconds)
            state.reset()
        }
    }
    val isStartToEnd = action.direction == SwipeToDismissBoxValue.StartToEnd
    SwipeToDismissBox(
        state,
        backgroundContent = {
            Row(
                Modifier.fillMaxSize().background(action.color).padding(horizontal = 24.dp),
                horizontalArrangement = if (isStartToEnd) Arrangement.Start else Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The accessibility action says it.
                Icon(painterResource(action.icon), contentDescription = null, tint = CairnTheme.colors.onAccent)
            }
        },
        enableDismissFromStartToEnd = isStartToEnd,
        enableDismissFromEndToStart = !isStartToEnd,
    ) {
        content()
    }
}
