package com.astra.facescanner.openai

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

class AuthException(val code: String, message: String) : Exception(message)

/**
 * "Sign in with ChatGPT" for open-source and locally run apps: OAuth with PKCE, a loopback
 * redirect and a client registered on first sign-in, so no secret or API key ships in the app.
 * https://developers.openai.com/siwc/token-sharing-open-source
 *
 * All calls block and must run off the main thread.
 */
class OpenAiAuth(
    private val store: CredentialStore,
    private val issuer: String = "https://auth.openai.com",
    private val apiBase: String = "https://api.openai.com/v1",
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Endpoints(
        val authorization: String,
        val token: String,
        val jwks: String,
        val revocation: String?,
    )

    private var endpoints: Endpoints? = null

    /** One browser sign-in: open [authorizationUrl], then call [await]. */
    inner class SignInAttempt internal constructor(
        val authorizationUrl: String,
        private val server: LoopbackServer,
        private val state: String,
        private val nonce: String,
        private val verifier: String,
        private val saved: ChatGptSession?,
    ) {
        fun await(timeoutMs: Long = 10 * 60_000L): ChatGptSession = server.use {
            finish(it.awaitCallback(state, timeoutMs), it.redirectUri, nonce, verifier, saved)
        }

        fun cancel() = server.close()
    }

    fun prepareSignIn(returnLink: String? = null): SignInAttempt {
        val authorization = discover().authorization
        val data = store.update {
            if (it.hostId != null) it else it.copy(hostId = "urn:uuid:${UUID.randomUUID()}")
        }
        val saved = data.chatGpt
        val state = randomToken()
        val nonce = randomToken()
        val verifier = randomToken()
        val server = LoopbackServer(returnLink)
        val params = linkedMapOf(
            "client_id" to (saved?.clientId ?: NEW_CLIENT),
            "response_type" to "code",
            "redirect_uri" to server.redirectUri,
            "scope" to SCOPES,
            "resource" to apiBase,
            "state" to state,
            "nonce" to nonce,
            "code_challenge_method" to "S256",
            "code_challenge" to challenge(verifier),
            "ext_agent_host_id" to data.hostId!!,
        )
        if (saved == null) params["agent_name_hint"] = APP_NAME
        // No id_token_hint: it would leave a token in the browser history.
        saved?.email?.let { params["login_hint"] = it }
        // Signed in earlier without plan access: ask for consent again.
        if (saved != null && saved.signedIn && !saved.planUsage) params["prompt"] = "consent"
        val url = "$authorization?${Http.query(params)}"
        return SignInAttempt(url, server, state, nonce, verifier, saved)
    }

    private fun finish(
        callback: Map<String, String>,
        redirectUri: String,
        nonce: String,
        verifier: String,
        saved: ChatGptSession?,
    ): ChatGptSession {
        callback["error"]?.let { error ->
            val message = if (error == "access_denied") "Вход отменён." else "OpenAI не выполнил вход ($error)."
            throw AuthException(error, message)
        }
        val code = callback["code"]
        val clientId = callback["client_id"] ?: saved?.clientId
        if (code.isNullOrEmpty() || clientId == null || clientId == NEW_CLIENT ||
            !CLIENT_ID.matches(clientId) || (saved != null && clientId != saved.clientId)
        ) {
            throw AuthException("registration_incomplete", "OpenAI не завершил регистрацию приложения. Попробуйте ещё раз.")
        }
        // Keep the issued ID even if the next step fails, so a retry does not register again.
        store.update { if (it.chatGpt?.clientId == clientId) it else it.copy(chatGpt = ChatGptSession(clientId)) }

        val token = requestToken(
            mapOf(
                "grant_type" to "authorization_code",
                "client_id" to clientId,
                "code" to code,
                "code_verifier" to verifier,
                "redirect_uri" to redirectUri,
                "resource" to apiBase,
            ),
        )
        val idToken = token.stringOrNull("id_token")
            ?: throw AuthException("invalid_id_token", "OpenAI не прислал подтверждение личности.")
        val identity = verify(idToken, clientId, nonce)
        if (saved?.subject != null && identity.subject != saved.subject) {
            throw AuthException("account_mismatch", "Это другой аккаунт ChatGPT. Выберите «Другой аккаунт ChatGPT» в настройках.")
        }
        val session = withTokens(ChatGptSession(clientId, identity.subject, identity.email, idToken), token, null)
        store.update { it.copy(chatGpt = session, preferApiKey = it.preferApiKey && !session.planUsage) }
        return session
    }

    /** A valid access token for plan usage, refreshed when it is about to expire. */
    fun planAccessToken(): String = synchronized(refreshLock) { currentAccessToken() }

    private fun currentAccessToken(): String {
        val session = store.load().chatGpt?.takeIf { it.planUsage }
            ?: throw AuthException("sign_in_required", "Войдите через ChatGPT ещё раз.")
        val current = session.accessToken!!
        val now = clock()
        if (session.expiresAt - now > 60_000) return current
        if (now < session.earliestRefreshAt && now < session.expiresAt) return current
        val refreshToken = session.refreshToken ?: throw expired(session)
        val token = try {
            requestToken(
                mapOf(
                    "grant_type" to "refresh_token",
                    "client_id" to session.clientId,
                    "refresh_token" to refreshToken,
                    "resource" to apiBase,
                ),
            )
        } catch (e: AuthException) {
            throw if (e.code in DEAD_REFRESH_TOKEN) expired(session) else e
        }
        var refreshed = withTokens(session, token, session.scopes)
        // Refresh tokens rotate: save the new one before anything else can fail.
        store.update { it.copy(chatGpt = refreshed) }
        token.stringOrNull("id_token")?.let { idToken ->
            val identity = verify(idToken, session.clientId, null)
            if (identity.subject != session.subject) throw expired(session)
            refreshed = refreshed.copy(idToken = idToken)
            store.update { it.copy(chatGpt = refreshed) }
        }
        return refreshed.accessToken ?: throw expired(session)
    }

    /** Revokes and forgets the tokens. False if OpenAI did not confirm the revocation. */
    fun signOut(): Boolean = synchronized(refreshLock) {
        val session = store.load().chatGpt
        val refreshToken = session?.refreshToken
        val revoked = refreshToken == null || runCatching {
            val url = discover().revocation
            url != null && Http.postForm(
                url,
                mapOf(
                    "token" to refreshToken,
                    "token_type_hint" to "refresh_token",
                    "client_id" to session.clientId,
                ),
            ).status == 200
        }.getOrDefault(false)
        store.update { it.copy(chatGpt = it.chatGpt?.signedOut()) }
        revoked
    }

    /** Whether the signed-in plan lists [model]; null if the list could not be read. */
    fun planOffersModel(model: String): Boolean? = runCatching {
        val result = Http.get("$apiBase/models", mapOf("Authorization" to "Bearer ${planAccessToken()}"))
        result.json()?.optJSONArray("models")?.let { models ->
            (0 until models.length()).any { models.getJSONObject(it).stringOrNull("slug") == model }
        }
    }.getOrNull()

    private fun expired(session: ChatGptSession): AuthException {
        store.update { it.copy(chatGpt = session.signedOut()) }
        return AuthException("reauth_required", "Вход в ChatGPT истёк. Войдите ещё раз.")
    }

    private fun withTokens(base: ChatGptSession, token: JSONObject, previousScopes: Set<String>?): ChatGptSession {
        val invalid = AuthException("invalid_token_response", "OpenAI прислал неполный ответ на вход.")
        val scopes = token.stringOrNull("scope")?.split(' ')?.filter { it.isNotEmpty() }?.toSet()
            ?: previousScopes ?: throw invalid
        val access = token.stringOrNull("access_token")
        val lifetime = token.optLong("expires_in")
        if (access == null && ChatGptSession.PLAN_SCOPE in scopes) throw invalid
        if (access != null && lifetime <= 0) throw invalid
        val earliest = token.opt("earliest_refresh_at")?.toString()?.toLongOrNull() ?: 0L
        return base.copy(
            accessToken = access,
            refreshToken = token.stringOrNull("refresh_token") ?: base.refreshToken,
            expiresAt = if (access != null) clock() + lifetime * 1000 else 0,
            earliestRefreshAt = earliest * 1000,
            scopes = scopes,
        )
    }

    private fun requestToken(form: Map<String, String>): JSONObject {
        val result = Http.postForm(discover().token, form)
        val json = result.json()
        if (result.status != 200 || json == null) {
            val error = json?.opt("error")
            val code = (error as? JSONObject)?.stringOrNull("code") ?: error as? String ?: "http_${result.status}"
            throw AuthException(code, "OpenAI не выдал доступ ($code).")
        }
        return json
    }

    private fun verify(idToken: String, clientId: String, nonce: String?): Identity {
        val keys = Http.get(discover().jwks).json()?.optJSONArray("keys")
            ?: throw AuthException("jwks_unavailable", "Не удалось получить ключи OpenAI для проверки входа.")
        return IdToken.verify(idToken, keys, issuer, clientId, nonce, clock() / 1000)
    }

    @Synchronized
    private fun discover(): Endpoints = endpoints ?: run {
        val failed = AuthException("discovery_failed", "Не удалось получить настройки входа OpenAI.")
        val result = Http.get("$issuer/.well-known/openid-configuration")
        val json = result.json()
        if (result.status != 200 || json == null || json.stringOrNull("issuer") != issuer) throw failed
        fun optional(key: String) = json.stringOrNull(key)?.takeIf { it.startsWith("$issuer/") }
        Endpoints(
            authorization = optional("authorization_endpoint") ?: throw failed,
            token = optional("token_endpoint") ?: throw failed,
            jwks = optional("jwks_uri") ?: throw failed,
            revocation = optional("revocation_endpoint"),
        ).also { endpoints = it }
    }

    companion object {
        const val APP_NAME = "ASTRA 6.3 Face Scanner"
        const val SCOPES = "openid profile email offline_access resource.invoke ${ChatGptSession.PLAN_SCOPE}"
        private const val NEW_CLIENT = "dynamic_agent_client"
        private val CLIENT_ID = Regex("[A-Za-z0-9_-]{1,200}")
        private val DEAD_REFRESH_TOKEN = setOf(
            "invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused",
        )
        private val refreshLock = Any()

        internal fun randomToken(): String =
            encodeBase64Url(ByteArray(32).also { SecureRandom().nextBytes(it) })

        internal fun challenge(verifier: String): String =
            encodeBase64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
}
