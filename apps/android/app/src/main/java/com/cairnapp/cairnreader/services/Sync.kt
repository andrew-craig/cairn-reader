package com.cairnapp.cairnreader.services

import android.util.Log
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.store.ArticleStore
import com.cairnapp.cairnreader.store.Outbox
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job

/**
 * Where the next Reads page starts: the server's cursor, and the `added_at` the page before it
 * ended on (the upper bound of the next page's delete window in [ArticleStore.syncPage]).
 */
data class ReadsCursor(val cursor: String, val last: Instant)

/**
 * The signed-in user's traffic around the store: the outbox drain, Reads page syncs and body
 * prefetch. Owned by `UserSession`.
 *
 * Operations run one at a time, in the order requested: they queue. That is what keeps a drain from
 * running between a page's fetch and its `syncPage`, where it could let the page (fetched before the
 * server had a just-drained Save to Reads) delete the saved article.
 */
class Sync(
    private val outbox: Outbox,
    private val articles: ArticleStore,
    private val read: ReadService,
    private val prefetch: ArticlePrefetch,
) {
    /** The parent of every operation: cancelling it cancels the queue. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Guards the fields below. */
    private val lock = Any()

    /** The last queued operation. */
    private var tail: Job? = null

    /** A drain queued but not started, which a new request joins. */
    private var queuedDrain: Job? = null

    /** A run queued or running, which a new run joins. */
    private var pendingRun: Job? = null

    // region Operations

    /** Queues a drain and returns at once. What `ArticleMutations` calls after each edit. */
    fun requestDrain() {
        queueDrain()
    }

    /** Queues a drain and waits for it. */
    suspend fun drain() = queueDrain().join()

    /**
     * Fetches one `list=reads` page and writes it with [ArticleStore.syncPage]; pass the cursor this
     * returned for the previous page, null for the first. A first-page sync drains before the fetch
     * and prefetches after the write. Returns the next page's cursor, null on the last page. Throws
     * the fetch's or the store's error, and [CancellationException] once stopped. Cancelling the
     * caller only ends its wait: the sync goes on.
     */
    suspend fun syncReads(after: ReadsCursor?): ReadsCursor? = synchronized(lock) {
        enqueue {
            if (after == null) outbox.drain()
            val next = syncPage(after)
            if (after == null) prefetchBodies()
            next
        }
    }.await()

    /**
     * Drains, then prefetches, each regardless of how the other went. Fired when the device comes
     * back online and when the app comes back to the foreground. Joins a run already queued or
     * running.
     */
    suspend fun run() = synchronized(lock) {
        pendingRun ?: enqueue {
            try {
                drainOutbox()
                prefetchBodies()
            } finally {
                synchronized(lock) { pendingRun = null }
            }
        }.also { pendingRun = it }
    }.join()

    /**
     * Cancels every queued and running operation and the outbox drain, and waits for them, so
     * nothing is sent or written afterwards. Later requests do nothing.
     */
    suspend fun stop() {
        scope.cancel()
        outbox.stop()
        scope.coroutineContext.job.join()
    }

    // endregion
    // region Queue

    private fun queueDrain(): Job = synchronized(lock) {
        queuedDrain ?: enqueue {
            synchronized(lock) { queuedDrain = null }
            drainOutbox()
        }.also { queuedDrain = it }
    }

    /**
     * Appends [operation], to start once every earlier operation has finished. Called with the lock
     * held; the result is already cancelled once stopped.
     */
    private fun <Value> enqueue(operation: suspend () -> Value): Deferred<Value> {
        val previous = tail
        return scope.async {
            previous?.join()
            operation()
        }.also { tail = it }
    }

    // endregion
    // region Steps

    /**
     * Drains; when the drain dropped a row, the store may hold an edit the server refused, so a
     * first-page sync follows at once to put the server's state back.
     */
    private suspend fun drainOutbox() {
        if (!outbox.drain()) return
        try {
            syncPage(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Syncing Reads after a dropped edit failed", e)
        }
    }

    private suspend fun syncPage(after: ReadsCursor?): ReadsCursor? {
        val page = read.listUserContents(ContentList.READS, limit = PAGE_SIZE, cursor = after?.cursor)
        val items = page.data.map(::Article)
        articles.syncPage(items, olderThan = after?.last, hasMore = page.pagination.hasMore)
        if (!page.pagination.hasMore) return null
        return ReadsCursor(cursor = page.pagination.cursor ?: return null, last = items.minOfOrNull { it.addedAt } ?: return null)
    }

    private suspend fun prefetchBodies() {
        try {
            prefetch.run()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Prefetching bodies failed", e)
        }
    }

    // endregion

    companion object {
        /** Reads page size, as in the React Native app. */
        const val PAGE_SIZE = 20

        private const val TAG = "sync"
    }
}
