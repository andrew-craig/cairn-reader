package com.cairnapp.cairnreader.store

import android.util.Log
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import com.cairnapp.cairnreader.models.ContentStatus
import com.cairnapp.cairnreader.models.HttpError
import com.cairnapp.cairnreader.models.NetworkError
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.services.HTTPClient
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job

/**
 * The queue of edits not yet sent to the backend, and the only thing that sends them.
 * [ArticleMutations] writes a row in the same transaction as the store change; [drain] replays the
 * rows. Rows are keyed on `(article_id, field)`, so a repeated edit replaces the payload and keeps
 * the row's place in the queue. Payloads are [UpdateUserContentRequest] fragments in the server's
 * field names, replayed as they are.
 */
class Outbox(private val database: AppDatabase, private val read: ReadService) {
    /** The server's PATCH field names; an archive is a `status` row, a Save to Reads a `list` row. */
    enum class Field(val rawValue: String) {
        STATUS("status"),
        IS_FAVORITE("is_favorite"),
        SCROLL_POSITION("scroll_position"),
        LIST("list"),
    }

    /**
     * An archive or a Save to Reads the server definitively refused. The row is gone and the next
     * Reads sync restores the server's state; the signed-in root tells the user.
     */
    data class Rejection(val articleID: String, val field: Field)

    private val rejectionChannel = Channel<Rejection>(Channel.UNLIMITED)
    private val favoriteChannel = Channel<Unit>(Channel.CONFLATED)

    /** Dropped archives and saves. One consumer. */
    val rejections: Flow<Rejection> = rejectionChannel.receiveAsFlow()

    /**
     * A favourite edit the server accepted, so a server count of favourites (the You tab's
     * Bookmarks) may have changed. Keeps only the newest unread signal. One consumer.
     */
    val favoriteChanges: Flow<Unit> = favoriteChannel.receiveAsFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Guards the fields below. */
    private val lock = Any()
    private var running: Deferred<Boolean>? = null
    private var rerun = false

    // region Draining

    /**
     * Drains and returns when the queue is empty or a row cannot be sent; true when a row was
     * dropped, so the store may hold an edit the server refused. Joins a drain already running,
     * which then runs again so edits made before this call are included. Does nothing once stopped.
     * Drains are requested through `Sync`.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun drain(): Boolean {
        val task = start()
        task.join()
        return !task.isCancelled && task.getCompleted()
    }

    /** Cancels the drain, waits for it, and ends [rejections] and [favoriteChanges]. */
    suspend fun stop() {
        scope.cancel()
        scope.coroutineContext.job.join()
        rejectionChannel.close()
        favoriteChannel.close()
    }

    /** One drain at a time: a request made while one runs sets [rerun]. */
    private fun start(): Deferred<Boolean> = synchronized(lock) {
        running?.also { rerun = true } ?: scope.async { run() }.also { running = it }
    }

    private suspend fun run(): Boolean {
        var dropped = false
        do {
            if (pass()) dropped = true
        } while (runsAgain())
        return dropped
    }

    private fun runsAgain(): Boolean = synchronized(lock) {
        if (!rerun) running = null
        rerun.also { rerun = false }
    }

    /**
     * Replays the rows in `created_at` order (rowid breaks ties), stopping at the first that cannot
     * succeed so a later row never reaches the server ahead of an earlier one. No backoff and no
     * drop-after-N: the next request tries again. True when a row was dropped.
     */
    private suspend fun pass(): Boolean {
        var dropped = false
        try {
            for (row in database.tables().outbox().list()) {
                when (send(row)) {
                    Outcome.SENT -> {}
                    Outcome.DROPPED -> dropped = true
                    Outcome.HALTED -> return dropped
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Draining the outbox failed", e)
        }
        return dropped
    }

    private enum class Outcome {
        /** Sent; the drain continues. */
        SENT,

        /** The server definitively refused it; the drain continues. */
        DROPPED,

        /** It cannot succeed now; the drain stops. */
        HALTED,
    }

    /**
     * Sends one row. A refused `list` row also deletes the article, undoing the optimistic Save to
     * Reads; an accepted `is_favorite` row is announced on [favoriteChanges].
     */
    private suspend fun send(row: OutboxEntity): Outcome {
        val request = HTTPClient.json.decodeFromString(UpdateUserContentRequest.serializer(), row.payload)
        try {
            read.updateUserContent(row.articleID, request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is HttpError || isRetryable(e)) {
                Log.i(TAG, "Outbox halted at ${row.field.rawValue} edit of ${row.articleID}: $e")
                return Outcome.HALTED
            }
            Log.e(TAG, "Dropping ${row.field.rawValue} edit of ${row.articleID}: ${e.status}")
            remove(row, deletingArticle = row.field == Field.LIST)
            if (row.field == Field.LIST || request.status == ContentStatus.ARCHIVED) {
                rejectionChannel.trySend(Rejection(row.articleID, row.field))
            }
            return Outcome.DROPPED
        }
        if (row.field == Field.IS_FAVORITE) favoriteChannel.trySend(Unit)
        remove(row, deletingArticle = false)
        return Outcome.SENT
    }

    /**
     * Deletes the row only if it still holds the payload that was sent: an edit made during the
     * request replaced it and goes out on the next pass.
     */
    private suspend fun remove(row: OutboxEntity, deletingArticle: Boolean) = database.write { tables ->
        tables.outbox().delete(row.articleID, row.field, row.payload)
        if (deletingArticle) tables.articles().remove(row.articleID)
    }

    // endregion

    companion object {
        private const val TAG = "outbox"

        /**
         * True for a transient failure: the server could not be reached, 401 or 5xx. Anything else
         * from the server is a definitive refusal; an error that is neither is not recognised.
         */
        fun isRetryable(error: Throwable): Boolean = when (error) {
            is NetworkError -> true
            is HttpError -> error.status == 401 || error.status >= 500
            else -> false
        }
    }
}

/** The `outbox` table. Keeps the implicit rowid, so a drain can break `created_at` ties. */
@Entity(tableName = "outbox", primaryKeys = ["article_id", "field"])
data class OutboxEntity(
    @ColumnInfo("article_id") val articleID: String,
    val field: Outbox.Field,
    val payload: String,
    /** Milliseconds since 1970. */
    @ColumnInfo("created_at") val createdAt: Long,
)

@Dao
abstract class OutboxDao {
    /**
     * Queues [request] for the article inside the caller's transaction. A row for the same
     * `(article, field)` keeps its `created_at`, so it keeps its place in the queue.
     */
    suspend fun enqueue(articleID: String, field: Outbox.Field, request: UpdateUserContentRequest) =
        upsert(articleID, field, HTTPClient.encode(request), System.currentTimeMillis())

    @Query(
        """
        INSERT INTO outbox (article_id, field, payload, created_at)
        VALUES (:articleID, :field, :payload, :createdAt)
        ON CONFLICT(article_id, field) DO UPDATE SET payload = excluded.payload
        """,
    )
    abstract suspend fun upsert(articleID: String, field: Outbox.Field, payload: String, createdAt: Long)

    @Query("SELECT * FROM outbox ORDER BY created_at, rowid")
    abstract suspend fun list(): List<OutboxEntity>

    @Query("DELETE FROM outbox WHERE article_id = :articleID AND field = :field AND payload = :payload")
    abstract suspend fun delete(articleID: String, field: Outbox.Field, payload: String)
}
