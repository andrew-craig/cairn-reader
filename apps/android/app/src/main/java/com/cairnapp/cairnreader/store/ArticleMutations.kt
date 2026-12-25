package com.cairnapp.cairnreader.store

import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.ContentStatus
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The reader's and the lists' edits. Each is one transaction, the store change plus the outbox row,
 * then a request to drain (`Sync.requestDrain`) that the caller does not wait for. Nothing is sent
 * from here, so a throw means the database failed, never that the backend said no: a refusal comes
 * back later through [Outbox.rejections].
 */
class ArticleMutations(private val database: AppDatabase, private val requestDrain: () -> Unit) {
    suspend fun markCompleted(id: String, readAt: Instant) =
        apply(id, Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.COMPLETED)) {
            it.updateUserState(id, isRead = true, readAt = readAt)
        }

    /** Queues only: the store has no "reading" state. */
    suspend fun markReading(id: String) =
        apply(id, Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.READING)) {}

    suspend fun saveScrollPosition(id: String, fraction: Double) =
        apply(id, Outbox.Field.SCROLL_POSITION, UpdateUserContentRequest(scrollPosition = fraction)) {
            it.updateUserState(id, scrollPosition = fraction)
        }

    suspend fun setFavorite(id: String, isFavorite: Boolean) =
        apply(id, Outbox.Field.IS_FAVORITE, UpdateUserContentRequest(isFavorite = isFavorite)) {
            it.updateUserState(id, isFavorite = isFavorite)
        }

    suspend fun archive(id: String) =
        apply(id, Outbox.Field.STATUS, UpdateUserContentRequest(status = ContentStatus.ARCHIVED)) {
            it.remove(id)
        }

    /**
     * Stores a Feed item as a Reads item, added now as the server will stamp it (a body is kept only
     * if the item carries one), and queues the move.
     */
    suspend fun saveToReads(article: Article) =
        apply(article.id, Outbox.Field.LIST, UpdateUserContentRequest(list = ContentList.READS)) {
            it.upsert(listOf(article.copy(list = ContentList.READS, addedAt = Clock.System.now())))
        }

    private suspend fun apply(
        id: String, field: Outbox.Field, request: UpdateUserContentRequest, store: suspend (ArticleDao) -> Unit,
    ) {
        database.write { tables ->
            store(tables.articles())
            tables.outbox().enqueue(id, field, request)
        }
        requestDrain()
    }
}
