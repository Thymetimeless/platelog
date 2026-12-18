package app.platelog.ui

import java.time.ZonedDateTime
import java.util.Locale

/** Milliseconds from [now] until the next local midnight (at least 1, so a wake-up just before midnight cannot spin). */
fun millisUntilMidnight(now: ZonedDateTime = ZonedDateTime.now()): Long {
    val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
    return (next.toInstant().toEpochMilli() - now.toInstant().toEpochMilli()).coerceAtLeast(1)
}

/** One glass is 0.25 L, as in the web app: "0.5", "0.25", "2". */
fun litres(glasses: Int): String = String.format(Locale.ENGLISH, "%.2f", glasses * 0.25).trimEnd('0').trimEnd('.')
