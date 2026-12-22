package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject

/** Identity and tokens from "Sign in with ChatGPT". The client ID survives sign-out. */
data class ChatGptSession(
    val clientId: String,
    val subject: String? = null,
    val email: String? = null,
    val idToken: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAt: Long = 0,
    val earliestRefreshAt: Long = 0,
    val scopes: Set<String> = emptySet(),
) {
    val signedIn: Boolean get() = idToken != null
    val planUsage: Boolean get() = accessToken != null && PLAN_SCOPE in scopes

    fun signedOut() = ChatGptSession(clientId = clientId, subject = subject, email = email)

    companion object {
        const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    }
}

enum class Connection { CHATGPT_PLAN, API_KEY, NONE }

data class AccountData(
    val hostId: String? = null,
    val chatGpt: ChatGptSession? = null,
    val apiKey: String? = null,
    val preferApiKey: Boolean = false,
    val consentToSend: Boolean = false,
    val welcomeShown: Boolean = false,
    /** Start the hands-free narrator with the camera; null until the user has decided. */
    val narrate: Boolean? = null,
    val narrationConsent: Boolean = false,
    /** Read aloud with the phone's voice even when an API key could pay for OpenAI's. */
    val phoneVoiceOnly: Boolean = false,
    val phoneVoice: String? = null,
) {
    /** A saved API key is used only without a plan, or when the user switched to it. */
    val connection: Connection
        get() {
            val plan = chatGpt?.planUsage == true
            return when {
                apiKey != null && (preferApiKey || !plan) -> Connection.API_KEY
                plan -> Connection.CHATGPT_PLAN
                else -> Connection.NONE
            }
        }

    /** The key for OpenAI's voice; ChatGPT plan usage has no speech output. */
    val speechKey: String? get() = apiKey.takeUnless { phoneVoiceOnly }

    fun toJson(): JSONObject = JSONObject()
        .put("hostId", hostId)
        .put("apiKey", apiKey)
        .put("preferApiKey", preferApiKey)
        .put("consentToSend", consentToSend)
        .put("welcomeShown", welcomeShown)
        .put("narrate", narrate)
        .put("narrationConsent", narrationConsent)
        .put("phoneVoiceOnly", phoneVoiceOnly)
        .put("phoneVoice", phoneVoice)
        .put("chatGpt", chatGpt?.let {
            JSONObject()
                .put("clientId", it.clientId)
                .put("subject", it.subject)
                .put("email", it.email)
                .put("idToken", it.idToken)
                .put("accessToken", it.accessToken)
                .put("refreshToken", it.refreshToken)
                .put("expiresAt", it.expiresAt)
                .put("earliestRefreshAt", it.earliestRefreshAt)
                .put("scopes", JSONArray(it.scopes.toList()))
        })

    companion object {
        fun fromJson(json: JSONObject) = AccountData(
            hostId = json.stringOrNull("hostId"),
            apiKey = json.stringOrNull("apiKey"),
            preferApiKey = json.optBoolean("preferApiKey"),
            consentToSend = json.optBoolean("consentToSend"),
            welcomeShown = json.optBoolean("welcomeShown"),
            narrate = json.opt("narrate") as? Boolean,
            narrationConsent = json.optBoolean("narrationConsent"),
            phoneVoiceOnly = json.optBoolean("phoneVoiceOnly"),
            phoneVoice = json.stringOrNull("phoneVoice"),
            chatGpt = json.optJSONObject("chatGpt")?.let { session ->
                val scopes = session.optJSONArray("scopes") ?: JSONArray()
                ChatGptSession(
                    clientId = session.getString("clientId"),
                    subject = session.stringOrNull("subject"),
                    email = session.stringOrNull("email"),
                    idToken = session.stringOrNull("idToken"),
                    accessToken = session.stringOrNull("accessToken"),
                    refreshToken = session.stringOrNull("refreshToken"),
                    expiresAt = session.optLong("expiresAt"),
                    earliestRefreshAt = session.optLong("earliestRefreshAt"),
                    scopes = (0 until scopes.length()).map { scopes.getString(it) }.toSet(),
                )
            },
        )
    }
}

interface CredentialStore {
    fun load(): AccountData
    fun save(data: AccountData)
}

private val storeLock = Any()

/** Read-modify-write that is safe across the UI, network and sign-in threads. */
fun CredentialStore.update(change: (AccountData) -> AccountData): AccountData =
    synchronized(storeLock) { change(load()).also(::save) }

/** The value only if it really is a string (`optString` turns JSON null into "null"). */
internal fun JSONObject.stringOrNull(key: String): String? = opt(key) as? String
