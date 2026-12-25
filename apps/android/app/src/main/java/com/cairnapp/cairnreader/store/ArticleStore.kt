package com.cairnapp.cairnreader.store

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** One stored Reads article as the Reads list shows it. */
data class ReadsEntry(
    val article: Article,
    /** A Save to Reads is queued (an outbox `list` row) and the server has not confirmed it yet. */
    val pendingSave: Boolean,
) {
    val id: String get() = article.id
}

/**
 * The on-device store of Reads articles: metadata, user state, and an opportunistically cached body
 * diffed by `content_hash`. The source of truth for the Reads list: network pages are written in
 * with [syncPage], and screens follow the store through its observations.
 *
 * Every method throws a store failure, the observations when collected: a broken database breaks
 * Reads (there is no network-only fallback list).
 */
class ArticleStore(private val database: AppDatabase) {
    // region Writes

    /** Upserts articles from the server. Never deletes existing rows. */
    suspend fun upsertMany(articles: List<Article>) {
        if (articles.isEmpty()) return
        database.write { it.articles().upsert(articles) }
    }

    /**
     * Writes one Reads page from the server, newest first, in one transaction: upserts it, then
     * deletes the stored rows strictly inside the page's `added_at` window that the page did not
     * return (archived or moved elsewhere) and that have no outbox row.
     *
     * The window runs from [olderThan] (the previous page's last `added_at`; null for the first
     * page) down to this page's last `added_at` (unbounded when [hasMore] is false). Rows on a
     * boundary are kept: a row with the same `added_at` as a page's last may be on the neighbouring
     * page.
     */
    suspend fun syncPage(articles: List<Article>, olderThan: Instant?, hasMore: Boolean) {
        val pageLast = articles.minOfOrNull { it.addedAt }
        // A page with more to come but no rows has no lower bound: delete nothing.
        val deletes = !(hasMore && pageLast == null)
        database.write { tables ->
            tables.articles().upsert(articles)
            if (deletes) {
                tables.articles().deleteMissing(
                    upper = olderThan, lower = if (hasMore) pageLast else null, ids = articles.map { it.id },
                )
            }
        }
    }

    /**
     * Caches a freshly fetched body (cleaned HTML) with the `content_hash` it was fetched at, so a
     * later page sync carrying that hash keeps it. Null clears the stored hash: a body is never kept
     * next to a hash it was not fetched at.
     */
    suspend fun saveBody(id: String, body: String, contentHash: String?) =
        database.tables().articles().saveBody(id, body, contentHash)

    /**
     * Drops cached bodies for rows outside the [limit] most recently added, so the store never keeps
     * more bodies than the prefetch cap.
     */
    suspend fun evictBodiesOutsideCap(limit: Int) = database.tables().articles().evictBodiesOutsideCap(limit)

    /**
     * Sets the given user-state fields; null leaves a field unchanged. Does nothing for an unknown
     * id.
     */
    suspend fun updateUserState(
        id: String, isRead: Boolean? = null, isFavorite: Boolean? = null, scrollPosition: Double? = null,
        readAt: Instant? = null,
    ) = database.tables().articles().updateUserState(id, isRead, isFavorite, scrollPosition, readAt)

    /** Removes one article, e.g. on archive. */
    suspend fun remove(id: String) = database.tables().articles().remove(id)

    // endregion
    // region Reads

    /**
     * Unread articles with no cached body, newest first, for prefetch. [upsertMany] already clears a
     * body whose `content_hash` changed, so this is the full selection.
     */
    suspend fun listPrefetchCandidates(limit: Int): List<Article> =
        database.tables().articles().listPrefetchCandidates(limit).map { it.article() }

    /** The stored favourites, newest first, which Bookmarks shows before its first page lands. */
    suspend fun listFavorites(): List<Article> = database.tables().articles().listFavorites().map { it.article() }

    /** The stored article, or null when it is not stored. */
    suspend fun getById(id: String): Article? = database.tables().articles().getById(id)?.article()

    // endregion
    // region Observations

    /**
     * The stored articles added at or after [addedSince], newest first, at most [limit] of them
     * (null: no bound), each with its pending-save flag; emits again after every change to
     * `articles` or `outbox`.
     */
    fun observeReads(limit: Int? = null, addedSince: Instant? = null): Flow<List<ReadsEntry>> =
        observe { it.observeReads(limit, addedSince) }
            .map { rows -> rows.map { ReadsEntry(it.article.article(), it.pendingSave) } }

