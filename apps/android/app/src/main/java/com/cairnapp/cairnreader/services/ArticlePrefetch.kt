package com.cairnapp.cairnreader.services

import android.util.Log
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.store.ArticleStore
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Downloads bodies (cleaned HTML) for the newest unread Reads articles that lack one, so they open
 * offline. Run by [Sync], never by a screen; Feed items are never prefetched.
 */
class ArticlePrefetch(
    private val articles: ArticleStore,
    private val isOnline: suspend () -> Boolean,
    private val fetchBody: suspend (id: String) -> Body?,
) {
    /** An article's body and the `content_hash` it was fetched at. */
    data class Body(val body: String, val contentHash: String?)

    /** Fetches bodies through [read]'s content detail. */
    constructor(articles: ArticleStore, read: ReadService, isOnline: suspend () -> Boolean) : this(
        articles, isOnline,
        fetchBody = { id ->
            val detail = Article(read.getContentById(id))
            detail.content?.let { Body(it, detail.contentHash) }
        },
    )

    /**
     * Does nothing offline. Fetches the candidates' bodies newest first; the first [NetworkError]
     * (the connection went away) ends the batch, any other failure skips that article. Bodies
     * outside the cap are evicted however the batch ended. Throws only for a store failure.
     */
    suspend fun run() {
        if (!isOnline()) return
        fetchBodies(articles.listPrefetchCandidates(LIMIT).map { it.id })
        articles.evictBodiesOutsideCap(LIMIT)
    }

    /**
     * Keeps [CONCURRENCY] fetches in flight. Once one finds the connection gone no further one
     * starts; those already in flight finish.
     */
    private suspend fun fetchBodies(ids: List<String>) = coroutineScope {
        val remaining = ConcurrentLinkedQueue(ids)
        repeat(CONCURRENCY) {
            val first = remaining.poll() ?: return@coroutineScope
            launch {
                generateSequence(first) { remaining.poll() }.forEach { id ->
                    if (connectionLostPrefetching(id)) remaining.clear()
                }
            }
        }
    }

    /** Fetches and stores one body. True when the connection is gone, which ends the batch. */
    private suspend fun connectionLostPrefetching(id: String): Boolean {
        try {
            fetchBody(id)?.let { articles.saveBody(id, it.body, it.contentHash) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: NetworkError) {
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Prefetching the body of $id failed", e)
        }
        return false
    }

    companion object {
        /** Cap on both the selection and the bodies kept: the 100 most recently added articles. */
        const val LIMIT = 100

        /** Requests in flight at once. */
        const val CONCURRENCY = 3

        private const val TAG = "prefetch"
    }
}
