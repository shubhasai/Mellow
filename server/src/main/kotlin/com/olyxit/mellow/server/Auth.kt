package com.olyxit.mellow.server

import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.time.Duration
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Turns an `Authorization: Bearer …` token into a user id, or null when it is not valid. */
fun interface TokenVerifier {
    fun verify(token: String): String?

    /**
     * Whether [token], already accepted by [verify], belongs to a guest (an anonymous Firebase
     * user). Guests sync like anyone else but cannot upload photos.
     */
    fun isGuest(token: String): Boolean = false
}

/** Who a request comes from. */
data class VerifiedUser(val userId: String, val isGuest: Boolean)

/**
 * Verifies Firebase Auth ID tokens the documented way: RS256 signature against Google's published
 * certificates, plus audience, issuer, expiry and subject. It needs only the project id, so the
 * server can authenticate users without holding a service-account key.
 */
class FirebaseIdTokenVerifier(
    private val projectId: String,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    /** Signing keys by key id. Replaced in tests; production reads Google's certificates. */
    private val fetchKeys: () -> Map<String, PublicKey> = ::fetchGoogleKeys
) : TokenVerifier {
    private var keys: Map<String, PublicKey> = emptyMap()
    private var keysFetchedAt = 0L
    private var fetchFailedAt: Long? = null

    override fun verify(token: String): String? = runCatching {
        val parts = token.split(".")
        if (parts.size != 3) return null
        val header = decode(parts[0])
        val payload = decode(parts[1])
        if (header.text("alg") != "RS256") return null
        val key = keyFor(header.text("kid") ?: return null) ?: return null

        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(key)
        signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        if (!signature.verify(Base64.getUrlDecoder().decode(parts[2]))) return null

        val now = nowSeconds()
        val expires = payload["exp"]?.jsonPrimitive?.longOrNull ?: return null
        val issuedAt = payload["iat"]?.jsonPrimitive?.longOrNull ?: return null
        if (expires <= now || issuedAt > now + CLOCK_SKEW_SECONDS) return null
        if (payload.text("aud") != projectId) return null
        if (payload.text("iss") != "https://securetoken.google.com/$projectId") return null
        payload.text("sub")?.takeIf { it.isNotBlank() && it.length <= 128 }
    }.getOrNull()

    /** Reads the sign-in provider from the token's `firebase` claim. Only meaningful after [verify]. */
    override fun isGuest(token: String): Boolean = runCatching {
        val firebase = decode(token.split(".")[1])["firebase"]?.jsonObject
        firebase?.text("sign_in_provider") == "anonymous"
    }.getOrDefault(false)

    @Synchronized
    private fun keyFor(keyId: String): PublicKey? {
        val age = nowSeconds() - keysFetchedAt
        // An unknown key id usually means Google rotated its keys, so refetch, but not more than
        // once a minute: otherwise made-up key ids would turn every request into a fetch.
        if (age > CERTIFICATE_TTL_SECONDS || (keyId !in keys && age > UNKNOWN_KEY_REFETCH_SECONDS)) {
            // After a failed fetch, wait a little before the next one, so that while Google cannot
            // be reached each request is not held up by its own attempt.
            val failedAt = fetchFailedAt
            if (failedAt == null || nowSeconds() - failedAt >= FAILED_FETCH_RETRY_SECONDS) {
                runCatching(fetchKeys)
                    .onSuccess {
                        keys = it
                        keysFetchedAt = nowSeconds()
                        fetchFailedAt = null
                    }
                    .onFailure { fetchFailedAt = nowSeconds() }
            }
        }
        // While a refetch is failing the keys already held stay in use.
        return keys[keyId]
    }

    private fun decode(part: String): JsonObject =
        Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(part), Charsets.UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        private const val CERTIFICATE_TTL_SECONDS = 3600L
        private const val UNKNOWN_KEY_REFETCH_SECONDS = 60L
        private const val CLOCK_SKEW_SECONDS = 300L
        private const val FAILED_FETCH_RETRY_SECONDS = 30L
        private const val CONNECT_TIMEOUT_SECONDS = 5L
        private const val REQUEST_TIMEOUT_SECONDS = 10L
        private const val CERTIFICATES_URL = "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com"

        fun fetchGoogleKeys(): Map<String, PublicKey> {
            val factory = CertificateFactory.getInstance("X.509")
            return fetchGoogleCertificates().mapValues { (_, pem) -> factory.generateCertificate(ByteArrayInputStream(pem.toByteArray())).publicKey }
        }

        private fun fetchGoogleCertificates(): Map<String, String> {
            val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS)).build()
            val response = client.send(
                HttpRequest.newBuilder(URI.create(CERTIFICATES_URL)).timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS)).GET().build(),
                HttpResponse.BodyHandlers.ofString()
            )
            check(response.statusCode() == 200) { "Could not fetch Firebase certificates: HTTP ${response.statusCode()}" }
            return Json.parseToJsonElement(response.body()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }
    }
}
