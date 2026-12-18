package app.platelog.ui

import app.platelog.data.FoodItem
import app.platelog.data.Gtin
import app.platelog.data.Nutrients
import app.platelog.data.OffAccount
import app.platelog.data.OffApi
import app.platelog.data.OffBasis
import app.platelog.data.OffPhotos
import app.platelog.data.OffProduct
import app.platelog.data.OffResult
import app.platelog.data.Product
import kotlinx.coroutines.CancellationException

// Pure logic of the "Add to Open Food Facts" screen (no Android classes), so it can be unit tested.

/** The form as typed: every number is a string until it is checked. */
data class ContributeForm(
    val name: String = "",
    val brands: String = "",
    val quantity: String = "",
    val basis: OffBasis = OffBasis.PER_100G,
    val servingSize: String = "",
    val kcal: String = "",
    val protein: String = "",
    val carbs: String = "",
    val fat: String = "",
    val sugars: String = "",
    val fiber: String = "",
    val saturatedFat: String = "",
    val sodiumMg: String = "",
    val ingredients: String = "",
    val categories: String = "",
)

/** A number with a unit, like "330 g". */
data class Amount(val value: Double, val unit: String) {
    fun text() = "${AppViewModel.fmt(value)} $unit"

    /** Grams, counting 1 ml as 1 g (close enough to log a drink); null for other units. */
    fun grams(): Double? = when (unit) { "g", "ml" -> value; "kg", "l" -> value * 1000; "cl" -> value * 10; else -> null }
}

val QUANTITY_UNITS = setOf("g", "kg", "ml", "cl", "l")
val SERVING_UNITS = setOf("g", "ml")

fun parseAmount(text: String, units: Set<String> = QUANTITY_UNITS): Amount? {
    val m = Regex("""^(\d+(?:[.,]\d+)?)\s*([A-Za-z]+)$""").matchEntire(text.trim()) ?: return null
    val value = m.groupValues[1].replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    val unit = m.groupValues[2].lowercase().takeIf { it in units } ?: return null
    return Amount(value, unit)
}

private fun String.num(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }

const val PHOTO_NUTRITION = "nutrition"
const val PHOTO_FRONT = "front"
const val PHOTO_INGREDIENTS = "ingredients"

/** What is wrong with the typed values (empty list: the form can be sent, apart from the photo). */
fun ContributeForm.problems(): List<String> = buildList {
    if (name.isBlank()) add("Product name")
    if (brands.isBlank()) add("Brand")
    if (parseAmount(quantity) == null) add("Quantity with a unit, like 330 g")
    if (basis == OffBasis.PER_SERVING && parseAmount(servingSize, SERVING_UNITS) == null) add("Serving size, like 30 g")
    listOf("Calories" to kcal, "Protein" to protein, "Carbs" to carbs, "Fat" to fat).forEach { (label, v) -> if (v.num() == null) add(label) }
    listOf("Sugars" to sugars, "Fiber" to fiber, "Saturated fat" to saturatedFat, "Sodium" to sodiumMg)
        .forEach { (label, v) -> if (v.isNotBlank() && v.num() == null) add("$label (not a number)") }
    if (basis == OffBasis.PER_100G) { // 100 g of food cannot hold more than 100 g of nutrients or 900 kcal
        listOf("Protein" to protein, "Carbs" to carbs, "Fat" to fat, "Sugars" to sugars, "Fiber" to fiber, "Saturated fat" to saturatedFat)
            .forEach { (label, v) -> if ((v.num() ?: 0.0) > 100) add("$label: more than 100 g in 100 g") }
        if ((kcal.num() ?: 0.0) > 900) add("Calories: more than 900 in 100 g")
        if (listOf(protein, carbs, fat).sumOf { it.num() ?: 0.0 } > 101) add("Protein, carbs and fat add up to more than 100 g")
    }
}

/** Everything still needed before Send is enabled, in the order the form shows it. */
fun ContributeForm.missing(code: String?, photos: Set<String>): List<String> = buildList {
    if (code == null || Gtin.parseTyped(code).code == null) add("A valid barcode (go back and scan it)")
    addAll(problems())
    if (PHOTO_NUTRITION !in photos) add("Photo of the nutrition label")
}

