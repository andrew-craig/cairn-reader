package com.cairnapp.cairnreader.features.reads

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.articlelist.ArticleListModel
import com.cairnapp.cairnreader.features.articlelist.article
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.services.ReadsCursor
import com.cairnapp.cairnreader.store.ReadsEntry
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * The Reads tab: its rows are the store's, followed through `ArticleStore.observeReads`; syncing
 * writes pages into the store through `Sync` and widens the window of stored rows shown. It keeps no
 * list of its own, so a row archived, saved or changed anywhere shows here through the store. Search
 * results ([ArticleListModel], `list=reads`) replace the rows while a query is held.
 */
class ReadsModel(
    private val session: UserSession,
    private val now: () -> Instant = Clock.System::now,
) : ViewModel() {
    /** Which stored rows are shown. */
    sealed interface Window {
        /** The newest [count]: nothing has synced yet. */
        data class Newest(val count: Int) : Window

        /**
         * Every row added at or after [date]: the oldest synced page's last `addedAt`. Null once the
         * last page has synced: every row.
         */
        data class AddedSince(val date: Instant?) : Window
    }

    val search = ArticleListModel(viewModelScope, session.read, ContentList.READS, fetchPage = null)

    var window by mutableStateOf<Window>(Window.Newest(STORED_LIMIT))
        private set

    /** The rows in the window, as last observed. */
    var entries by mutableStateOf(emptyList<ReadsEntry>())
        private set

    /** The last sync (or the store) failed; the rows are what the store had. */
    var syncFailed by mutableStateOf(false)
        private set
    var isSyncingMore by mutableStateOf(false)
        private set

    private var isObserved by mutableStateOf(false)
    private var isSyncingFirstPage by mutableStateOf(false)

    private var lastSyncedAt: Instant? = null

    /** Where the next page starts; null before the first sync and after the last page. */
    private var cursor by mutableStateOf<ReadsCursor?>(null)

    /** Bumped by each first-page sync: a page sync from an earlier generation is not applied. */
    private var generation = 0

    // region State

    /** What the list shows: the search results while they replace the rows, else the rows. */
    val articles: List<Article>
        get() = if (search.isShowingResults) search.articles else entries.map { it.article }

    /** Ids with a queued Save to Reads. */
    val pendingIDs: Set<String> get() = entries.filter { it.pendingSave }.mapTo(mutableSetOf()) { it.id }

    /** Nothing to show yet: the store has not answered, or it is empty and the first sync runs. */
    val isLoading: Boolean
        get() = entries.isEmpty() && (!isObserved || (window is Window.Newest && isSyncingFirstPage))

    /** Whether [loadMore] has a page to sync and nothing it must wait for. */
    val canLoadMore: Boolean get() = cursor != null && !isSyncingFirstPage && search.searchQuery == null

    /** The banner over cached rows after a failed sync. */
    val notice: String?
        get() = if (syncFailed && entries.isNotEmpty() && !search.isShowingResults) {
            "Showing cached data — pull to refresh"
        } else {
            null
        }

    /** The error state with Retry: a failed sync with no rows to show. */
    val showsError: Boolean get() = syncFailed && entries.isEmpty() && !search.isShowingResults

    /** The row after [after] in what the list shows, for the reader's next article. */
    fun article(after: String): Article? = articles.article(after)

    // endregion
    // region Actions

    /**
     * Follows the store's rows in [window] until cancelled; the screen runs it while it is shown, and
     * restarts it when the window changes.
     */
    suspend fun observe(window: Window) {
        val rows = when (window) {
            is Window.Newest -> session.articles.observeReads(limit = window.count)
            is Window.AddedSince -> session.articles.observeReads(addedSince = window.date)
        }
        try {
            rows.collect {
                entries = it
                isObserved = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Observing Reads failed", e)
            isObserved = true
            syncFailed = true
        }
    }

    /** Syncs the first page unless the last sync is under [REFETCH_INTERVAL] old or a query is held. */
    suspend fun appear() {
        lastSyncedAt?.let { if (now() - it <= REFETCH_INTERVAL) return }
        if (search.searchQuery != null) return
        syncFirstPage()
    }

    /** Pull-to-refresh and Retry: reruns the search while a query is held, else syncs the first page. */
    suspend fun refresh() {
        if (search.searchQuery != null) search.refresh() else syncFirstPage()
    }

    /**
     * Syncs the next page, widening the window. What the last row appearing calls; does nothing while
     * searching, while a sync runs, before the first sync and after the last page.
     */
    suspend fun loadMore() {
        val cursor = cursor ?: return
        if (!canLoadMore || isSyncingMore) return
        val generation = generation
        isSyncingMore = true
        try {
            val next = session.sync.syncReads(after = cursor)
            if (generation == this.generation) synced(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == this.generation) failed(e)
        } finally {
            isSyncingMore = false
        }
    }

    /**
     * Archives through the outbox. The row leaves when the store row does; a search result is taken
     * out of the results. A refusal is `MainTabs`' to tell (`Outbox.rejections`).
     */
    suspend fun archive(article: Article) {
        try {
            session.mutations.archive(article.id)
            search.remove(article.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Archiving failed", e)
        }
    }

    // endregion

    private suspend fun syncFirstPage() {
        val generation = ++generation
        isSyncingFirstPage = true
        try {
            val next = session.sync.syncReads(after = null)
            if (generation != this.generation) return
            lastSyncedAt = now()
            synced(next)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == this.generation) failed(e)
        } finally {
            if (generation == this.generation) isSyncingFirstPage = false
        }
    }

    private fun synced(next: ReadsCursor?) {
        cursor = next
        window = Window.AddedSince(next?.last)
        syncFailed = false
    }

    private fun failed(error: Exception) {
        Log.e(TAG, "Syncing Reads failed", error)
        syncFailed = true
    }

    companion object {
        /** Stored rows shown before the first page has synced. */
        const val STORED_LIMIT = 100

        /** Minimum time between syncs triggered by the tab appearing. */
        val REFETCH_INTERVAL = 30.seconds

        private const val TAG = "reads"
    }
}
