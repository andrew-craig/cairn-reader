package com.cairnapp.cairnreader.features.feed

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.articlelist.ArticleListModel
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * The Feed tab: online-only `list=feed` pages in an [ArticleListModel], never written to the store
 * and never prefetched. Stored ids are left out of the pages and the search results: the store holds
 * only Reads, so a stored id has been saved. That one rule hides a row the moment it is saved (from
 * the swipe or the reader), keeps it hidden while the save is queued, and brings it back if the save
 * is rejected and its store row deleted. The last first page, after that exclusion, is kept in
 * `FeedCache` and shown with a stale banner when a refresh fails.
 */
class FeedModel(
    private val session: UserSession,
    private val now: () -> Instant = Clock.System::now,
) : ViewModel() {
    val list = ArticleListModel(viewModelScope, session.read, ContentList.FEED) { cursor ->
        session.read.listUserContents(ContentList.FEED, limit = ArticleListModel.PAGE_SIZE, cursor = cursor)
    }

    /** The list is the cached page: no page has landed since it was primed. */
    var isShowingCache by mutableStateOf(false)
        private set

    private var lastFetchedAt: Instant? = null

    init {
        list.onReset = ::pageLoaded
    }

    // region State

    /** The banner over the cached page, or over the last page after a failed refresh. */
    val notice: String?
        get() = if ((isShowingCache || list.resetFailed) && list.articles.isNotEmpty() && !list.isShowingResults) {
            "Showing cached data — pull to refresh"
        } else {
            null
        }

    /** The error state with Retry: a failed refresh with nothing to show. */
    val showsError: Boolean get() = list.resetFailed && list.articles.isEmpty() && !list.isShowingResults

    /** The row after [after] in what the list shows, for the reader's next article. */
    fun article(after: String): Article? = list.article(after)

    // endregion
    // region Actions

    /**
     * Follows the stored ids into the list's `exclude` until cancelled; the screen runs it while it
     * is shown. A change rewrites the cache, so a saved row leaves the cached page too.
     */
    suspend fun observeSaved() {
        try {
            session.articles.observeStoredIDs().collect { ids ->
                if (ids == list.exclude) return@collect
                list.exclude = ids
                if (!list.isLoading) saveCache()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Observing stored ids failed", e)
        }
    }

    /**
     * Refreshes unless the last page is under [REFETCH_INTERVAL] old or a query is held. With
     * nothing listed yet, the cached page shows first, so a failed refresh is not a blank tab.
     */
    suspend fun appear() {
        lastFetchedAt?.let { if (now() - it <= REFETCH_INTERVAL) return }
        if (list.searchQuery != null) return
        if (list.articles.isEmpty()) {
            val cached = session.feedCache.load()
            if (cached.isNotEmpty() && list.articles.isEmpty()) {
                list.prime(cached)
                isShowingCache = true
            }
        }
        list.refresh()
    }

    /**
     * Stores the item as a Reads item and queues the move (`ArticleMutations.saveToReads`); the row
     * leaves through `exclude`. A refusal is `MainTabs`' to tell (`Outbox.rejections`).
     */
    suspend fun saveToReads(article: Article) {
        try {
            session.mutations.saveToReads(article)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Saving to Reads failed", e)
        }
    }

    // endregion

    private suspend fun pageLoaded() {
        lastFetchedAt = now()
        isShowingCache = false
        saveCache()
    }

    /** Writes the page as listed (after exclusion); not while search results replace it. */
    private suspend fun saveCache() {
        if (list.isShowingResults) return
        try {
            session.feedCache.save(list.articles.take(ArticleListModel.PAGE_SIZE))
        } catch (e: IOException) {
            Log.e(TAG, "Caching the Feed failed", e)
        }
    }

    companion object {
        /** Minimum time between refreshes triggered by the tab appearing. */
        val REFETCH_INTERVAL = 30.seconds

        private const val TAG = "feed"
    }
}
