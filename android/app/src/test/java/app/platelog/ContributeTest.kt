package app.platelog

import app.platelog.data.Nutrients
import app.platelog.data.OffAccount
import app.platelog.data.OffApi
import app.platelog.data.OffBasis
import app.platelog.data.OffPhotos
import app.platelog.data.OffProduct
import app.platelog.data.OffResult
import app.platelog.data.Product
import app.platelog.ui.ContributeForm
import app.platelog.ui.PHOTO_FRONT
import app.platelog.ui.PHOTO_NUTRITION
import app.platelog.ui.looksLikeLoginProblem
import app.platelog.ui.missing
import app.platelog.ui.offLoginProblem
import app.platelog.ui.parseAmount
import app.platelog.ui.problems
import app.platelog.ui.submitContribution
import app.platelog.ui.toFoodItem
import app.platelog.ui.toOffProduct
import app.platelog.ui.withLabel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeOff(var result: OffResult = OffResult.Ok, var throwError: Exception? = null) : OffApi {
    var calls = 0
    var account: OffAccount? = null
    var product: OffProduct? = null
    var photos: OffPhotos = emptyMap()
    override suspend fun submit(account: OffAccount, product: OffProduct, photos: OffPhotos): OffResult {
        calls++; this.account = account; this.product = product; this.photos = photos
        throwError?.let { throw it }
        return result
    }
}

class ContributeTest {
    private val code = "8851959132012"
    private val valid = ContributeForm(name = "Sample Crackers", brands = "Sample Brand, Other", quantity = "330 g", kcal = "450", protein = "8", carbs = "70", fat = "15")
    private val photos = mapOf(PHOTO_NUTRITION to byteArrayOf(1, 2, 3))

    @Test fun emptyFormListsEveryRequiredField() {
        val m = ContributeForm().missing(code, emptySet())
        assertEquals(listOf("Product name", "Brand", "Quantity with a unit, like 330 g", "Calories", "Protein", "Carbs", "Fat", "Photo of the nutrition label"), m)
    }

    @Test fun validFormNeedsOnlyTheNutritionPhoto() {
        assertEquals(listOf("Photo of the nutrition label"), valid.missing(code, emptySet()))
        assertTrue(valid.missing(code, setOf(PHOTO_NUTRITION)).isEmpty())
        assertEquals(listOf("A valid barcode (go back and scan it)"), valid.missing("8851959132013", setOf(PHOTO_NUTRITION))) // bad check digit
        assertTrue(valid.missing(null, setOf(PHOTO_NUTRITION)).isNotEmpty())
    }

    @Test fun perServingNeedsAServingSize() {
        val f = valid.copy(basis = OffBasis.PER_SERVING)
        assertEquals(listOf("Serving size, like 30 g"), f.problems())
        assertEquals(listOf("Serving size, like 30 g"), f.copy(servingSize = "30").problems()) // no unit
        assertEquals(listOf("Serving size, like 30 g"), f.copy(servingSize = "2 cups").problems())
        assertTrue(f.copy(servingSize = "30 g").problems().isEmpty())
        assertTrue(valid.problems().isEmpty()) // per 100 g: a serving size is not needed
    }

    @Test fun amountsAndNumbersAreChecked() {
        assertEquals("330 g", parseAmount("330g")?.text())
        assertEquals("1.5 l", parseAmount("1,5 L")?.text())
        assertNull(parseAmount("0 g")); assertNull(parseAmount("g")); assertNull(parseAmount("12 bottles"))
        assertTrue(valid.copy(protein = "").problems().contains("Protein"))
        assertTrue(valid.copy(sugars = "1.2.3").problems().contains("Sugars (not a number)"))
        assertTrue(valid.copy(sugars = "").problems().isEmpty()) // optional
        assertTrue(valid.copy(carbs = "120").problems().any { it.startsWith("Carbs") })
        assertTrue(valid.copy(kcal = "1200").problems().any { it.startsWith("Calories") })
        assertTrue(valid.copy(basis = OffBasis.PER_SERVING, servingSize = "250 ml", kcal = "1200", carbs = "120").problems().isEmpty()) // limits only for 100 g
    }

    @Test fun formMapsToOffProduct() {
        val o = valid.copy(quantity = "330g", brands = " Sample Brand ,, Other", sugars = "3.5", sodiumMg = "400", ingredients = " flour, salt ", categories = "").toOffProduct(code)!!
        assertEquals(OffProduct(code, "Sample Crackers", "Sample Brand, Other", "330 g", OffBasis.PER_100G, null, 450.0, 8.0, 70.0, 15.0,
            sugars = 3.5, sodiumMg = 400.0, ingredients = "flour, salt"), o)
        assertNull(valid.copy(name = " ").toOffProduct(code))
        assertNull(valid.toOffProduct("123"))
        assertEquals("30 g", valid.copy(basis = OffBasis.PER_SERVING, servingSize = "30g").toOffProduct(code)!!.servingSize)
    }

