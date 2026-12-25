package com.cairnapp.cairnreader.features.reportissue

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.cairnapp.cairnreader.models.ExtractionFeedbackCategory
import com.cairnapp.cairnreader.models.ExtractionFeedbackRequest
import com.cairnapp.cairnreader.services.ReadService
import kotlinx.coroutines.CancellationException

/**
 * One report of a badly extracted article: the reasons, an optional comment, and sending them. A
 * model lives for one presentation of the sheet, so each opening starts empty and [load] prefills it
 * from the user's earlier report.
 */
class ReportIssueModel(private val read: ReadService, private val contentID: String) : ViewModel() {
    var selected by mutableStateOf(emptySet<ExtractionFeedbackCategory>())
        private set

    private var _comment by mutableStateOf("")

    /** Cut to [COMMENT_LIMIT] characters as it is set. */
    var comment: String
        get() = _comment
        set(value) {
            _comment = value.take(COMMENT_LIMIT)
        }
    var isLoading by mutableStateOf(false)
        private set
    var isSending by mutableStateOf(false)
        private set

    /** The report was accepted: the sheet closes. */
    var isSent by mutableStateOf(false)
        private set

    /** The last send's failure, shown inline; cleared by a change of reasons or another send. */
    var error by mutableStateOf<String?>(null)
        private set

    val canSend: Boolean get() = selected.isNotEmpty() && !isSending && !isLoading && !isSent

    /**
     * Prefills the reasons and comment from the user's earlier report, if any. A failed load leaves
     * the form empty.
     */
    suspend fun load() {
        isLoading = true
        try {
            val existing = read.getExtractionFeedback(contentID) ?: return
            selected = existing.categories.toSet()
            comment = existing.comment.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("report", "Loading the earlier report failed", e)
        } finally {
            isLoading = false
        }
    }

    fun toggle(category: ExtractionFeedbackCategory) {
        selected = if (category in selected) selected - category else selected + category
        error = null
    }

    /** Sends the report; true (and [isSent]) when it was accepted. On failure the form is kept and [error] set. */
    suspend fun send(): Boolean {
        if (!canSend) return false
        error = null
        isSending = true
        val request = ExtractionFeedbackRequest(
            categories = REASONS.map { it.first }.filter { it in selected },
            comment = comment.trim().ifEmpty { null },
        )
        try {
            read.submitExtractionFeedback(contentID, request)
            isSent = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message
        } finally {
            isSending = false
        }
        return isSent
    }

    companion object {
        const val COMMENT_LIMIT = 2000

        /** The reasons in the server's category order, with their labels. */
        val REASONS = listOf(
            ExtractionFeedbackCategory.BODY_MISSING_CONTENT to "Part of the article is missing",
            ExtractionFeedbackCategory.BODY_EXTRA_CONTENT to
                "Contains things that aren't part of the article (ads, menus, related links)",
            ExtractionFeedbackCategory.IMAGES to "Images are missing or broken",
            ExtractionFeedbackCategory.FORMATTING to "Formatting is wrong (lists, tables, code, layout)",
            ExtractionFeedbackCategory.LINKS to "Links are missing or broken",
            ExtractionFeedbackCategory.TITLE to "Title is wrong",
            ExtractionFeedbackCategory.AUTHOR to "Author is wrong",
            ExtractionFeedbackCategory.DESCRIPTION to "Summary is wrong",
            ExtractionFeedbackCategory.LEAD_IMAGE to "Header image is wrong",
            ExtractionFeedbackCategory.OTHER to "Something else",
        )
    }
}
