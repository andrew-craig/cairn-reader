package com.cairnapp.cairnreader.models

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RelativeDateTests {
    @Test
    fun labels() {
        val now = Instant.fromEpochSeconds(1_736_935_200)
        val cases = mapOf(
            (-1).hours to "Today",
            1.hours to "Today",
            1.days to "Yesterday",
            3.days to "3 days ago",
            14.days to "2 weeks ago",
            65.days to "2 months ago",
            800.days to "2 years ago",
        )
        for ((ago, expected) in cases) assertEquals(expected, (now - ago).relativeDayLabel(now, Locale.US))
    }
}
