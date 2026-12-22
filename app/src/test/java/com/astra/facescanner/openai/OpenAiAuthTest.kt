package com.astra.facescanner.openai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class OpenAiAuthTest {
    private val server = FakeOpenAi()
    private val store = MemoryStore()

    private fun auth(store: CredentialStore = this.store) = OpenAiAuth(store, server.url, server.apiBase)

    @After
    fun stop() = server.close()

    /** Runs a sign-in; [browser] plays the user and returns the query of the redirect back. */
    private fun signIn(
        auth: OpenAiAuth,
        clientId: String = "oaiapp_test",
        idToken: (nonce: String) -> String = { server.idToken(clientId, it) },
        scope: String = OpenAiAuth.SCOPES,
        browser: (params: Map<String, String>) -> String = { "code=abc&client_id=$clientId&state=${it["state"]}" },
    ): Pair<Map<String, String>, ChatGptSession> {
        val attempt = auth.prepareSignIn()
        val params = parseQuery(attempt.authorizationUrl.substringAfter('?'))
        server.handler = { request ->
            if (request.path != "/token") {
                null
            } else {
                val form = request.form()
                assertEquals("authorization_code", form["grant_type"])
                assertEquals(clientId, form["client_id"])
                assertEquals("abc", form["code"])
                assertEquals(params["redirect_uri"], form["redirect_uri"])
                assertEquals(server.apiBase, form["resource"])
                val digest = MessageDigest.getInstance("SHA-256").digest(form.getValue("code_verifier").toByteArray())
                assertEquals(params["code_challenge"], FakeOpenAi.base64(digest))
                server.tokens("access-1", "refresh-1", idToken(params.getValue("nonce")), scope)
            }
        }
        val result = CompletableFuture<ChatGptSession>()
        thread {
            try {
                result.complete(attempt.await(timeoutMs = 10_000))
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        assertEquals(200, get(params.getValue("redirect_uri") + "?" + browser(params)))
        return try {
            params to result.get(15, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause!!
        }
    }

    private fun get(url: String): Int = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 5_000
        readTimeout = 5_000
        try {
            responseCode
        } finally {
            disconnect()
        }
    }

    private fun failure(block: () -> Unit): String {
        try {
            block()
        } catch (e: AuthException) {
            return e.code
        }
        fail("expected AuthException")
        return ""
    }

    @Test
    fun firstSignInRegistersTheAppAndStoresPlanTokens() {
        val (params, session) = signIn(auth())

        assertEquals("dynamic_agent_client", params["client_id"])
        assertEquals(OpenAiAuth.APP_NAME, params["agent_name_hint"])
        assertEquals("code", params["response_type"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals(OpenAiAuth.SCOPES, params["scope"])
        assertEquals(server.apiBase, params["resource"])
        assertTrue(params.getValue("ext_agent_host_id").startsWith("urn:uuid:"))
        assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback").matches(params.getValue("redirect_uri")))

        assertEquals("oaiapp_test", session.clientId)
        assertEquals("user@example.com", session.email)
        assertTrue(session.planUsage)
        assertEquals(session, store.load().chatGpt)
        assertEquals(Connection.CHATGPT_PLAN, store.load().connection)
        assertEquals("access-1", auth().planAccessToken())
    }

    @Test
    fun aStrayRequestDoesNotUseUpTheSignIn() {
        val (_, session) = signIn(auth()) { params ->
            assertEquals(400, get(params.getValue("redirect_uri") + "?code=abc&state=wrong"))
            "code=abc&client_id=oaiapp_test&state=${params["state"]}"
        }
        assertTrue(session.planUsage)
    }

    @Test
    fun laterSignInReusesTheRegisteredClient() {
        signIn(auth())
        auth().signOut()

        val (params, session) = signIn(auth()) { "code=abc&state=${it["state"]}" }

        assertEquals("oaiapp_test", params["client_id"])
        assertNull(params["agent_name_hint"])
        assertNull(params["id_token_hint"])
        assertEquals("user@example.com", params["login_hint"])
        assertTrue(session.planUsage)
    }

    @Test
    fun signInWithoutThePlanScopeIsNotAConnection() {
        val (_, session) = signIn(auth(), scope = "openid profile email offline_access")
        assertTrue(session.signedIn)
        assertFalse(session.planUsage)
        assertEquals(Connection.NONE, store.load().connection)

        val retry = auth().prepareSignIn()
        assertEquals("consent", parseQuery(retry.authorizationUrl.substringAfter('?'))["prompt"])
        retry.cancel()
    }

    @Test
    fun refusedConsentDoesNotSignIn() {
        val code = failure { signIn(auth()) { "error=access_denied&state=${it["state"]}" } }
        assertEquals("access_denied", code)
        assertNull(store.load().chatGpt)
    }

    @Test
    fun cancellingStopsTheWait() {
        val attempt = auth().prepareSignIn()
        thread {
            Thread.sleep(200)
            attempt.cancel()
        }
        assertEquals("cancelled", failure { attempt.await(timeoutMs = 10_000) })
    }

    @Test
    fun forgedIdentityTokensAreRejected() {
        val otherKey = FakeOpenAi.newKey()
        assertEquals("invalid_id_token", failure {
            signIn(auth(MemoryStore()), idToken = { server.idToken("oaiapp_test", it, otherKey) })
        })
        assertEquals("invalid_id_token", failure {
            signIn(auth(MemoryStore()), idToken = { server.idToken("oaiapp_other", it) })
        })
        assertEquals("invalid_id_token", failure {
            signIn(auth(MemoryStore()), idToken = { server.idToken("oaiapp_test", "another-nonce") })
        })
    }

    private fun expiredSession() = ChatGptSession(
        clientId = "oaiapp_test",
        subject = "user-1",
        idToken = "old-id-token",
        accessToken = "old-access",
        refreshToken = "old-refresh",
        expiresAt = System.currentTimeMillis() - 1_000,
        scopes = setOf(ChatGptSession.PLAN_SCOPE),
    )

    @Test
    fun expiredAccessTokenIsRefreshedAndRotated() {
        store.save(AccountData(chatGpt = expiredSession()))
        server.handler = { request ->
            if (request.path != "/token") {
                null
            } else {
                assertEquals("refresh_token", request.form()["grant_type"])
                assertEquals("old-refresh", request.form()["refresh_token"])
                assertNull(request.form()["scope"])
                // A refresh may omit the scope when it has not changed.
                server.tokens("new-access", "new-refresh", null, scope = null)
            }
        }

        assertEquals("new-access", auth().planAccessToken())
        assertEquals("new-access", auth().planAccessToken())

        assertEquals("new-refresh", store.load().chatGpt!!.refreshToken)
        assertTrue(store.load().chatGpt!!.planUsage)
        assertEquals(1, server.requests.count { it.path == "/token" })
    }

    @Test
    fun aDeadRefreshTokenEndsTheSessionButKeepsTheRegistration() {
        store.save(AccountData(chatGpt = expiredSession()))
        server.handler = { if (it.path == "/token") Response(400, """{"error":"invalid_grant"}""") else null }

        assertEquals("reauth_required", failure { auth().planAccessToken() })

        val session = store.load().chatGpt!!
        assertFalse(session.signedIn)
        assertNull(session.refreshToken)
        assertEquals("oaiapp_test", session.clientId)
    }

    @Test
    fun aTemporaryRefreshErrorKeepsTheSession() {
        store.save(AccountData(chatGpt = expiredSession()))
        server.handler = { if (it.path == "/token") Response(503, "busy") else null }

        assertNotEquals("reauth_required", failure { auth().planAccessToken() })
        assertEquals("old-refresh", store.load().chatGpt!!.refreshToken)
    }

    @Test
    fun signOutRevokesTheRefreshToken() {
        signIn(auth())
        server.handler = { if (it.path == "/revoke") Response(200, "") else null }

        assertTrue(auth().signOut())

        val revocation = server.requests.single { it.path == "/revoke" }.form()
        assertEquals("refresh-1", revocation["token"])
        assertEquals("oaiapp_test", revocation["client_id"])
        assertNull(store.load().chatGpt!!.accessToken)
        assertNull(store.load().chatGpt!!.refreshToken)
        assertNull(store.load().chatGpt!!.idToken)
    }

    @Test
    fun planModelListIsRead() {
        signIn(auth())
        server.handler = {
            if (it.path == "/v1/models") {
                Response(200, """{"models":[{"slug":"gpt-6.3-astra","display_name":"Astra","visibility":"list"}]}""")
            } else {
                null
            }
        }
        assertEquals(true, auth().planOffersModel("gpt-6.3-astra"))
        assertEquals(false, auth().planOffersModel("another-model"))
    }
}
