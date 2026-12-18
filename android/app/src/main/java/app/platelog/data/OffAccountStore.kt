package app.platelog.data

import android.content.SharedPreferences

/**
 * The user's own Open Food Facts login, kept on this device only. It is sent nowhere except to Open Food Facts by OffClient.
 * shortcut: plain app-private prefs, move to Keystore-backed storage if the device threat model needs it
 */
class OffAccountStore(private val prefs: SharedPreferences) {
    fun get(): OffAccount? {
        val user = prefs.getString(USER, null)?.takeIf { it.isNotBlank() } ?: return null
        val password = prefs.getString(PASSWORD, null)?.takeIf { it.isNotEmpty() } ?: return null
        return OffAccount(user, password)
    }

    fun save(user: String, password: String) = prefs.edit().putString(USER, user.trim()).putString(PASSWORD, password).apply()

    fun clear() = prefs.edit().remove(USER).remove(PASSWORD).apply()

    companion object {
        const val USER = "off_user"
        const val PASSWORD = "off_password"
    }
}
