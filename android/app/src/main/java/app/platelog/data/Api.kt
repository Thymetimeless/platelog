package app.platelog.data

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Result of asking the server who is signed in. */
sealed interface Me {
    data class SignedIn(val username: String) : Me
    data object SignedOut : Me
    data object Offline : Me
}

/**
 * HTTP client for the Kalculator server API (server/server.py). The session cookie from sign-in is the only
 * credential; the password is never stored. [base] ends with "/", for example https://host/platelog/.
 */
class Api(private val defaultBase: String, private val prefs: SharedPreferences) : Remote {
    /** The server this phone talks to: the one typed at sign-in, else the one built into the app (empty in public builds). */
    val server: String get() = prefs.getString(SERVER, null) ?: defaultBase
    private val base get() = server

    /** Switches server. The old server's session is dropped first, so it is never sent anywhere else. */
    fun useServer(url: String) {
        if (url != server) cookie = null
        prefs.edit().putString(SERVER, url).apply()
    }

    private var cookie: String?
        get() = prefs.getString(COOKIE, null)
        set(v) = prefs.edit().apply { if (v == null) remove(COOKIE) else putString(COOKIE, v) }.apply()

    val hasSession get() = cookie != null && server.isNotEmpty()

    private class Reply(val status: Int, val text: String, val setCookie: List<String>)

    private suspend fun call(method: String, path: String, body: String? = null, timeoutMs: Int = 20_000): Reply =
        withContext(Dispatchers.IO) {
            val conn = URL(base + "api/" + path).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = timeoutMs
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("X-PlateLog", "1") // the server's CSRF check for writes
                cookie?.let { conn.setRequestProperty("Cookie", "$COOKIE_NAME=$it") }
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                Reply(status, stream?.bufferedReader()?.use { it.readText() } ?: "", conn.headerFields["Set-Cookie"].orEmpty())
            } finally {
                conn.disconnect()
            }
        }

    private fun errorText(r: Reply) = runCatching { JSONObject(r.text).optString("error") }.getOrNull()?.ifEmpty { null }

    /** Signs in and keeps the session cookie. Throws with a message the screen can show. */
    suspend fun login(username: String, password: String): String {
        val r = try {
            call("POST", "login", JSONObject().put("username", username).put("password", password).toString())
        } catch (e: IOException) {
            throw IOException("Cannot reach the Kalculator server. Is Tailscale on?", e)
        }
        if (r.status != 200) throw IOException(errorText(r) ?: "Sign-in failed (${r.status})")
        cookie = r.setCookie.firstNotNullOfOrNull { Regex("$COOKIE_NAME=([^;]+)").find(it)?.groupValues?.get(1) }
            ?: throw IOException("The server did not start a session.")
        return JSONObject(r.text).optString("username", username)
    }

    suspend fun me(): Me {
        if (cookie == null) return Me.SignedOut
        return try {
            val r = call("GET", "me")
            when (r.status) {
                200 -> Me.SignedIn(JSONObject(r.text).optString("username"))
                401 -> Me.SignedOut.also { cookie = null }
                else -> Me.Offline
            }
        } catch (e: IOException) {
            Me.Offline
        }
    }

    suspend fun logout() {
        runCatching { call("POST", "logout") }
        cookie = null
    }

    /** Estimates a meal with the server's AI (POST /api/ai; the AI key stays on the server). Throws with a readable message. */
    suspend fun estimateMeal(images: List<String>, text: String): MealEstimate = MealAi.parse(ai(MealAi.request(images, text)))

    /** The search result that is the described food, or null when none is. */
    suspend fun pickMatch(description: String, food: String, candidates: List<Product>): Product? =
        candidates.getOrNull(ai(MealAi.matchRequest(description, food, candidates)).optInt("index", -1))

    /** Meal ideas for what is left today. */
    suspend fun mealIdeas(left: Nutrients): MealEstimate = MealAi.parse(ai(MealAi.ideasRequest(left)))

    /** Reads a nutrition label photo; null when no table was readable. */
    suspend fun readLabel(image: String, code: String): Product? = MealAi.parseLabel(ai(MealAi.labelRequest(image)), code)

    private suspend fun ai(body: JSONObject): JSONObject {
        val r = try {
            call("POST", "ai", body.toString(), timeoutMs = 180_000)
        } catch (e: IOException) {
            throw IOException("Cannot reach the Kalculator server (${e.message}). Is Tailscale on?", e)
        }
        if (r.status == 401) throw IOException("Your session has ended. Sign in again.")
        if (r.status != 200) {
            val msg = runCatching { JSONObject(r.text).let { it.optJSONObject("error")?.optString("message") ?: it.optString("error") } }.getOrNull()
            throw IOException("AI error ${r.status}: ${msg?.ifEmpty { null } ?: "no details"}")
        }
        val answer = MealAi.answerText(JSONObject(r.text))
        return runCatching { JSONObject(answer) }.getOrElse { throw IOException("The AI answer was not valid JSON. Try again.") }
    }

    override suspend fun send(op: Op): Int = try {
        call(op.method, op.path, op.body).status
    } catch (e: IOException) {
        -1
    }

    override suspend fun data(): JSONObject? = try {
        val r = call("GET", "data")
        if (r.status == 200) JSONObject(r.text) else null
    } catch (e: IOException) {
        null
    }

    companion object {
        private const val SERVER = "server"
        private const val COOKIE = "session"
        private const val COOKIE_NAME = "platelog_session"
    }
}
