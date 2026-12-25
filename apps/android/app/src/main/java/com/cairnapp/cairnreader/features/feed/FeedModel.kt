package com.cairnapp.cairnreader.features.feed

import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.models.Article

class FeedModel(private val session: UserSession) : ViewModel() {
    /** The article below [after] in the list, for the reader's Next article. */
    fun article(after: String): Article? = null
}
