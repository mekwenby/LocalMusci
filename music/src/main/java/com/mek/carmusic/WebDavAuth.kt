package com.mek.carmusic

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

internal data class DigestChallenge(
    val realm: String,
    val nonce: String,
    val opaque: String?,
    val qop: String?,
    val algorithm: String,
    val stale: Boolean,
)

/** Per-request authentication state. Credentials are only emitted after the server challenges. */
internal class WebDavAuthSession(private val credentials: WebDavCredentials) {
    private var basic: String? = null
    private var digest: DigestChallenge? = null
    private var nonceCount = 0L

    @Synchronized
    fun authorization(method: String, url: String): String? {
        basic?.let { return it }
        val challenge = digest ?: return null
        nonceCount++
        return digestHeader(challenge, method, url, nonceCount)
    }

    @Synchronized
    fun acceptChallenge(headers: List<String>): Boolean {
        if (!credentials.usesAuthentication) return false
        val parsed = headers.flatMap(::parseChallenges)
        val digestChallenge = parsed.filterIsInstance<DigestChallenge>()
            .firstOrNull { supportsAlgorithm(it.algorithm) }
        if (digestChallenge != null) {
            digest = digestChallenge
            basic = null
            nonceCount = 0L
            return true
        }
        if (parsed.any { it == BASIC_CHALLENGE }) {
            val raw = "${credentials.username}:${credentials.password}".toByteArray(Charsets.UTF_8)
            basic = "Basic " + Base64.getEncoder().encodeToString(raw)
            digest = null
            return true
        }
        return false
    }

    @Synchronized
    fun reset() {
        basic = null
        digest = null
        nonceCount = 0L
    }

    private fun digestHeader(challenge: DigestChallenge, method: String, url: String, nc: Long): String? {
        val algorithm = challenge.algorithm
        val hashName = if (algorithm.startsWith("SHA-256")) "SHA-256" else "MD5"
        val uri = WebDavUrl.requestTarget(url)
        val cnonce = randomCnonce()
        val ncValue = "%08x".format(Locale.ROOT, nc and 0xffffffffL)
        var ha1 = hash(hashName, "${credentials.username}:${challenge.realm}:${credentials.password}")
        if (algorithm.endsWith("-sess")) ha1 = hash(hashName, "$ha1:${challenge.nonce}:$cnonce")
        val ha2 = hash(hashName, "${method.uppercase(Locale.ROOT)}:$uri")
        val qop = challenge.qop
        val response = if (qop == "auth") {
            hash(hashName, "$ha1:${challenge.nonce}:$ncValue:$cnonce:$qop:$ha2")
        } else {
            hash(hashName, "$ha1:${challenge.nonce}:$ha2")
        }
        val fields = ArrayList<String>()
        fields += "username=\"${quote(credentials.username)}\""
        fields += "realm=\"${quote(challenge.realm)}\""
        fields += "nonce=\"${quote(challenge.nonce)}\""
        fields += "uri=\"${quote(uri)}\""
        fields += "algorithm=$algorithm"
        fields += "response=\"$response\""
        challenge.opaque?.let { fields += "opaque=\"${quote(it)}\"" }
        if (qop != null) {
            fields += "qop=$qop"
            fields += "nc=$ncValue"
            fields += "cnonce=\"$cnonce\""
        }
        return "Digest " + fields.joinToString(", ")
    }

    private fun supportsAlgorithm(algorithm: String): Boolean =
        algorithm in setOf("MD5", "MD5-SESS", "SHA-256", "SHA-256-SESS")

    private fun quote(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun randomCnonce(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }

    private fun hash(name: String, text: String): String =
        MessageDigest.getInstance(name).digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    private companion object {
        val random = SecureRandom()
        const val BASIC_CHALLENGE = "BASIC"
    }
}

private fun parseChallenges(header: String): List<Any> {
    val text = header.trim()
    if (text.startsWith("Basic", ignoreCase = true)) return listOf("BASIC")
    if (!text.startsWith("Digest", ignoreCase = true)) return emptyList()
    val params = parseAuthParams(text.substring("Digest".length).trim())
    val realm = params["realm"] ?: ""
    val nonce = params["nonce"] ?: return emptyList()
    val qopRaw = params["qop"]
    val qop = when {
        qopRaw == null -> null
        qopRaw.split(',').any { it.trim().equals("auth", ignoreCase = true) } -> "auth"
        else -> return emptyList()
    }
    val algorithm = (params["algorithm"] ?: "MD5").uppercase(Locale.ROOT)
    return listOf(
        DigestChallenge(
            realm = realm,
            nonce = nonce,
            opaque = params["opaque"],
            qop = qop,
            algorithm = algorithm,
            stale = params["stale"]?.equals("true", ignoreCase = true) == true,
        )
    )
}

private fun parseAuthParams(text: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    var i = 0
    fun skipSpacesAndCommas() {
        while (i < text.length && (text[i].isWhitespace() || text[i] == ',')) i++
    }
    while (i < text.length) {
        skipSpacesAndCommas()
        val keyStart = i
        while (i < text.length && text[i] != '=' && text[i] != ',') i++
        if (i >= text.length || text[i] != '=') break
        val key = text.substring(keyStart, i).trim().lowercase(Locale.ROOT)
        i++
        while (i < text.length && text[i].isWhitespace()) i++
        val value = StringBuilder()
        if (i < text.length && text[i] == '"') {
            i++
            var closed = false
            while (i < text.length) {
                val ch = text[i++]
                if (ch == '\\' && i < text.length) {
                    value.append(text[i++])
                } else if (ch == '"') {
                    closed = true
                    break
                } else value.append(ch)
            }
            if (!closed) break
        } else {
            while (i < text.length && text[i] != ',') value.append(text[i++])
        }
        if (key.isNotEmpty()) result[key] = value.toString().trim()
    }
    return result
}