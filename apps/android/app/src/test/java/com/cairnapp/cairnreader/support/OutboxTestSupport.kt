package com.cairnapp.cairnreader.support

import com.cairnapp.cairnreader.models.UpdateUserContentRequest
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.services.StoredSession
import com.cairnapp.cairnreader.store.ArticleMutations
import com.cairnapp.cairnreader.store.ArticleStore
import com.cairnapp.cairnreader.store.Outbox
import com.cairnapp.cairnreader.store.OutboxEntity
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.JsonObject

/**
 * A user's database, outbox and mutations against a fake server. Mutations only count their drain
 * requests (`Sync` is not here), so a test drains when it chooses.
 */
class OutboxHarness(val server: StubServer, session: StoredSession? = AuthFixtures.valid) {
    /** A server that answers every request with [reply]. */
    constructor(reply: StubServer.Reply, session: StoredSession? = AuthFixtures.valid) :
        this(StubServer { reply }, session)

    val database = inMemoryDatabase()
    val store = ArticleStore(database)
    val outbox =
        Outbox(database, ReadService(makeAuth(server, InMemorySessionStorage(session)), AuthFixtures.user.id))
    val drainRequests = AtomicInteger()
    val mutations = ArticleMutations(database) { drainRequests.incrementAndGet() }

    suspend fun rows(): List<OutboxEntity> = database.tables().outbox().list()

    /** Inserts a row with a chosen `created_at` (`enqueue` always uses the clock). */
    suspend fun seed(articleID: String, field: Outbox.Field, payload: String, createdAt: Long) =
        database.write { it.outbox().upsert(articleID, field, payload, createdAt) }

    suspend fun enqueue(articleID: String, field: Outbox.Field, request: UpdateUserContentRequest) =
        database.write { it.outbox().enqueue(articleID, field, request) }

    /** The PATCHes the server received, as (article ID, body). */
    val patches: List<Pair<String, JsonObject>>
        get() = server.requests.filter { it.method == "PATCH" }.map { it.url.pathSegments.last() to it.jsonBody }

    /** The rejections announced so far; stops the outbox, which ends the flow. */
    suspend fun finishedRejections(): List<Outbox.Rejection> {
        outbox.stop()
        return outbox.rejections.toList()
    }

    companion object {
        val ok = StubServer.json(200, """{ "data": ${Fixtures.userContent()} }""")
        val unreachable = StubServer.offline
    }
}
