package com.cairnapp.cairnreader.store

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.cairnapp.cairnreader.models.Article
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * The last Feed page, shown with a stale banner when a refresh fails. Feed is online-only, so this
 * is a snapshot file, not the store: Feed items reach the store and the outbox only through Save to
 * Reads. One JSON file per user in the app's cache directory, owned by `UserSession` and erased at
 * sign-out.
 */
class FeedCache(file: File) {
    private val file = AtomicFile(file)

    /**
     * One operation at a time, in the order asked: an `AtomicFile` does no locking of its own, and
     * opening it to read deletes what a write in progress has written.
     */
    private val access = Mutex()

    /** Throws an [IOException] when the file cannot be written. */
    suspend fun save(articles: List<Article>) = access.withLock {
        withContext(Dispatchers.IO) {
            val data = Json.encodeToString(articles).toByteArray()
            val output = file.startWrite()
            try {
                output.write(data)
                file.finishWrite(output)
            } catch (e: IOException) {
                file.failWrite(output)
                throw e
            }
        }
    }

    /** The saved page; empty when nothing is saved or the file cannot be read. */
    suspend fun load(): List<Article> = access.withLock {
        withContext(Dispatchers.IO) {
            try {
                Json.decodeFromString<List<Article>>(file.readFully().decodeToString())
            } catch (_: FileNotFoundException) {
                emptyList()
            } catch (e: IOException) {
                Log.e(TAG, "Loading the cached Feed failed", e)
                emptyList()
            } catch (_: IllegalArgumentException) {
                // Without the exception: its message can quote the content.
                Log.e(TAG, "Decoding the cached Feed failed")
                emptyList()
            }
        }
    }

    suspend fun clear() = access.withLock {
        withContext(Dispatchers.IO) { file.delete() }
    }

    companion object {
        private const val TAG = "store"

        fun file(context: Context, userID: String): File = File(context.cacheDir, "feed-$userID.json")
    }
}
