package app.platelog.ui

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

// Pager positions for the calendar: the last page is the current week or month (the diary has no future).
const val WEEK_PAGES = 521 // ten years back
const val MONTH_PAGES = 121

fun weekStart(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))

fun weekPage(d: LocalDate, today: LocalDate): Int =
    (WEEK_PAGES - 1 - ChronoUnit.WEEKS.between(weekStart(d), weekStart(today)).toInt()).coerceIn(0, WEEK_PAGES - 1)

fun weekOfPage(page: Int, today: LocalDate): LocalDate = weekStart(today).minusWeeks((WEEK_PAGES - 1 - page).toLong())

fun monthPage(d: LocalDate, today: LocalDate): Int =
    (MONTH_PAGES - 1 - ChronoUnit.MONTHS.between(YearMonth.from(d), YearMonth.from(today)).toInt()).coerceIn(0, MONTH_PAGES - 1)

fun monthOfPage(page: Int, today: LocalDate): YearMonth = YearMonth.from(today).minusMonths((MONTH_PAGES - 1 - page).toLong())
