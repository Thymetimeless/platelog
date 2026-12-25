package app.platelog

import app.platelog.ui.MONTH_PAGES
import app.platelog.ui.WEEK_PAGES
import app.platelog.ui.monthOfPage
import app.platelog.ui.monthPage
import app.platelog.ui.weekOfPage
import app.platelog.ui.weekPage
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class CalendarTest {
    private val today = LocalDate.parse("2026-12-25") // a Friday

    @Test fun weekStripFollowsAnOlderDay() {
        assertEquals(WEEK_PAGES - 1, weekPage(today, today))
        val page = weekPage(LocalDate.parse("2026-12-18"), today)
        assertEquals(WEEK_PAGES - 2, page)
        assertEquals(LocalDate.parse("2026-12-13"), weekOfPage(page, today)) // Sunday of that week
    }

    @Test fun monthPagesCrossYears() {
        val d = LocalDate.parse("2025-11-30")
        assertEquals(MONTH_PAGES - 14, monthPage(d, today))
        assertEquals(YearMonth.of(2025, 11), monthOfPage(monthPage(d, today), today))
    }
}
