package com.cairnapp.cairnreader.features.bookmarks

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.features.articlelist.ArticleListModel
import com.cairnapp.cairnreader.models.Article
import kotlinx.coroutines.CancellationException

/**
 * Bookmarks, pushed from You: the user's favourites from every list (`is_favorite=true` pages) in an
 * [ArticleListModel], searching every list as the React Native screen does. Stored favourites show
 * while nothing is listed yet, so a failed refresh is not a blank screen. It never writes the store:
 * `Sync` is the only writer of Reads pages, and favourited Feed items do not belong there.
 */
class BookmarksModel(private val session: UserSession) : ViewModel() {
    val list = ArticleListModel(viewModelScope, session.read, list = null) { cursor ->
        session.read.listUserContents(isFavorite = true, limit = ArticleListModel.PAGE_SIZE, cursor = cursor)
    }

    /** The banner over stored favourites or the last page after a failed refresh. */
    val notice: String?
        get() = if (list.resetFailed && list.articles.isNotEmpty() && !list.isShowingResults) {
            "Showing cached data — pull to refresh"
        } else {
            null
        }

    /** The error state with Retry: a failed refresh with nothing to show. */
    val showsError: Boolean get() = list.resetFailed && list.articles.isEmpty() && !list.isShowingResults

    /** The row after [after] in what the list shows, for the reader's next article. */
    fun article(after: String): Article? = list.article(after)

    /**
     * Refreshes on every appearance (so a favourite removed in the reader is gone on return) unless a
     * query is held; with nothing listed yet, the stored favourites show first.
     */
    suspend fun appear() {
        if (list.searchQuery != null) return
        if (list.articles.isEmpty()) {
            try {
                val stored = session.articles.listFavorites()
                if (stored.isNotEmpty() && list.articles.isEmpty()) list.prime(stored)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("bookmarks", "Loading stored favourites failed", e)
            }
        }
        list.refresh()
    }
}
