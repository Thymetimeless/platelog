package app.platelog.data

import java.net.URI

// The two addresses a user can choose: their own server (diary and AI) and the GitHub repository updates come from.

const val DEFAULT_CHANNEL = "Thymetimeless/kalculator"

/** "host/platelog" or a full https URL -> "https://host/platelog/". Null when it is not a usable HTTPS address. */
fun normalizeServer(input: String): String? {
    val text = input.trim()
    if (text.isEmpty()) return null
    val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
    // Cleartext is off, and credentials or a query in the address are never wanted.
    if (!uri.scheme.equals("https", true) || uri.host == null || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
    val port = if (uri.port == -1) "" else ":${uri.port}"
    return "https://${uri.host.lowercase()}$port${(uri.rawPath ?: "").trimEnd('/')}/"
}

/** "owner/repo" (a pasted GitHub URL works too). Null for anything else, so updates only ever come from GitHub. */
fun normalizeChannel(input: String): String? {
    val text = input.trim().removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
    if (!Regex("""[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9._-]{1,100}""").matches(text)) return null
    return text.takeIf { it.substringAfter('/') !in listOf(".", "..") }
}

/** The files of a repository's newest release. */
fun releaseUrl(channel: String, file: String) = "https://github.com/$channel/releases/latest/download/$file"
