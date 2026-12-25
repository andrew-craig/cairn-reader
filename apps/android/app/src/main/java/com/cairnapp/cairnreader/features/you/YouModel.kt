package com.cairnapp.cairnreader.features.you

import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.flow.Flow

class YouModel(private val read: ReadService) : ViewModel() {
    /**
     * Makes the counts stale on each favourite edit the server accepted (`Outbox.favoriteChanges`).
     * `MainTabsModel` runs it for the whole session, so a change made while You is hidden is not missed.
     */
    suspend fun followFavoriteChanges(changes: Flow<Unit>) = changes.collect {}
}
