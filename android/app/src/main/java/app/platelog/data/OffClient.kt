package app.platelog.data

import app.platelog.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Writes products to Open Food Facts with the legacy form endpoints (the v3 API cannot store nutrition yet; see
 * docs/OFF-RESEARCH.md). [baseUrl] is a parameter so a test can point it at a local fake server.
 * The password only ever goes into the request body; it is never logged or put in a result message.
 */
class OffClient(
    private val baseUrl: String = PRODUCTION,
    private val appVersion: String = BuildConfig.VERSION_NAME,
) : OffApi {

    override suspend fun submit(account: OffAccount, product: OffProduct, photos: OffPhotos): OffResult =
        withContext(Dispatchers.IO) {
            val result = run(account, product, photos)
            // Defence in depth: a server that echoed the password must not leak it into the UI.
            if (account.password.isEmpty()) result else when (result) {
                is OffResult.Rejected -> OffResult.Rejected(result.message.replace(account.password, "***"))
                is OffResult.Network -> OffResult.Network(result.message.replace(account.password, "***"))
                OffResult.Ok -> result
            }
        }

    private fun run(account: OffAccount, product: OffProduct, photos: OffPhotos): OffResult {
        validate(account, product, photos)?.let { return OffResult.Rejected(it) }
        try {
            val form = buildProductForm(account, product, appVersion).joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
            val (status, body) = post("/cgi/product_jqm2.pl", "application/x-www-form-urlencoded; charset=UTF-8", form.toByteArray(Charsets.UTF_8))
            parseReply(status, body).let { if (it != OffResult.Ok) return it }

            for ((field, bytes) in photos) {
                val boundary = "----Kalculator" + UUID.randomUUID().toString().replace("-", "")
                val payload = buildMultipart(boundary, buildPhotoFields(account, product.code, field), "imgupload_$field", "$field.jpg", bytes)
                val (s, b) = try {
                    post("/cgi/product_image_upload.pl", "multipart/form-data; boundary=$boundary", payload)
                } catch (e: IOException) {
                    return OffResult.Network("The product data was saved, but the $field photo was not uploaded (${e.javaClass.simpleName}). Try again.")
                }
                val r = parseImageReply(s, b)
                if (r is OffResult.Rejected) return OffResult.Rejected("The product data was saved, but the $field photo was not accepted: ${r.message}")
                if (r is OffResult.Network) return OffResult.Network("The product data was saved, but the $field photo was not uploaded: ${r.message}")
            }
            return OffResult.Ok
        } catch (e: IOException) {
            return OffResult.Network("Could not reach Open Food Facts (${e.javaClass.simpleName}). Check the connection and try again.")
        }
    }

    private fun post(path: String, contentType: String, body: ByteArray): Pair<Int, String> {
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.doOutput = true
            c.setRequestProperty("User-Agent", userAgent(appVersion))
            c.setRequestProperty("Content-Type", contentType)
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            val text = ((if (code >= 400) c.errorStream else c.inputStream) ?: return code to "")
                .use { it.readBytes().toString(Charsets.UTF_8) }
            return code to text
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val PRODUCTION = "https://world.openfoodfacts.org"
        private const val LOGIN_MESSAGE = "Open Food Facts did not accept this username and password."
        private val IMAGE_FIELDS = setOf("front", "nutrition", "ingredients")

        fun userAgent(appVersion: String) =
            "Kalculator/$appVersion (open-source Android app; https://github.com/Thymetimeless/kalculator)"

        /** "th" when the text has Thai letters, else "en": names are sent in their original language, not translated. */
        fun languageOf(text: String) = if (text.any { it in '฀'..'๿' }) "th" else "en"

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        private fun num(d: Double) = d.toBigDecimal().stripTrailingZeros().toPlainString()

        /** A message saying why the input must not be sent, or null when it is fine. */
        fun validate(account: OffAccount, p: OffProduct, photos: OffPhotos): String? {
            if (account.user.isBlank() || account.password.isEmpty()) return "Enter your Open Food Facts username and password."
            if (!Gtin.isValid(p.code)) return "The barcode is not valid."
            if (p.name.isBlank()) return "Enter the product name."
            if (p.brands.isBlank()) return "Enter the brand."
            if (p.quantity.isBlank()) return "Enter the package size, for example 330 g."
            if (p.basis == OffBasis.PER_SERVING && p.servingSize.isNullOrBlank()) return "Enter the serving size, for example 30 g."
            val numbers = listOf(p.kcal, p.protein, p.carbs, p.fat) + listOfNotNull(p.sugars, p.fiber, p.saturatedFat, p.sodiumMg)
            if (numbers.any { !it.isFinite() || it < 0 }) return "Nutrition values must be numbers that are not negative."
            photos.forEach { (field, bytes) ->
                if (field !in IMAGE_FIELDS) return "Unknown photo type: $field."
                if (bytes.isEmpty()) return "The $field photo is empty."
            }
            return null
        }

        /** Form fields for product_jqm2.pl, in the order sent. Values are raw; the caller URL-encodes them. */
        fun buildProductForm(account: OffAccount, p: OffProduct, appVersion: String): List<Pair<String, String>> = buildList {
            add("code" to p.code)
            // The product name keeps the language it was entered in; OFF needs the language to file it correctly.
            languageOf(p.name).let { add("lc" to it); add("lang" to it) }
            add("user_id" to account.user.trim())
            add("password" to account.password)
            add("product_name" to p.name.trim())
            add("brands" to p.brands.trim())
            add("quantity" to p.quantity.trim())
            p.categories?.takeIf { it.isNotBlank() }?.let { add("categories" to it.trim()) }
            p.ingredients?.takeIf { it.isNotBlank() }?.let { add("ingredients_text" to it.trim()) }
            add("nutrition_data_per" to p.basis.param)
            p.servingSize?.takeIf { it.isNotBlank() }?.let { add("serving_size" to it.trim()) }
            add("nutriment_energy-kcal" to num(p.kcal))
            add("nutriment_energy-kcal_unit" to "kcal")
            add("nutriment_proteins" to num(p.protein))
            add("nutriment_carbohydrates" to num(p.carbs))
            add("nutriment_fat" to num(p.fat))
            p.sugars?.let { add("nutriment_sugars" to num(it)) }
            p.fiber?.let { add("nutriment_fiber" to num(it)) }
            p.saturatedFat?.let { add("nutriment_saturated-fat" to num(it)) }
            // The value is in mg, so the unit says so; OFF converts to its stored grams.
            p.sodiumMg?.let { add("nutriment_sodium" to num(it)); add("nutriment_sodium_unit" to "mg") }
            add("app_name" to "Kalculator")
            add("app_version" to appVersion)
            add("comment" to "Added with Kalculator $appVersion")
        }

        fun buildPhotoFields(account: OffAccount, code: String, imageField: String): List<Pair<String, String>> = listOf(
            "code" to code, "user_id" to account.user.trim(), "password" to account.password, "imagefield" to imageField,
        )

        /** multipart/form-data body: text [fields] then one JPEG part named [fileField]. */
        fun buildMultipart(boundary: String, fields: List<Pair<String, String>>, fileField: String, fileName: String, jpeg: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(jpeg.size + 1024)
            fun text(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
            for ((k, v) in fields) {
                text("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n")
                text(v)
                text("\r\n")
            }
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$fileField\"; filename=\"$fileName\"\r\nContent-Type: image/jpeg\r\n\r\n")
            out.write(jpeg)
            text("\r\n--$boundary--\r\n")
            return out.toByteArray()
        }

        /** Reads the answer of product_jqm2.pl. OFF answers 200 even when it refuses, so the JSON decides. */
        fun parseReply(status: Int, body: String): OffResult {
            httpFailure(status)?.let { return it }
            val json = try { JSONObject(body) } catch (e: JSONException) { return OffResult.Rejected("Open Food Facts sent an answer the app could not read.") }
            if (json.optInt("status", 0) == 1) return OffResult.Ok
            return OffResult.Rejected(refusal(json))
        }

        /** Reads the answer of product_image_upload.pl: "status":"status ok" on success. */
        fun parseImageReply(status: Int, body: String): OffResult {
            httpFailure(status)?.let { return it }
            val json = try { JSONObject(body) } catch (e: JSONException) { return OffResult.Rejected("Open Food Facts sent an answer the app could not read.") }
            val s = json.opt("status")
            if (s == 1 || (s is String && s.equals("status ok", ignoreCase = true))) return OffResult.Ok
            return OffResult.Rejected(refusal(json).takeIf { json.has("status_verbose") || json.has("error") } ?: "Open Food Facts refused the photo.")
        }

        private fun httpFailure(status: Int): OffResult? = when {
            status >= 500 || status == 429 -> OffResult.Network("Open Food Facts is not available right now (HTTP $status). Try again later.")
            status == 401 || status == 403 -> OffResult.Rejected(LOGIN_MESSAGE)
            status !in 200..299 -> OffResult.Rejected("Open Food Facts refused the request (HTTP $status).")
            else -> null
        }

        private fun refusal(json: JSONObject): String {
            val detail = listOf("status_verbose", "error").mapNotNull { (json.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }.firstOrNull()
            val d = detail?.lowercase().orEmpty()
            return when {
                "credentials" in d || "password" in d || "invalid user" in d || "incorrect" in d -> LOGIN_MESSAGE
                detail != null -> "Open Food Facts said: ${detail.take(200)}"
                else -> "Open Food Facts did not accept the product."
            }
        }
    }
}
