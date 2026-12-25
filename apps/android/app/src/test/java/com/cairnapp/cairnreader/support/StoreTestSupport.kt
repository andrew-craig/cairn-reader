package com.cairnapp.cairnreader.support

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.cairnapp.cairnreader.models.Article
import com.cairnapp.cairnreader.models.ContentList
import com.cairnapp.cairnreader.store.AppDatabase
import com.cairnapp.cairnreader.store.FeedCache
import java.io.File
import java.nio.file.Files
import kotlin.time.Instant

val context: Context get() = ApplicationProvider.getApplicationContext()

fun inMemoryDatabase() = AppDatabase.inMemory(context)

/** A file, not created, in a fresh temporary directory. */
fun temporaryFile(name: String): File = File(Files.createTempDirectory("cairn").toFile(), name)

fun temporaryCache() = FeedCache(temporaryFile("feed.json"))

/** The moment [seconds] after 1970. */
fun date(seconds: Double): Instant = Instant.fromEpochMilliseconds((seconds * 1000).toLong())
fun date(seconds: Int): Instant = date(seconds.toDouble())

fun storedArticle(id: String) = Article(
    id = id, url = "https://example.com/$id", title = id, isRead = false, isFavorite = false,
    list = ContentList.READS, addedAt = date(1000),
)
