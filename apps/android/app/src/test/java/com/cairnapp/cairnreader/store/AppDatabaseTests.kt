package com.cairnapp.cairnreader.store

import androidx.room.useReaderConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.support.assertThrows
import com.cairnapp.cairnreader.support.context
import com.cairnapp.cairnreader.support.storedArticle
import com.cairnapp.cairnreader.support.temporaryFile
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseTests {
    private val file = temporaryFile("store.sqlite")
    private val database = AppDatabase(context, file)
    private val store = ArticleStore(database)

    @Test
    fun opensAFileDatabaseInWALMode() = runTest {
        store.upsertMany(listOf(storedArticle("a1")))

        val mode = database.tables().useReaderConnection { connection ->
            connection.usePrepared("PRAGMA journal_mode") { it.step(); it.getText(0) }
        }
        assertEquals("wal", mode)
        assertTrue(file.exists())
        database.erase()
    }

    @Test
    fun recreatesADatabaseThatCannotBeOpened() = runTest {
        file.writeText("not a database, just some bytes long enough to look like a header")

        store.upsertMany(listOf(storedArticle("a1")))

        assertEquals("a1", store.getById("a1")?.id)
        database.erase()
    }

    /** Written by a newer build (a downgrade): recreated rather than misread. */
    @Test
    fun recreatesADatabaseWithANewerSchema() = runTest {
        store.upsertMany(listOf(storedArticle("old")))
        database.tables().close()
        BundledSQLiteDriver().open(file.path).use { it.execSQL("PRAGMA user_version = 99") }

        val reopened = AppDatabase(context, file)
        val reopenedStore = ArticleStore(reopened)
        reopenedStore.upsertMany(listOf(storedArticle("a1")))

        assertEquals(null, reopenedStore.getById("old"))
        assertEquals("a1", reopenedStore.getById("a1")?.id)
        reopened.erase()
    }

    @Test
    fun eraseDeletesTheFilesAndClosesTheDatabase() = runTest {
        store.upsertMany(listOf(storedArticle("a1")))

        database.erase()

        for (suffix in listOf("", "-wal", "-shm")) assertFalse(File(file.path + suffix).exists())
        assertThrows<AppDatabase.ClosedException> { database.tables() }
    }

    @Test
    fun eraseDeletesAFileThatWasNeverOpened() = runTest {
        file.writeText("left over")

        database.erase()

        assertFalse(file.exists())
    }
}
