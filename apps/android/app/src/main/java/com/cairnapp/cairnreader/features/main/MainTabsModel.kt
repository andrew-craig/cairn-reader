package com.cairnapp.cairnreader.features.main

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cairnapp.cairnreader.features.you.YouModel
import com.cairnapp.cairnreader.store.Outbox
import kotlinx.coroutines.launch

/**
 * Follows the outbox for the tabs. In a ViewModel, as the outbox tells of each event once: an effect
 * restarted by a rotation could lose one.
 */
class MainTabsModel(outbox: Outbox, you: YouModel) : ViewModel() {
    /** What the server refused last; [dismissRejection] clears it. */
    var rejectionMessage by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch { outbox.rejections.collect { rejectionMessage = message(it) } }
        // Here, not in `YouScreen`: a favourite sent while You is hidden must still mark it stale.
        viewModelScope.launch { you.followFavoriteChanges(outbox.favoriteChanges) }
    }

    fun dismissRejection() {
        rejectionMessage = null
    }

    companion object {
        /** What the user is told when the server refuses an archive or a Save to Reads. */
        fun message(rejection: Outbox.Rejection): String =
            if (rejection.field == Outbox.Field.LIST) "Failed to save to Reads" else "Failed to archive article"
    }
}
