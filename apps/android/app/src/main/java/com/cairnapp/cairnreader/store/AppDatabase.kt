package com.cairnapp.cairnreader.store

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The signed-in user's on-device database, shared by [ArticleStore] and the outbox: one file, so the
 * two tables can reference each other (the outbox guards in [ArticleDao.upsert]) without either
 * reaching into the other's internals. Owned by a `UserSession`, which erases it at sign-out.
 *
 * Opened on first use, once. The database is a cache plus the outbox, so a file that cannot be
 * opened or migrated is deleted and recreated; if that fails too, every later call throws the error
 * for the rest of the session.
 */
class AppDatabase private constructor(
    /** The file, null when in memory. */
    private val file: File?,
    private val build: () -> RoomDatabase.Builder<Tables>,
) {
    constructor(context: Context, file: File) : this(
        file, { Room.databaseBuilder(context, Tables::class.java, file.absolutePath) },
    )

    class ClosedException : Exception("The database is closed")

    private val mutex = Mutex()
    private var opened: Result<Tables>? = null

    /** The open, migrated database. */
    suspend fun tables(): Tables = mutex.withLock {
        // Not cancellable: a database opened for a caller that has gone would never be closed.
        opened ?: withContext(NonCancellable + Dispatchers.IO) { openRecreatingOnFailure() }.also { opened = it }
    }.getOrThrow()

    /** Runs [block] in one transaction: all of its writes happen, or none. */
    suspend fun <Value> write(block: suspend (Tables) -> Value): Value {
        val tables = tables()
        return tables.useWriterConnection { it.immediateTransaction { block(tables) } }
    }

    /** Closes the database and deletes its files. Every later call throws. */
    suspend fun erase() = mutex.withLock {
        val tables = opened?.getOrNull()
        opened = Result.failure(ClosedException())
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                tables?.close()
            } finally {
                deleteFiles()
            }
        }
    }

    // region Opening

    private suspend fun openRecreatingOnFailure(): Result<Tables> = try {
        Result.success(open())
    } catch (e: Exception) {
        Log.e(TAG, "Opening the database failed, recreating it", e)
        deleteFiles()
        try {
            Result.success(open())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * SQLite comes with the app: the system's is too old for the upsert below Android 11, and its
     * cursors cannot read a row over 2 MB, which an article with inlined images can be.
     */
    private suspend fun open(): Tables {
        val tables = build()
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
        try {
            // Room opens the file on the first query, not in `build()`.
            tables.useReaderConnection { }
        } catch (e: Exception) {
            tables.close()
            throw e
        }
        return tables
    }

    private fun deleteFiles() {
        // Write-ahead logging keeps two files next to the database.
        for (suffix in listOf("", "-wal", "-shm")) {
            file?.let { File(it.path + suffix).delete() }
        }
    }

    // endregion

    companion object {
        private const val TAG = "store"

        /**
         * The database file for a user. One file per user, so a file left behind by a sign-out that
         * did not finish is never read for another account.
         */
        fun file(context: Context, userID: String): File = context.getDatabasePath("store-$userID.sqlite")

        /** A private in-memory database, for tests. */
        fun inMemory(context: Context) =
            AppDatabase(null) { Room.inMemoryDatabaseBuilder(context, Tables::class.java) }
    }
}

/**
 * The Room database behind [AppDatabase]: the two tables. Version 1's schema is in `app/schemas`.
 *
 * Not nested in [AppDatabase]: Room finds the generated class by this one's name, which R8 breaks for
 * a nested class, so the release build could not open the database.
 */
@Database(entities = [ArticleEntity::class, OutboxEntity::class], version = 1)
@TypeConverters(Converters::class)
abstract class Tables : RoomDatabase() {
    abstract fun articles(): ArticleDao
    abstract fun outbox(): OutboxDao
}

class Converters {
    /** Dates are microseconds since 1970, the server's precision, so a date compares equal once stored. */
    @TypeConverter
    fun microseconds(date: Instant?): Long? = date?.let { it.epochSeconds * 1_000_000 + it.nanosecondsOfSecond / 1000 }

    @TypeConverter
    fun date(microseconds: Long?): Instant? = microseconds?.let {
        Instant.fromEpochSeconds(it.floorDiv(1_000_000L), it.mod(1_000_000L) * 1000)
    }

    @TypeConverter
    fun name(field: Outbox.Field): String = field.rawValue

    @TypeConverter
    fun field(name: String): Outbox.Field = Outbox.Field.entries.first { it.rawValue == name }
}
