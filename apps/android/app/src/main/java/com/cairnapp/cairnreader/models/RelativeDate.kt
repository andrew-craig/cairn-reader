package com.cairnapp.cairnreader.models

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.RelativeDateTimeUnit
import android.icu.util.ULocale
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Day-granular label for a past date: "Today", "Yesterday", "3 days ago", "2 weeks ago",
 * "Last month". Buckets: weeks under 30 days, 30-day months, 365-day years, with the system's
 * wording. Dates slightly in the future (clock skew) read as "Today".
 */
fun Instant.relativeDayLabel(now: Instant = Clock.System.now(), locale: Locale = Locale.getDefault()): String {
    val formatter = RelativeDateTimeFormatter.getInstance(
        ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.LONG,
        DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE,
    )
    val days = (now - this).inWholeDays.coerceAtLeast(0)
    val (count, unit) = when {
        days < 7 -> days to RelativeDateTimeUnit.DAY
        days < 30 -> days / 7 to RelativeDateTimeUnit.WEEK
        days < 365 -> days / 30 to RelativeDateTimeUnit.MONTH
        else -> days / 365 to RelativeDateTimeUnit.YEAR
    }
    return formatter.format(-count.toDouble(), unit)
}