    /** One stored article, for the reader; null while it is not stored. */
    fun observeArticle(id: String): Flow<Article?> = observe { it.observeArticle(id) }.map { it?.article() }

    /** The ids of every stored article: the Feed leaves out items already in Reads. */
    fun observeStoredIDs(): Flow<Set<String>> = observe { it.observeStoredIDs() }.map { it.toSet() }

    private fun <Row> observe(query: (ArticleDao) -> Flow<Row>): Flow<Row> =
        flow { emitAll(query(database.tables().articles())) }

    // endregion
}

/**
 * The `articles` table. `scroll_position` is the fraction scrolled (0–1), the same value the server
 * stores under that name.
 */
@Entity(tableName = "articles")
data class ArticleEntity(
    @PrimaryKey val id: String,
    val url: String,
    val title: String,
    val description: String?,
    @ColumnInfo("image_url") val imageUrl: String?,
    val author: String?,
    @ColumnInfo("published_date") val publishedDate: Instant?,
    @ColumnInfo("reading_time") val readingTime: Int?,
    @ColumnInfo("is_read") val isRead: Boolean,
    @ColumnInfo("is_favorite") val isFavorite: Boolean,
    @ColumnInfo("added_at") val addedAt: Instant,
    @ColumnInfo("read_at") val readAt: Instant?,
    @ColumnInfo("scroll_position") val scrollPosition: Double?,
    val body: String?,
    @ColumnInfo("content_hash") val contentHash: String?,
) {
    fun article() = Article(
        id = id, url = url, title = title, description = description, content = body, contentHash = contentHash,
        imageUrl = imageUrl, author = author, publishedDate = publishedDate, readingTime = readingTime,
        isRead = isRead, isFavorite = isFavorite,
        list = ContentList.READS, // the store only ever holds Reads
        addedAt = addedAt, readAt = readAt, scrollPosition = scrollPosition,
    )
}

/** What [ArticleDao.observeReads] selects. */
data class ReadsRow(@Embedded val article: ArticleEntity, @ColumnInfo("pending_save") val pendingSave: Boolean)

/** The store's SQL. `ArticleMutations` and the outbox join these writes in their own transactions. */
@Dao
abstract class ArticleDao {
    /** Call it in a transaction ([AppDatabase.write]). */
    suspend fun upsert(articles: List<Article>) = articles.forEach {
        upsert(
            id = it.id, url = it.url, title = it.title, description = it.description, imageUrl = it.imageUrl,
            author = it.author, publishedDate = it.publishedDate, readingTime = it.readingTime, isRead = it.isRead,
            isFavorite = it.isFavorite, addedAt = it.addedAt, readAt = it.readAt, scrollPosition = it.scrollPosition,
            body = it.content, contentHash = it.contentHash,
        )
    }

