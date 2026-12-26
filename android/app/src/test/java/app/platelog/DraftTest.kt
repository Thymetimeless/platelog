package app.platelog

import app.platelog.data.Entry
import app.platelog.data.FoodItem
import app.platelog.data.Nutrients
import app.platelog.ui.Draft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DraftTest {
    @Test fun servingsScaleAndUnknownGramsStayEmpty() {
        val d = Draft(FoodItem("Rice", 0.0, Nutrients.ZERO, servings = 1.0))
        d.kcal = "500"; d.rebase()
        d.changeAmount("2")
        assertEquals(1000.0, d.toItem().nutrients.kcal, 0.0)
        assertEquals("500 per unit", d.perUnit(d.kcal))
        assertEquals("", d.protein) // zero is only a faint hint, so typing does not give "05"
        assertEquals("5", app.platelog.ui.cleanNumber("05"))
        assertEquals("0.5", app.platelog.ui.cleanNumber("0.5"))
        assertEquals(2.0, d.toItem().servings!!, 0.0)
        d.useServings(false)
        assertEquals("", d.amount)
        d.changeAmount("1"); d.changeAmount("150") // typed digit by digit
        assertEquals(1000.0, d.toItem().nutrients.kcal, 0.0)
        assertNull(d.toItem().servings)
    }

    @Test fun switchingUnitKeepsTheValues() {
        val d = Draft(FoodItem("Bar", 30.0, Nutrients(120.0, 2.0, 20.0, 4.0, sugar = 9.0), servings = 1.0, servingGrams = 30.0))
        d.useServings(false)
        assertEquals("30", d.amount)
        d.changeAmount("60")
        d.useServings(true)
        assertEquals("2", d.amount)
        assertEquals(240.0, d.toItem().nutrients.kcal, 0.0)
        assertEquals(18.0, d.toItem().nutrients.sugar!!, 0.0)
        assertEquals(60.0, d.toItem().grams, 0.0)
    }

    @Test fun servingsAreStoredWithTheEntry() {
        val e = Entry("a", "2026-12-26", "12:00", "Rice", null, Nutrients.ZERO, "manual", servings = 1.5)
        assertEquals(1.5, Entry.from(e.toJson())!!.servings!!, 0.0)
    }
}
