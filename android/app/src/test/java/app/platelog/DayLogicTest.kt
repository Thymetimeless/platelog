package app.platelog

import app.platelog.ui.litres
import app.platelog.ui.millisUntilMidnight
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class DayLogicTest {
    private val zone = ZoneId.of("Europe/Berlin")

    @Test fun waitsUntilNextMidnight() {
        assertEquals(60_000L, millisUntilMidnight(ZonedDateTime.of(2026, 12, 18, 23, 59, 0, 0, zone)))
        assertEquals(24 * 3_600_000L, millisUntilMidnight(ZonedDateTime.of(2026, 12, 18, 0, 0, 0, 0, zone)))
    }

    @Test fun midnightOnDstChangeDayIsShorter() {
        // 2026-03-29 has 23 hours in Berlin
        assertEquals(23 * 3_600_000L, millisUntilMidnight(ZonedDateTime.of(2026, 3, 29, 0, 0, 0, 0, zone)))
    }

    @Test fun litresAreShort() {
        assertEquals("0", litres(0)); assertEquals("0.25", litres(1)); assertEquals("0.5", litres(2)); assertEquals("2", litres(8)); assertEquals("2.75", litres(11))
    }
}
