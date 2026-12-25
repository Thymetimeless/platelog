package app.platelog

import app.platelog.data.FoodItem
import app.platelog.data.Gtin
import app.platelog.data.Nutrients
import app.platelog.data.Product
import app.platelog.data.MealAi
import app.platelog.data.OpenFoodFacts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodTest {
    @Test fun gtinMatchesWebAppRules() {
        assertEquals("8851959132012", Gtin.extract("8851959132012"))
        assertEquals("0036000291452", Gtin.extract("036000291452")) // UPC-A -> EAN-13
        assertEquals("8851959132012", Gtin.extract("]d2010885195913201217261231\u001d10ABC")) // GS1 DataMatrix
        assertEquals("8851959132012", Gtin.extract("https://id.gs1.org/01/08851959132012/10/ABC"))
        assertNull(Gtin.extract("8851959132013")) // bad check digit
        assertNull(Gtin.extract("https://example.com"))
    }

    @Test fun typedBarcodeIsValidatedAndNormalized() {
        assertEquals("8851959132012", Gtin.parseTyped(" 8851959132012 ").code)
        assertEquals("0036000291452", Gtin.parseTyped("036000291452").code) // UPC-A -> EAN-13
        assertTrue(Gtin.parseTyped("8851959132013").error!!.contains("last digit")) // bad check digit
        assertTrue(Gtin.parseTyped("88519").error!!.contains("5"))
        assertTrue(Gtin.parseTyped("8851959132O12").error!!.contains("digits only"))
        assertNull(Gtin.parseTyped("").code)
    }

    @Test fun openFoodFactsMatchReplacesNumbersAndSaysSo() {
        val item = FoodItem("Soy milk", 200.0, Nutrients(1.0, 1.0, 1.0, 1.0))
        val product = Product("8851959132012", "Soymilk", "Lactasoy", Nutrients(50.0, 3.0, 6.0, 2.0), null, null, null)
        val matched = MealAi.applyMatch(item, product)
        assertEquals("Soy milk", matched.name) // stays in the language the user typed
        assertEquals(100.0, matched.nutrients.kcal, 0.0)
        assertEquals(item, matched.estimate)
        assertEquals("8851959132012", matched.offCode) // links to the product's page
        assertTrue(matched.offNote!!.startsWith("Matched on Open Food Facts"))
        val none = MealAi.applyMatch(item, null)
        assertNull(none.estimate)
        assertTrue(none.offNote!!.startsWith("No match"))
    }

    @Test fun mealRequestCarriesImagesPromptAndSchema() {
        val body = MealAi.request(listOf("AAAA", "BBBB"), "less rice")
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals(3, parts.length())
        assertEquals("AAAA", parts.getJSONObject(0).getJSONObject("inline_data").getString("data"))
        val text = parts.getJSONObject(2).getString("text")
        assertTrue(text.contains("these 2 photos") && text.contains("The user adds: \"less rice\""))
        assertTrue(text.contains("Name a dish as ONE item")) // one combined dish, never rice and topping apart
        assertEquals("application/json", body.getJSONObject("generationConfig").getString("responseMimeType"))
    }

    @Test fun parsesAndCleansModelAnswer() {
        val response = JSONObject("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"hmm"},{"text":
            "{\"items\":[{\"name\":\"Khao man gai (chicken rice with soup and\",\"grams\":350.4,\"kcal\":600,\"protein_g\":30,\"carbs_g\":70,\"fat_g\":20,\"sugar_g\":2,\"fiber_g\":1,\"sodium_mg\":900,\"confidence\":\"HIGH\"},{\"name\":\"\",\"grams\":0,\"kcal\":0}],\"notes\":\"Typical plate\"}"}]}}]}""")
        val est = MealAi.parse(JSONObject(MealAi.answerText(response)))
        assertEquals(1, est.items.size)
        assertEquals("Khao man gai", est.items[0].name)
        assertEquals(350.0, est.items[0].grams, 0.0)
        assertEquals("high", est.items[0].confidence)
        assertEquals("Typical plate", est.notes)
    }

    @Test fun openFoodFactsProductScales() {
        val p = OpenFoodFacts.toProduct(JSONObject("""{"code":"8851959132012","product_name":"","product_name_th":"Milk","brands":"xx:CP-Meiji, Other",
            "nutriments":{"energy_100g":418.4,"proteins_100g":"3.2","salt_100g":0.25},"serving_quantity":200}"""), "8851959132012")
        assertEquals("CP-Meiji Milk", p.displayName())
        assertEquals(200.0, p.defaultGrams(), 0.0)
        val n = p.nutrientsFor(200.0)!!
        assertEquals(200.0, n.kcal, 0.01)
        assertEquals(6.4, n.protein, 0.01)
        assertEquals(200.0, n.sodium!!, 0.01)
    }

    @Test fun labelPerServingIsScaledTo100g() {
        val raw = JSONObject("""{"found":true,"name":"Soy milk","brand":"Lactasoy","basis":"per_serving","serving_g":250,"package_g":250,
            "kcal":120,"protein_g":5,"carbs_g":15,"fat_g":4,"sugar_g":null,"fiber_g":null,"sodium_mg":90}""")
        val p = MealAi.parseLabel(raw, "")!!
        assertEquals(48.0, p.per100!!.kcal, 0.01)
        assertEquals(250.0, p.defaultGrams(), 0.0)
        assertEquals(120.0, p.nutrientsFor(250.0)!!.kcal, 0.01)
        assertNull(MealAi.parseLabel(JSONObject("""{"found":false,"name":"","brand":""}"""), ""))
    }

    @Test fun thaiProductNameWins() {
        val p = OpenFoodFacts.toProduct(JSONObject("""{"code":"8851959132012","product_name":"Soy milk","product_name_th":"นมถั่วเหลือง"}"""), "8851959132012")
        assertEquals("นมถั่วเหลือง", p.name)
    }

    @Test fun searchResultBrandsAreAnArray() {
        val p = OpenFoodFacts.toProduct(JSONObject("""{"code":"8850267112143","product_name":"Lactasoy Soymilk","brands":["xx:Lactasoy","xx:other"],
            "nutriments":{"energy-kcal_100g":56.7}}"""), "8850267112143")
        assertEquals("Lactasoy", p.brand)
        assertEquals("Lactasoy Soymilk", p.displayName()) // brand not repeated
    }

    @Test fun searchEscapesLuceneOperators() {
        assertEquals("""milk \(uht\) and tea""", OpenFoodFacts.escapeLucene("milk (uht) AND tea"))
    }
}