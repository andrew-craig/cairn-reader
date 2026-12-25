package com.cairnapp.cairnreader.features.articlelist

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.UserContentResponse
import com.cairnapp.cairnreader.services.Page
import com.cairnapp.cairnreader.services.ReadService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A network article list (Feed, Bookmarks) and the search of every tab: cursor paging, refresh, and
 * a debounced live search whose results replace the list while a query is held. Clearing the query
 * shows the list again at once and refreshes it quietly.
 *
 * Responses are applied only while still current: a reset supersedes every earlier page request, and
 * a search response counts only if no later search started and the query did not change since.
 *
 * Belongs to a screen's model and works in its [scope]; used on the main thread only.
 */
class ArticleListModel(
    private val scope: CoroutineScope,
    /** Fetches one page of the list, the first for a null cursor. Null is a search-only model (Reads, whose list is
     *  the store). */
    private val fetchPage: (suspend (cursor: String?) -> Page<UserContentResponse>)?,
    private val search: suspend (query: String) -> Page<UserContentResponse>,
    private val debounce: Duration = SEARCH_DEBOUNCE,
) {
    /** Searches [list] (null: every list) through [read]. */
    constructor(
        scope: CoroutineScope, read: ReadService, list: ContentList?,
        fetchPage: (suspend (cursor: String?) -> Page<UserContentResponse>)?,
    ) : this(scope, fetchPage, search = { query -> read.searchUserContents(query, list, limit = PAGE_SIZE) })

    private var queryText by mutableStateOf("")

    /** The search field's text. */
    var query: String
        get() = queryText
        set(value) {
            val oldQuery = searchQuery
            queryText = value
            if (searchQuery != oldQuery) queryChanged()
        }

    /**
     * Ids left out of the list and the search results, applied when read, so a row hides (and comes
     * back) as the set changes.
     */
    var exclude by mutableStateOf(emptySet<String>())

    /** True until the first reset has finished. */
    var isLoading by mutableStateOf(fetchPage != null)
        private set
    var isLoadingMore by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(false)
        private set

    /** The last reset failed; the list is whatever it was before. */
    var resetFailed by mutableStateOf(false)
        private set

    /** A failed search or load-more, for a snackbar; set to null to dismiss. */
    var alertMessage by mutableStateOf<String?>(null)

    /**
     * Called after each first page that lands: from [refresh] and from the quiet refresh after a
     * search is cleared.
     */
    var onReset: suspend () -> Unit = {}

    /** The list's pages. */
    private var items by mutableStateOf(emptyList<Article>())

    /** Results for the held query; null while none are showing. */
    private var results by mutableStateOf<List<Article>?>(null)

    private var cursor: String? = null

    /** Bumped by each reset: a page response from an earlier generation is dropped. */
    private var generation = 0
    private var isResetting by mutableStateOf(false)

    /** Bumped by each search and query change: an earlier search response is dropped. */
    private var searchGeneration = 0
    private var debounceJob: Job? = null

    /** The trimmed query, null when blank. */
    val searchQuery: String? get() = queryText.trim().ifEmpty { null }

    /** Whether search results replace the list. */
    val isShowingResults: Boolean get() = results != null

    /** Whether [loadMore] has a page to load and nothing it must wait for. */
    val canLoadMore: Boolean get() = hasMore && !isResetting && searchQuery == null

    /** What the list shows: the results for the held query, or the list's pages. */
    val articles: List<Article> get() = (results ?: items).filter { it.id !in exclude }

    /** The row after [after] in what the list shows, for the reader's next article. */
    fun article(after: String): Article? = articles.article(after)

    /**
     * Reloads the first page, or reruns the search while a query is held. What appearing,
     * pull-to-refresh and Retry call.
     */
    suspend fun refresh() {
        val query = searchQuery
        if (query != null) {
            debounceJob?.cancel()
            runSearch(query)
        } else {
            reset()
        }
    }

    /**
     * Appends the next page; does nothing while searching, while a page is loading or after the last
     * page. What the last row appearing calls.
     */
    suspend fun loadMore() {
        val fetchPage = fetchPage ?: return
        val cursor = cursor ?: return
        if (!canLoadMore || isLoadingMore) return
        val generation = generation
        isLoadingMore = true
        try {
            val page = fetchPage(cursor)
            if (generation != this.generation) return
            items += page.data.map(::Article)
            apply(page.pagination)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != this.generation) return
            Log.e(TAG, "Loading more articles failed", e)
            alertMessage = "Failed to load articles. Please try again."
        } finally {
            isLoadingMore = false
        }
    }

    /** Shows [articles] (e.g. a cached copy) until the first page lands. */
    fun prime(articles: List<Article>) {
        items = articles
        isLoading = false
    }

    /** Takes a row out of the list and the results, e.g. after an archive from search results. */
    fun remove(id: String) {
        items = items.filter { it.id != id }
        results = results?.filter { it.id != id }
    }

    /**
     * Loads the first page. The cursor is kept until the page lands, so a failed reset leaves
     * load-more continuing the list on screen.
     */
    private suspend fun reset() {
        val fetchPage = fetchPage ?: return
        val generation = ++generation
        isResetting = true
        try {
            val page = fetchPage(null)
            if (generation != this.generation) return
            items = page.data.map(::Article)
            apply(page.pagination)
            resetFailed = false
            onReset()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != this.generation) return
            Log.e(TAG, "Loading articles failed", e)
            resetFailed = true
        } finally {
            if (generation == this.generation) {
                isResetting = false
                isLoading = false
            }
        }
    }

    private fun apply(pagination: Page.Pagination) {
        cursor = pagination.cursor
        hasMore = pagination.hasMore
    }

    private fun queryChanged() {
        debounceJob?.cancel()
        searchGeneration++
        val query = searchQuery
        if (query == null) {
            if (results != null) {
                results = null
                scope.launch { reset() }
            }
            return
        }
        debounceJob = scope.launch {
            delay(debounce)
            runSearch(query)
        }
    }

    private suspend fun runSearch(query: String) {
        val generation = ++searchGeneration
        try {
            val page = search(query)
            if (generation != searchGeneration) return
            results = page.data.map(::Article)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != searchGeneration) return
            Log.e(TAG, "Searching articles failed", e)
            alertMessage = "Failed to search articles. Please try again."
        }
    }

    companion object {
        /** Page size of every list, as in the React Native app. */
        const val PAGE_SIZE = 20

        /** Live search starts this long after the last keystroke. */
        val SEARCH_DEBOUNCE = 300.milliseconds

        private const val TAG = "list"
    }
}

/** The article after [after]; null when it is last or not listed. */
fun List<Article>.article(after: String): Article? {
    val index = indexOfFirst { it.id == after }
    return if (index < 0) null else getOrNull(index + 1)
}
