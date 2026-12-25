package com.cairnapp.cairnreader.app

import android.util.Log
import com.cairnapp.cairnreader.models.User
import com.cairnapp.cairnreader.services.ArticlePrefetch
import com.cairnapp.cairnreader.services.AuthService
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.services.Sync
import com.cairnapp.cairnreader.store.AppDatabase
import com.cairnapp.cairnreader.store.ArticleMutations
import com.cairnapp.cairnreader.store.ArticleStore
import com.cairnapp.cairnreader.store.FeedCache
import com.cairnapp.cairnreader.store.Outbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Everything that belongs to one signed-in user: the database, the article store, the outbox and
 * mutations on them, a [ReadService] bound to the user, [Sync], the Feed cache, and the work started
 * on them. [SessionModel] creates one at sign-in and closes it at sign-out, which erases the user's
 * on-device data.
 *
 * [isOnline] is the app's `Connectivity`; prefetch skips its run offline.
 */
class UserSession(
    val user: User,
    auth: AuthService,
    isOnline: suspend () -> Boolean,
    val database: AppDatabase,
    val feedCache: FeedCache,
) {
    val articles = ArticleStore(database)
    val read = ReadService(auth, user.id)
    val outbox = Outbox(database, read)
    val sync = Sync(outbox, articles, read, ArticlePrefetch(articles, read, isOnline))
    val mutations = ArticleMutations(database) { sync.requestDrain() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Runs [operation] as work of this session, cancelled and awaited by [close]. Does nothing once
     * the session is closed.
     */
    fun start(operation: suspend () -> Unit) {
        scope.launch { operation() }
    }

    /**
     * Cancels the session's work and [Sync] (with the outbox drain), waits for them, then erases the
     * Feed cache and the database.
     */
    suspend fun close() {
        scope.cancel()
        sync.stop()
        scope.coroutineContext.job.join()
        feedCache.clear()
        try {
            database.erase()
        } catch (e: Exception) {
            Log.e("session", "Closing the database at sign-out failed", e)
        }
    }
}
