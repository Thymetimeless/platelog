package app.platelog.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.platelog.data.FoodItem
import app.platelog.data.Nutrients

/** A food as it was logged. Without a weight or a serving count it counts as one serving. */
fun loggedItem(name: String, grams: Double?, nutrients: Nutrients, servings: Double?, offCode: String?) =
    FoodItem(name, grams ?: 0.0, nutrients, offCode = offCode, servings = servings ?: if (grams == null) 1.0 else null)

/** "150 g", "1 unit", "2 units" or nothing. A "unit" is one serving, plate or piece (stored as servings). */
fun amountText(grams: Double?, servings: Double?): String? = when {
    servings != null -> "${AppViewModel.fmt(servings)}\u00A0${if (servings > 1) "units" else "unit"}"
    grams != null && grams > 0 -> "${AppViewModel.fmt(grams)} g"
    else -> null
}

/**
 * An item being edited, with the amount in grams or in servings. Changing the amount rescales the nutrients;
 * editing a nutrient keeps the new value. Switching the unit never changes the nutrients.
 */
internal class Draft(item: FoodItem) {
    val offNote = item.offNote
    val estimate = item.estimate
    val offCode = item.offCode
    var name by mutableStateOf(item.name)
    var byServing by mutableStateOf(item.servings != null)
        private set
    var amount by mutableStateOf((item.servings ?: item.grams).let { if (it > 0) r(it) else "" })
        private set
    var kcal by mutableStateOf(r(item.nutrients.kcal))
    var protein by mutableStateOf(r(item.nutrients.protein))
    var carbs by mutableStateOf(r(item.nutrients.carbs))
    var fat by mutableStateOf(r(item.nutrients.fat))
    private var servingGrams = item.servingGrams
        ?: item.servings?.takeIf { it > 0 && item.grams > 0 }?.let { item.grams / it }
    private var base = item.nutrients // full precision, for [baseAmount]
    private var baseAmount = amount.d() // 0 = the values are not tied to an amount yet

    val valid get() = (kcal.isEmpty() || kcal.toDoubleOrNull() != null) &&
        if (byServing) amount.d() > 0 else amount.isEmpty() || amount.toDoubleOrNull() != null

    /** What one unit of [total] is, shown under its field. Null in grams mode or without a unit count. */
    fun perUnit(total: String): String? {
        val a = amount.d()
        return if (byServing && a > 0) "${AppViewModel.fmt(total.d() / a)} per unit" else null
    }

    /** The weight of one unit, when known. */
    val unitWeight get() = servingGrams?.takeIf { byServing }?.let { "1 unit = ${AppViewModel.fmt(it)} g" }

    fun changeAmount(v: String) {
        amount = v
        val a = v.d()
        // Nothing to scale from (grams were unknown): keep the values, or "150" would scale from its first digit.
        if (a <= 0 || baseAmount <= 0) return
        val f = a / baseAmount
        kcal = r(base.kcal * f); protein = r(base.protein * f); carbs = r(base.carbs * f); fat = r(base.fat * f)
    }

    fun useServings(serving: Boolean) {
        if (serving == byServing) return
        val values = current()
        val grams = grams()
        byServing = serving
        amount = if (serving) {
            if (servingGrams == null && grams > 0) servingGrams = grams // what was there is one serving
            val each = servingGrams
            if (each != null && grams > 0) r(Math.round(grams / each * 100) / 100.0) else "1"
        } else {
            if (grams > 0) r(Math.round(grams * 100) / 100.0) else ""
        }
        base = values
        baseAmount = amount.d()
    }

    /** Typing a nutrient re-bases the scaling, so a later amount change keeps the user's numbers in proportion. */
    fun rebase() {
        base = current()
        baseAmount = amount.d()
    }

    private fun grams() = if (byServing) amount.d() * (servingGrams ?: 0.0) else amount.d()

    private fun current(): Nutrients {
        // Keep sugar, fiber and sodium from the estimate, scaled to the amount logged.
        val f = if (baseAmount > 0 && amount.d() > 0) amount.d() / baseAmount else 1.0
        return Nutrients(kcal.d(), protein.d(), carbs.d(), fat.d(), base.sugar?.times(f), base.fiber?.times(f), base.sodium?.times(f))
    }

    fun toItem() = FoodItem(
        name.trim(), grams(), current(), offCode = offCode,
        servings = if (byServing) amount.d() else null, servingGrams = servingGrams,
    )

    private companion object {
        // As recorded (up to 2 decimals), so editing does not round the saved values. Zero shows as a faint hint, not as text.
        fun r(v: Double) = if (v == 0.0) "" else AppViewModel.fmt(v)
        fun String.d() = toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0
    }
}
