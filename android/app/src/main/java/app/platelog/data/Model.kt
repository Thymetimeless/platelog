package app.platelog.data

import org.json.JSONObject
import java.time.LocalDate

// Same JSON shapes as the web app and the server (src/nutrition.ts, src/store.ts), so all clients share one diary.

data class Nutrients(
    val kcal: Double,
    val protein: Double,
    val carbs: Double,
    val fat: Double,
    val sugar: Double? = null,
    val fiber: Double? = null,
    val sodium: Double? = null, // mg
) {
    operator fun plus(o: Nutrients) = Nutrients(kcal + o.kcal, protein + o.protein, carbs + o.carbs, fat + o.fat)

    fun toJson(): JSONObject = JSONObject().apply {
        put("kcal", kcal); put("protein", protein); put("carbs", carbs); put("fat", fat)
        sugar?.let { put("sugar", it) }; fiber?.let { put("fiber", it) }; sodium?.let { put("sodium", it) }
    }

    companion object {
        val ZERO = Nutrients(0.0, 0.0, 0.0, 0.0)

        fun from(o: JSONObject?): Nutrients? {
            if (o == null || !o.has("kcal")) return null
            fun opt(k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { it.isFinite() && it >= 0 } else null
            return Nutrients(opt("kcal") ?: return null, opt("protein") ?: 0.0, opt("carbs") ?: 0.0, opt("fat") ?: 0.0,
                opt("sugar"), opt("fiber"), opt("sodium"))
        }
    }
}

data class Entry(
    val id: String,
    val date: String, // local YYYY-MM-DD
    val time: String, // HH:MM
    val name: String,
    val grams: Double?,
    val nutrients: Nutrients,
    val source: String, // photo | barcode | label | text | search | manual
    val barcode: String? = null,
    val meal: String = "snack", // not shown any more; kept so stored data keeps the web app's shape
    val servings: Double? = null, // logged by the serving or plate instead of by weight
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("date", date); put("time", time); put("meal", meal); put("name", name)
        put("grams", grams ?: JSONObject.NULL); put("nutrients", nutrients.toJson()); put("source", source)
        barcode?.let { put("barcode", it) }
        servings?.let { put("servings", it) }
    }

    companion object {
        private val DATE = Regex("""^\d{4}-\d{2}-\d{2}$""")

        fun from(o: JSONObject): Entry? {
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
            val date = o.optString("date").takeIf { DATE.matches(it) } ?: return null
            val n = Nutrients.from(o.optJSONObject("nutrients")) ?: return null
            return Entry(
                id = id, date = date, time = o.optString("time").takeIf { it.matches(Regex("""^\d{2}:\d{2}$""")) } ?: "00:00",
                name = o.optString("name").ifEmpty { "Food" },
                grams = if (o.isNull("grams")) null else o.optDouble("grams").takeIf { it.isFinite() && it >= 0 },
                nutrients = n, source = o.optString("source").ifEmpty { "manual" },
                barcode = o.optString("barcode").takeIf { it.matches(Regex("""^\d{8,14}$""")) },
                meal = o.optString("meal").ifEmpty { "snack" },
                servings = o.optDouble("servings").takeIf { it.isFinite() && it > 0 },
            )
        }
    }
}

data class Goals(val kcal: Int = 2000, val carbs: Int = 210, val protein: Int = 150, val fat: Int = 62, val water: Int = 8) {
    fun toJson(): JSONObject = JSONObject().put("kcal", kcal).put("carbs", carbs).put("protein", protein).put("fat", fat).put("water", water)

    companion object {
        /** From the synced settings document; missing or bad fields fall back to the owner's defaults. */
        fun from(settings: JSONObject?): Goals {
            val g = settings?.optJSONObject("goals") ?: return Goals()
            fun int(k: String, def: Int, min: Int, max: Int) =
                if (g.has(k)) g.optDouble(k).takeIf { it.isFinite() }?.toInt()?.coerceIn(min, max) ?: def else def
            val d = Goals()
            return Goals(int("kcal", d.kcal, 800, 6000), int("carbs", d.carbs, 0, 1000), int("protein", d.protein, 0, 1000),
                int("fat", d.fat, 0, 1000), int("water", d.water, 1, 20))
        }
    }
}

/** A saved food (web app: store.ts Favorite). */
data class Favorite(val id: String, val name: String, val grams: Double?, val nutrients: Nutrients, val source: String, val barcode: String? = null, val servings: Double? = null) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("grams", grams ?: JSONObject.NULL)
        .put("nutrients", nutrients.toJson()).put("source", source).apply { barcode?.let { put("barcode", it) }; servings?.let { put("servings", it) } }

    companion object {
        fun from(o: JSONObject): Favorite? {
            val id = o.optString("id").ifEmpty { return null }
            val n = Nutrients.from(o.optJSONObject("nutrients")) ?: return null
            val grams = if (o.isNull("grams")) null else o.optDouble("grams").takeIf { it.isFinite() && it > 0 }
            return Favorite(id, o.optString("name").ifEmpty { "Food" }, grams, n, o.optString("source").ifEmpty { "manual" },
                o.optString("barcode").takeIf { it.matches(Regex("""^\d{8,14}$""")) },
                o.optDouble("servings").takeIf { it.isFinite() && it > 0 })
        }
    }
}

/** A body weight record (web app: store.ts WeightRecord), one per day. */
data class Weight(val date: String, val kg: Double) {
    fun toJson(): JSONObject = JSONObject().put("date", date).put("kg", kg)

    companion object {
        fun from(o: JSONObject): Weight? {
            val date = o.optString("date").takeIf { Regex("""^\d{4}-\d{2}-\d{2}$""").matches(it) } ?: return null
            val kg = o.optDouble("kg").takeIf { it.isFinite() && it in 20.0..400.0 } ?: return null
            return Weight(date, kg)
        }
    }
}

/** Consecutive days with at least one entry, ending today (or yesterday while today is still empty). */
fun streak(dates: Set<String>, today: LocalDate): Int {
    var d = if (today.toString() in dates) today else today.minusDays(1)
    var n = 0
    while (d.toString() in dates) {
        n++
        d = d.minusDays(1)
    }
    return n
}
