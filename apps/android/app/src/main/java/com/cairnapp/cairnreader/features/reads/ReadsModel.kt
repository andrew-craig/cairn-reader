package com.cairnapp.cairnreader.features.reads

import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.app.UserSession
import com.cairnapp.cairnreader.models.Article

class ReadsModel(private val session: UserSession) : ViewModel() {
    /** The article below [after] in the list, for the reader's Next article. */
    fun article(after: String): Article? = null
}
