package app.platelog.data

// Shared contract for contributing a product to Open Food Facts (OFF). The client (OffClient.kt) and the screen
// (ui/ContributeScreen.kt) are written against these types by different people, so change them only together.

/** The user's own Open Food Facts login. OFF has no anonymous writes; the app never ships a shared account. */
data class OffAccount(val user: String, val password: String)

/** Which column of the label the nutrition values come from. */
enum class OffBasis(val param: String) { PER_100G("100g"), PER_SERVING("serving") }

/** A product to create or complete on OFF. Strings are as typed by the user; the client validates and encodes them. */
data class OffProduct(
    val code: String, // normalized GTIN (8/12/13/14 digits)
    val name: String, // required
    val brands: String, // required (comma separated)
    val quantity: String, // required, with unit, e.g. "330 g" or "1 L"
    val basis: OffBasis, // required
    val servingSize: String? = null, // required when basis is PER_SERVING, e.g. "30 g"
    val kcal: Double, // required, for the chosen basis
    val protein: Double, // required (g)
    val carbs: Double, // required (g)
    val fat: Double, // required (g)
    val sugars: Double? = null, // optional (g)
    val fiber: Double? = null, // optional (g)
    val saturatedFat: Double? = null, // optional (g)
    val sodiumMg: Double? = null, // optional (mg)
    val ingredients: String? = null, // optional text
    val categories: String? = null, // optional, comma separated
)

/** Photos by OFF image field: "front", "nutrition", "ingredients". JPEG bytes. */
typealias OffPhotos = Map<String, ByteArray>

sealed interface OffResult {
    data object Ok : OffResult
    /** OFF answered but refused (bad login, invalid field...). [message] is safe to show the user. */
    data class Rejected(val message: String) : OffResult
    /** Nothing reached OFF (offline, timeout, server error). The user can retry. */
    data class Network(val message: String) : OffResult
}

interface OffApi {
    /** Creates or updates the product, then uploads the photos. Blocking-free (suspend). */
    suspend fun submit(account: OffAccount, product: OffProduct, photos: OffPhotos): OffResult
}
