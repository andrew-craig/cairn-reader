package com.cairnapp.cairnreader.support

import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.services.Sync
import com.cairnapp.cairnreader.store.Outbox

/** A signed-in user's session (store, outbox, mutations, `Sync`) against a fake server. */
class SyncHarness(val server: StubServer, online: Boolean = true) {
    val session = UserSession(
        AuthFixtures.user, makeAuth(server), isOnline = { online }, inMemoryDatabase(), temporaryCache(),
    )
    val sync: Sync get() = session.sync

    /**
     * Each request as "METHOD last-path-component", e.g. "GET user-1" for a list page, "GET a1" for
     * a detail, "PATCH a1".
     */
    val requests: List<String> get() = server.requests.map { "${it.method} ${it.url.pathSegments.last()}" }

    suspend fun enqueue(articleID: String, field: Outbox.Field, request: UpdateUserContentRequest) =
        session.database.write { it.outbox().enqueue(articleID, field, request) }

    suspend fun outboxCount(): Int = session.database.tables().outbox().list().size
}

object SyncFixtures {
    /**
     * A list page of [ids] (Reads unless [list] says otherwise), newest first, one second apart,
     * starting [skip] seconds below the newest time (pass the earlier pages' row count for a later
     * page).
     */
    fun readsPage(
        ids: List<String>, hasMore: Boolean = false, cursor: String? = null, isFavorite: Boolean = false,
        skip: Int = 0, list: ContentList = ContentList.READS,
    ): String {
        val items = ids.mapIndexed { index, id ->
            userContent(id, "2025-01-15T10:00:%02dZ".format(59 - skip - index), isFavorite, list = list)
        }
        return """
            { "data": [${items.joinToString(",")}],
              "pagination": { "cursor": ${cursor?.let { "\"$it\"" }}, "has_more": $hasMore, "limit": 20 } }
        """
    }

    /** The detail of [id], with a body. */
    fun detail(id: String): String = """{ "data": ${userContent(id, "2025-01-15T10:00:00Z", body = body(id))} }"""

    /** The body `detail(id)` carries. */
    fun body(id: String) = "<p>Body $id</p>"

    val ok = StubServer.json(200, detail("any"))

    private fun userContent(
        id: String, addedAt: String, isFavorite: Boolean = false, body: String? = null,
        list: ContentList = ContentList.READS,
    ) = """
        {
          "id": "uc-$id", "user_id": "user-1", "content_id": "$id", "status": "unread", "list": "${list.rawValue}",
          "is_favorite": $isFavorite, "added_at": "$addedAt", "updated_at": "$addedAt",
          "content": {
            "id": "$id", "content_hash": "hash-$id", "original_url": "https://example.com/$id",
            "title": "$id", "source_type": "rss", ${body?.let { "\"cleaned_html\": \"$it\"," } ?: ""}
            "created_at": "$addedAt", "updated_at": "$addedAt"
          }
        }
    """
}
