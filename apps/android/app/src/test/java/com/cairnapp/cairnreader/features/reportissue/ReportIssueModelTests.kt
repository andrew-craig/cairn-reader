package com.cairnapp.cairnreader.features.reportissue

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.models.ExtractionFeedbackCategory
import com.cairnapp.cairnreader.services.ReadService
import com.cairnapp.cairnreader.support.AuthFixtures
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.eventually
import com.cairnapp.cairnreader.support.jsonBody
import com.cairnapp.cairnreader.support.jsonObject
import com.cairnapp.cairnreader.support.makeAuth
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val REPORT_BODY = """
    {
      "data": {
        "content_id": "c-1", "categories": ["title"], "comment": "earlier note",
        "status": "open", "created_at": "2025-01-16T12:00:00Z", "updated_at": "2025-01-16T12:00:00Z"
      }
    }
"""
private const val FEEDBACK_PATH = "/api/v1/content/user/user-1/c-1/feedback"

/**
 * The feedback endpoint: GET answers [existing], PUT answers [submit], and a PUT waits while
 * [holdSubmit] is set.
 */
private class FeedbackServer {
    @Volatile var existing = StubServer.json(404, """{ "error": "not_found" }""")
    @Volatile var submit = StubServer.json(200, REPORT_BODY)
    @Volatile var holdSubmit = false

    val stub = StubServer { request ->
        if (request.method == "PUT") {
            while (holdSubmit) Thread.sleep(5)
            submit
        } else {
            existing
        }
    }
}

/** Closing the sheet and the "Report sent" snackbar are the screen's (`isSent`). */
@RunWith(AndroidJUnit4::class)
class ReportIssueModelTests {
    private val feedback = FeedbackServer()
    private val server = feedback.stub

    private fun makeModel() = ReportIssueModel(ReadService(makeAuth(server), AuthFixtures.user.id), "c-1")

    @Test
    fun sendIsDisabledUntilAReasonIsSelected() = runTest {
        val model = makeModel()
        model.load()

        assertEquals(listOf(FEEDBACK_PATH), server.paths)
        assertFalse(model.canSend)
        model.toggle(ExtractionFeedbackCategory.IMAGES)
        assertEquals(setOf(ExtractionFeedbackCategory.IMAGES), model.selected)
        assertTrue(model.canSend)
        model.toggle(ExtractionFeedbackCategory.IMAGES)
        assertTrue(model.selected.isEmpty())
        assertFalse(model.canSend)
    }

    @Test
    fun prefillsFromTheExistingReportEachTimeItOpens() = runTest {
        feedback.existing = StubServer.json(200, REPORT_BODY)

        val first = makeModel()
        first.load()
        assertEquals(setOf(ExtractionFeedbackCategory.TITLE), first.selected)
        assertEquals("earlier note", first.comment)

        // Closed without sending, then opened again: the sheet builds a new model.
        first.toggle(ExtractionFeedbackCategory.TITLE)
        first.comment = ""
        val second = makeModel()
        second.load()
        assertEquals(setOf(ExtractionFeedbackCategory.TITLE), second.selected)
        assertEquals("earlier note", second.comment)
        assertEquals(listOf(FEEDBACK_PATH, FEEDBACK_PATH), server.paths)
    }

    @Test
    fun aFailedLoadLeavesTheFormEmpty() = runTest {
        feedback.existing = StubServer.json(500, AuthFixtures.errorBody("boom"))
        val model = makeModel()

        model.load()

        assertTrue(model.selected.isEmpty())
        assertTrue(model.comment.isEmpty())
        assertFalse(model.isLoading)
        assertNull(model.error)
    }

    @Test
    fun sendsCategoriesInListOrderWithTheTrimmedComment() = runTest {
        val model = makeModel()
        model.load()

        // Tapped out of order: categories are sent in list order.
        model.toggle(ExtractionFeedbackCategory.TITLE)
        model.toggle(ExtractionFeedbackCategory.IMAGES)
        model.comment = "  see top \n"
        assertTrue(model.send())
        assertTrue(model.isSent)

        val request = server.requests.last()
        assertEquals("PUT", request.method)
        assertEquals(FEEDBACK_PATH, request.url.encodedPath)
        assertEquals(jsonObject("""{ "categories": ["images", "title"], "comment": "see top" }"""), request.jsonBody)
        assertFalse(model.isSending)
    }

    @Test
    fun aBlankCommentIsNotSent() = runTest {
        val model = makeModel()
        model.load()

        model.toggle(ExtractionFeedbackCategory.OTHER)
        model.comment = "   "
        assertTrue(model.send())

        assertEquals(jsonObject("""{ "categories": ["other"] }"""), server.requests.last().jsonBody)
    }

    @Test
    fun sendIsDisabledWhileSending() = runTest {
        feedback.holdSubmit = true
        val model = makeModel()
        model.load()
        model.toggle(ExtractionFeedbackCategory.IMAGES)

        val sending = async { model.send() }
        eventually { model.isSending }
        assertFalse(model.canSend)
        assertFalse(model.send())

        feedback.holdSubmit = false
        assertTrue(sending.await())
        assertEquals(1, server.requests.count { it.method == "PUT" })
    }

    @Test
    fun limitsTheDetailsTo2000Characters() {
        val model = makeModel()

        model.comment = "a".repeat(2001)

        assertEquals(2000, ReportIssueModel.COMMENT_LIMIT)
        assertEquals(2000, model.comment.length)
    }

    @Test
    fun showsAnInlineErrorOnFailureAndKeepsTheSelection() = runTest {
        feedback.submit = StubServer.json(500, AuthFixtures.errorBody("Network down"))
        val model = makeModel()
        model.load()

        model.toggle(ExtractionFeedbackCategory.IMAGES)
        assertFalse(model.send())

        assertEquals("Network down", model.error)
        assertEquals(setOf(ExtractionFeedbackCategory.IMAGES), model.selected)
        assertTrue(model.canSend)

        // Changing the reasons clears the error.
        model.toggle(ExtractionFeedbackCategory.TITLE)
        assertNull(model.error)
    }
}