fun ContributeForm.toOffProduct(code: String): OffProduct? {
    val gtin = Gtin.parseTyped(code).code ?: return null
    if (problems().isNotEmpty()) return null
    return OffProduct(
        code = gtin, name = name.trim(),
        brands = brands.split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", "),
        quantity = parseAmount(quantity)!!.text(), basis = basis,
        servingSize = parseAmount(servingSize, SERVING_UNITS)?.text(),
        kcal = kcal.num()!!, protein = protein.num()!!, carbs = carbs.num()!!, fat = fat.num()!!,
        sugars = sugars.num(), fiber = fiber.num(), saturatedFat = saturatedFat.num(), sodiumMg = sodiumMg.num(),
        ingredients = ingredients.trim().ifEmpty { null }, categories = categories.trim().ifEmpty { null },
    )
}

/** The food to review after sending: one serving (or the pack, or 100 g) with the values scaled to it, like a scanned product. */
fun OffProduct.toFoodItem(): FoodItem {
    val n = Nutrients(kcal, protein, carbs, fat, sugars, fiber, sodiumMg)
    val serving = servingSize?.let { parseAmount(it, SERVING_UNITS) }?.grams()
    val pack = parseAmount(quantity)?.grams()
    val brand = brands.substringBefore(',').trim().ifEmpty { null }
    val p = if (basis == OffBasis.PER_100G) Product(code, name, brand, n, null, serving, pack) else Product(code, name, brand, null, n, serving, pack)
    val grams = p.defaultGrams()
    return FoodItem(p.displayName(), grams, p.nutrientsFor(grams) ?: n)
}

/**
 * Fills the form from the AI's reading of a label. Name, brand and pack size only fill empty fields; the values replace
 * what was typed. shortcut: a per-serving label comes back as per 100 g when the serving size was readable (values derived by the
 * reader), so those numbers are not exactly as printed; the user is asked to check them.
 */
fun ContributeForm.withLabel(p: Product): ContributeForm {
    val n = p.per100 ?: p.perServing ?: return this
    val basis = if (p.per100 != null) OffBasis.PER_100G else OffBasis.PER_SERVING
    fun v(x: Double?) = x?.let(AppViewModel::fmt) ?: ""
    return copy(
        name = name.ifBlank { p.name.takeUnless { it == "Packaged food" } ?: "" }, // "Packaged food" is the reader's placeholder
        brands = brands.ifBlank { p.brand ?: "" },
        quantity = quantity.ifBlank { p.packageGrams?.let { "${AppViewModel.fmt(it)} g" } ?: "" },
        basis = basis,
        servingSize = p.servingGrams?.let { "${AppViewModel.fmt(it)} g" } ?: servingSize,
        kcal = v(n.kcal), protein = v(n.protein), carbs = v(n.carbs), fat = v(n.fat),
        sugars = v(n.sugar), fiber = v(n.fiber), sodiumMg = v(n.sodium),
    )
}

/** True when Open Food Facts' refusal is about the login, so the screen can offer to re-enter it. */
fun looksLikeLoginProblem(message: String): Boolean =
    listOf("credential", "login", "log in", "password", "username", "user_id", "sign in").any { it in message.lowercase() }

/** Why a typed OFF login cannot be saved, or null. OFF wants the username, not the email. */
fun offLoginProblem(user: String, password: String): String? = when {
    user.isBlank() || password.isEmpty() -> "Type your Open Food Facts username and password."
    '@' in user -> "Use your Open Food Facts username, not your email address."
    else -> null
}

/** Checks the form again, then sends it. Never throws (except cancellation); every failure is an [OffResult]. */
suspend fun submitContribution(api: OffApi, account: OffAccount?, code: String?, form: ContributeForm, photos: OffPhotos): OffResult {
    if (account == null) return OffResult.Rejected("Sign in to Open Food Facts first (login).")
    val product = code?.let(form::toOffProduct) ?: return OffResult.Rejected("Some required fields are missing: ${form.missing(code, photos.keys).joinToString(", ")}.")
    if (PHOTO_NUTRITION !in photos) return OffResult.Rejected("Add a photo of the nutrition label.")
    return try {
        api.submit(account, product, photos.filterKeys { it in setOf(PHOTO_NUTRITION, PHOTO_FRONT, PHOTO_INGREDIENTS) })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        OffResult.Network(e.message ?: "Could not reach Open Food Facts.")
    }
}
