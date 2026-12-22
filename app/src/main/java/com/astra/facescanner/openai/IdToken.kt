@file:OptIn(ExperimentalEncodingApi::class)

package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

// java.util.Base64 needs Android 8; the Kotlin one works on every supported version.
private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

internal fun encodeBase64Url(bytes: ByteArray): String = base64Url.encode(bytes).trimEnd('=')

internal fun decodeBase64Url(text: String): ByteArray = base64Url.decode(text)

internal data class Identity(val subject: String, val email: String?)

/** Checks the signature and claims of an OpenAI ID token (RS256 only). */
internal object IdToken {
    fun verify(
        token: String,
        keys: JSONArray,
        issuer: String,
        audience: String,
        nonce: String?,
        nowSeconds: Long,
    ): Identity {
        fun fail(reason: String): Nothing =
            throw AuthException("invalid_id_token", "Не удалось проверить вход ChatGPT ($reason).")

        val parts = token.split('.')
        if (parts.size != 3) fail("format")
        val header = segment(parts[0]) ?: fail("header")
        if (header.stringOrNull("alg") != "RS256") fail("alg")
        val kid = header.stringOrNull("kid")
        val key = (0 until keys.length()).map { keys.getJSONObject(it) }
            .firstOrNull { it.stringOrNull("kty") == "RSA" && (kid == null || it.stringOrNull("kid") == kid) }
            ?: fail("key")
        val verified = runCatching {
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(
                RSAPublicKeySpec(
                    BigInteger(1, decodeBase64Url(key.getString("n"))),
                    BigInteger(1, decodeBase64Url(key.getString("e"))),
                ),
            )
            Signature.getInstance("SHA256withRSA").run {
                initVerify(publicKey)
                update("${parts[0]}.${parts[1]}".toByteArray())
                verify(decodeBase64Url(parts[2]))
            }
        }.getOrDefault(false)
        if (!verified) fail("signature")

        val claims = segment(parts[1]) ?: fail("payload")
        if (claims.stringOrNull("iss") != issuer) fail("issuer")
        val audiences = when (val value = claims.opt("aud")) {
            is String -> listOf(value)
            is JSONArray -> (0 until value.length()).map { value.optString(it) }
            else -> emptyList()
        }
        if (audience !in audiences) fail("audience")
        val authorizedParty = claims.stringOrNull("azp")
        if ((authorizedParty != null || audiences.size > 1) && authorizedParty != audience) fail("azp")
        // One minute of tolerance for phones with a slightly wrong clock.
        if (claims.optLong("exp") <= nowSeconds - 60) fail("expired")
        if (!claims.has("iat")) fail("iat")
        if (nonce != null && claims.stringOrNull("nonce") != nonce) fail("nonce")
        val subject = claims.stringOrNull("sub")?.takeIf { it.isNotEmpty() } ?: fail("sub")
        return Identity(subject, claims.stringOrNull("email"))
    }

    private fun segment(value: String): JSONObject? =
        runCatching { JSONObject(String(decodeBase64Url(value))) }.getOrNull()
}
