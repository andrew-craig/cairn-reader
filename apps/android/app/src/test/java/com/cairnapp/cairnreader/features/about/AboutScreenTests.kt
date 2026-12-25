package com.cairnapp.cairnreader.features.about

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cairnapp.cairnreader.services.SystemService
import com.cairnapp.cairnreader.support.StubServer
import com.cairnapp.cairnreader.support.context
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** `AboutViewTests` on iOS. */
@RunWith(AndroidJUnit4::class)
class AboutScreenTests {
    private fun makeSystem(reply: StubServer.Reply) = SystemService(StubServer(reply).client())

    @Test
    fun showsTheReportedVersion() = runTest {
        val system = makeSystem(StubServer.json(200, """{ "status": "ok", "version": "1.2.3" }"""))
        assertEquals("1.2.3", serverVersionText(system))
    }

    @Test
    fun noReportedVersionIsUnknown() = runTest {
        assertEquals("Unknown", serverVersionText(makeSystem(StubServer.json(200, """{ "status": "ok" }"""))))
    }

    @Test
    fun failureIsUnavailable() = runTest {
        assertEquals("Unavailable", serverVersionText(makeSystem(StubServer.offline)))
    }

    @Test
    fun appVersionComesFromTheBundle() {
        assertTrue(appVersion(context).isNotEmpty())
    }
}