    @Test fun labelReadFillsTheForm() {
        val per100 = Nutrients(450.0, 8.0, 70.0, 15.0, 3.5, null, 400.0)
        val f = ContributeForm().withLabel(Product(code, "Sample Crackers", "Sample Brand", per100, per100.copy(kcal = 135.0), 30.0, 330.0))
        assertEquals("Sample Crackers", f.name); assertEquals("Sample Brand", f.brands); assertEquals("330 g", f.quantity)
        assertEquals(OffBasis.PER_100G, f.basis); assertEquals("30 g", f.servingSize)
        assertEquals(listOf("450", "8", "70", "15", "3.5", "", "400"), listOf(f.kcal, f.protein, f.carbs, f.fat, f.sugars, f.fiber, f.sodiumMg))
        // typed name and brand are kept; values are replaced
        val kept = valid.withLabel(Product(code, "Other", "Other", per100, null, null, null))
        assertEquals("Sample Crackers", kept.name); assertEquals("Sample Brand, Other", kept.brands); assertEquals("330 g", kept.quantity)
    }

    @Test fun labelWithOnlyServingValuesSwitchesToPerServing() {
        val f = ContributeForm().withLabel(Product(code, "Packaged food", null, null, Nutrients(120.0, 2.0, 20.0, 4.0), null, null))
        assertEquals(OffBasis.PER_SERVING, f.basis); assertEquals("", f.name); assertEquals("120", f.kcal)
        assertTrue(f.problems().contains("Serving size, like 30 g")) // the user has to type it
        assertEquals(ContributeForm(), ContributeForm().withLabel(Product(code, "x", null, null, null, null, null))) // nothing read: unchanged
    }

    @Test fun contributedProductIsLoggedAsOneServing() {
        val perServing = valid.copy(basis = OffBasis.PER_SERVING, servingSize = "30 g", kcal = "135").toOffProduct(code)!!.toFoodItem()
        assertEquals(30.0, perServing.grams, 0.001); assertEquals(135.0, perServing.nutrients.kcal, 0.001)
        assertEquals("Sample Brand Sample Crackers", perServing.name)
        val per100 = valid.toOffProduct(code)!!.toFoodItem() // no serving: the 330 g pack, scaled from per 100 g
        assertEquals(330.0, per100.grams, 0.001); assertEquals(1485.0, per100.nutrients.kcal, 0.001)
        val big = valid.copy(quantity = "2 l").toOffProduct(code)!!.toFoodItem()
        assertEquals(100.0, big.grams, 0.001) // a pack over 1000 g: 100 g
    }

    @Test fun loginHelpers() {
        assertNull(offLoginProblem("sample_user", "secret"))
        assertTrue(offLoginProblem("", "secret") != null && offLoginProblem("a", "") != null)
        assertTrue(offLoginProblem("someone@example.org", "secret")!!.contains("not your email"))
        assertTrue(looksLikeLoginProblem("no user credentials")); assertTrue(looksLikeLoginProblem("Wrong password"))
        assertFalse(looksLikeLoginProblem("Edit against edit rules"))
    }

    @Test fun submitSendsTheMappedProductAndPhotos() = runTest {
        val api = FakeOff()
        val account = OffAccount("sample_user", "secret")
        val r = submitContribution(api, account, code, valid, photos + (PHOTO_FRONT to byteArrayOf(4)) + ("other" to byteArrayOf(5)))
        assertEquals(OffResult.Ok, r)
        assertEquals(1, api.calls); assertEquals(account, api.account); assertEquals(valid.toOffProduct(code), api.product)
        assertEquals(setOf(PHOTO_NUTRITION, PHOTO_FRONT), api.photos.keys)
    }

    @Test fun submitRefusesBadInputWithoutCallingOff() = runTest {
        val api = FakeOff()
        val account = OffAccount("sample_user", "secret")
        assertTrue(submitContribution(api, null, code, valid, photos) is OffResult.Rejected)
        assertTrue(submitContribution(api, account, code, valid.copy(name = ""), photos) is OffResult.Rejected)
        assertTrue(submitContribution(api, account, code, valid, emptyMap()) is OffResult.Rejected)
        assertTrue(submitContribution(api, account, null, valid, photos) is OffResult.Rejected)
        assertEquals(0, api.calls)
    }

    @Test fun submitPassesOffAnswersThroughAndTurnsCrashesIntoNetworkErrors() = runTest {
        val account = OffAccount("sample_user", "secret")
        assertEquals(OffResult.Rejected("no user credentials"), submitContribution(FakeOff(OffResult.Rejected("no user credentials")), account, code, valid, photos))
        assertEquals(OffResult.Network("offline"), submitContribution(FakeOff(OffResult.Network("offline")), account, code, valid, photos))
        assertEquals(OffResult.Network("boom"), submitContribution(FakeOff(throwError = RuntimeException("boom")), account, code, valid, photos))
    }
}