    // A list page upserts its rows; existing rows are updated (`syncPage` deletes separately). The
    // same statement as the iOS store's, with its three guards:
    // - A queued archive (a `status` outbox row with `{"status":"archived"}`) skips the row
    //   entirely: the WHERE on the SELECT yields no row, so ON CONFLICT never fires. Otherwise the
    //   server still listing the article would resurrect it before the queued PATCH lands.
    // - Any other outbox row for the article freezes the user-state columns (is_read, is_favorite,
    //   read_at, scroll_position) at their stored value: those are what a queued write is waiting to
    //   change, and the server has not seen the new value yet. Keyed on article_id alone, not per
    //   field: simpler, and the over-freezing clears once the outbox drains.
    // - `body` survives a refresh whose `content_hash` is absent or unchanged (list pages never carry
    //   a body), and is dropped when the hash differs: a stale body must not be served offline.
    //   `content_hash` keeps the stored value when the incoming row has none.
    @Query(
        """
        INSERT INTO articles (
          id, url, title, description, image_url, author, published_date,
          reading_time, is_read, is_favorite, added_at, read_at,
          scroll_position, body, content_hash
        )
        SELECT
          :id, :url, :title, :description, :imageUrl, :author, :publishedDate,
          :readingTime, :isRead, :isFavorite, :addedAt, :readAt,
          :scrollPosition, :body, :contentHash
        WHERE NOT EXISTS (
          SELECT 1 FROM outbox
          WHERE article_id = :id AND field = 'status' AND json_extract(payload, '$.status') = 'archived'
        )
        ON CONFLICT(id) DO UPDATE SET
          url = excluded.url,
          title = excluded.title,
          description = excluded.description,
          image_url = excluded.image_url,
          author = excluded.author,
          published_date = excluded.published_date,
          reading_time = excluded.reading_time,
          is_read = CASE
            WHEN EXISTS (SELECT 1 FROM outbox WHERE article_id = articles.id) THEN articles.is_read
            ELSE excluded.is_read
          END,
          is_favorite = CASE
            WHEN EXISTS (SELECT 1 FROM outbox WHERE article_id = articles.id) THEN articles.is_favorite
            ELSE excluded.is_favorite
          END,
          added_at = excluded.added_at,
          read_at = CASE
            WHEN EXISTS (SELECT 1 FROM outbox WHERE article_id = articles.id) THEN articles.read_at
            ELSE excluded.read_at
          END,
          scroll_position = CASE
            WHEN EXISTS (SELECT 1 FROM outbox WHERE article_id = articles.id) THEN articles.scroll_position
            ELSE excluded.scroll_position
          END,
          content_hash = COALESCE(excluded.content_hash, articles.content_hash),
          body = CASE
            WHEN excluded.content_hash IS NULL THEN COALESCE(excluded.body, articles.body)
            WHEN excluded.content_hash = articles.content_hash THEN COALESCE(excluded.body, articles.body)
            ELSE NULL
          END
        """,
    )
    protected abstract suspend fun upsert(
        id: String, url: String, title: String, description: String?, imageUrl: String?, author: String?,
        publishedDate: Instant?, readingTime: Int?, isRead: Boolean, isFavorite: Boolean, addedAt: Instant,
        readAt: Instant?, scrollPosition: Double?, body: String?, contentHash: String?,
    )

    @Query(
        """
        DELETE FROM articles
        WHERE (:upper IS NULL OR added_at < :upper)
          AND (:lower IS NULL OR added_at > :lower)
          AND id NOT IN (:ids)
          AND NOT EXISTS (SELECT 1 FROM outbox WHERE article_id = articles.id)
        """,
    )
    abstract suspend fun deleteMissing(upper: Instant?, lower: Instant?, ids: List<String>)

    @Query("UPDATE articles SET body = :body, content_hash = :contentHash WHERE id = :id")
    abstract suspend fun saveBody(id: String, body: String, contentHash: String?)

    @Query(
        """
        UPDATE articles SET body = NULL WHERE id NOT IN (
          SELECT id FROM articles ORDER BY added_at DESC LIMIT :limit
        )
        """,
    )
    abstract suspend fun evictBodiesOutsideCap(limit: Int)

    @Query(
        """
        UPDATE articles SET
          is_read = COALESCE(:isRead, is_read),
          is_favorite = COALESCE(:isFavorite, is_favorite),
          scroll_position = COALESCE(:scrollPosition, scroll_position),
          read_at = COALESCE(:readAt, read_at)
        WHERE id = :id
        """,
    )
    abstract suspend fun updateUserState(
        id: String, isRead: Boolean? = null, isFavorite: Boolean? = null, scrollPosition: Double? = null,
        readAt: Instant? = null,
    )

    @Query("DELETE FROM articles WHERE id = :id")
    abstract suspend fun remove(id: String)

    @Query("SELECT * FROM articles WHERE is_read = 0 AND body IS NULL ORDER BY added_at DESC LIMIT :limit")
    abstract suspend fun listPrefetchCandidates(limit: Int): List<ArticleEntity>

    @Query("SELECT * FROM articles WHERE is_favorite = 1 ORDER BY added_at DESC")
    abstract suspend fun listFavorites(): List<ArticleEntity>

    @Query("SELECT * FROM articles WHERE id = :id")
    abstract suspend fun getById(id: String): ArticleEntity?

    @Query(
        """
        SELECT articles.*, EXISTS (
          SELECT 1 FROM outbox WHERE outbox.article_id = articles.id AND outbox.field = 'list'
        ) AS pending_save
        FROM articles
        WHERE (:since IS NULL OR added_at >= :since)
        ORDER BY added_at DESC LIMIT COALESCE(:limit, -1)
        """,
    )
    abstract fun observeReads(limit: Int?, since: Instant?): Flow<List<ReadsRow>>

    @Query("SELECT * FROM articles WHERE id = :id")
    abstract fun observeArticle(id: String): Flow<ArticleEntity?>

    @Query("SELECT id FROM articles")
    abstract fun observeStoredIDs(): Flow<List<String>>
}
