package com.astra.facescanner.openai

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AstraClientTest {
    private val server = FakeOpenAi()
    private val client = AstraClient(server.apiBase)
    private val partial = mutableListOf<String>()

    @After
    fun stop() = server.close()

    private fun stream(vararg events: String) {
        val body = events.joinToString("") { "event: x\ndata: $it\n\n" }
        server.handler = { Response(200, body, "text/event-stream") }
    }

    private fun describe(usingPlan: Boolean = true) = client.describe(
        "secret-token", usingPlan, byteArrayOf(1, 2, 3),
        AstraClient.Ask(live = false, spellAccent = false), partial::add,
    )

    private fun failure(usingPlan: Boolean = true): AstraException {
        try {
            describe(usingPlan)
        } catch (e: AstraException) {
            return e
        }
        fail("expected AstraException")
        throw AssertionError()
    }

    @Test
    fun sendsTheSnapshotToAstraAndReturnsTheStreamedAnswer() {
        stream(
            """{"type":"response.created"}""",
            """{"type":"response.output_text.delta","delta":"Вы "}""",
            """{"type":"response.output_text.delta","delta":"улыбаетесь."}""",
            """{"type":"response.completed"}""",
        )

        assertEquals("Вы улыбаетесь.", describe())
        assertEquals(listOf("Вы ", "Вы улыбаетесь."), partial)

        val request = server.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/v1/responses", request.path)
        assertEquals("Bearer secret-token", request.headers["authorization"])
        val body = JSONObject(request.body)
        assertEquals("gpt-6.3-astra", body.getString("model"))
        assertFalse(body.getBoolean("store"))
        assertTrue(body.getBoolean("stream"))
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        val message = body.getJSONArray("input").getJSONObject(0)
        assertEquals("user", message.getString("role"))
        val image = message.getJSONArray("content").getJSONObject(1)
        assertEquals("input_image", image.getString("type"))
        assertEquals("data:image/jpeg;base64,AQID", image.getString("image_url"))
        // ChatGPT plan usage rejects these.
        listOf("max_output_tokens", "temperature", "top_p", "truncation", "metadata", "user")
            .forEach { assertFalse(it, body.has(it)) }
    }

    @Test
    fun aFailureInsideTheStreamIsReported() {
        stream(
            """{"type":"response.output_text.delta","delta":"Вы"}""",
            """{"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}""",
        )
        assertEquals(AstraClient.USAGE_LIMIT, failure().code)
    }

    @Test
    fun aStreamThatStopsEarlyIsNotASuccess() {
        stream("""{"type":"response.output_text.delta","delta":"Вы"}""")
        assertEquals("stream_interrupted", failure().code)
    }

    @Test
    fun httpErrorsAreExplained() {
        server.handler = { Response(401, """{"error":{"code":"invalid_api_key","message":"secret-token"}}""") }
        val key = failure(usingPlan = false)
        assertEquals("invalid_api_key", key.code)
        assertTrue(key.message!!.contains("API-ключ"))
        assertFalse(key.message!!.contains("secret-token"))

        server.handler = { Response(403, """{"detail":{"code":"subscription_sharing_user_not_eligible"}}""") }
        assertTrue(failure().message!!.contains("Plus"))

        server.handler = { Response(503, "<html>down</html>", "text/html") }
        val down = failure()
        assertTrue(down.message!!.contains("503"))
        assertFalse(down.fatal) // worth another try

        server.handler = { Response(429, """{"error":{"code":"insufficient_quota"}}""") }
        assertTrue(failure(usingPlan = false).fatal)
    }

    @Test
    fun theAccentIsSpelledOutOnlyForAVoiceThatCannotAddIt() {
        fun instructions(live: Boolean, spellAccent: Boolean) =
            client.requestBody(byteArrayOf(1), AstraClient.Ask(live, spellAccent)).getString("instructions")

        assertTrue(instructions(live = true, spellAccent = true).contains("слюшай"))
        assertFalse(instructions(live = true, spellAccent = false).contains("слюшай"))
        assertTrue(instructions(live = true, spellAccent = false).contains("не больше 25 слов"))
        assertFalse(instructions(live = false, spellAccent = false).contains("не больше 25 слов"))
        // Whatever the style, the limits on what may be said about a person stay.
        assertTrue(instructions(live = true, spellAccent = true).contains("Не пытайся узнать, кто это"))
    }

    @Test
    fun aLiveRemarkIsToldWhatWasAlreadySaid() {
        fun question(earlier: List<String>) =
            client.requestBody(byteArrayOf(1), AstraClient.Ask(live = true, spellAccent = false, earlier = earlier))
                .getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0).getString("text")

        assertEquals("Что ты сейчас видишь?", question(emptyList()))
        assertTrue(question(listOf("Вах, улыбка!")).contains("«Вах, улыбка!»"))
    }

    @Test
    fun aSavedApiKeyIsUsedOnlyWithoutAPlanOrOnRequest() {
        val plan = ChatGptSession("id", accessToken = "a", scopes = setOf(ChatGptSession.PLAN_SCOPE))
        assertEquals(Connection.NONE, AccountData().connection)
        assertEquals(Connection.API_KEY, AccountData(apiKey = "sk-x").connection)
        assertEquals(Connection.CHATGPT_PLAN, AccountData(chatGpt = plan).connection)
        assertEquals(Connection.CHATGPT_PLAN, AccountData(chatGpt = plan, apiKey = "sk-x").connection)
        assertEquals(Connection.API_KEY, AccountData(chatGpt = plan, apiKey = "sk-x", preferApiKey = true).connection)
        assertEquals(Connection.API_KEY, AccountData(chatGpt = plan.signedOut(), apiKey = "sk-x").connection)
    }

    @Test
    fun accountDataSurvivesStorage() {
        val data = AccountData(
            hostId = "urn:uuid:1",
            chatGpt = ChatGptSession(
                "id", "user-1", "user@example.com", "id-token", "access", "refresh", 5, 6,
                setOf("openid", ChatGptSession.PLAN_SCOPE),
            ),
            apiKey = "sk-x",
            preferApiKey = true,
            consentToSend = true,
            welcomeShown = true,
            narrate = false,
            narrationConsent = true,
            phoneVoiceOnly = true,
            phoneVoice = "ru-ru-x-test",
        )
        assertEquals(data, AccountData.fromJson(JSONObject(data.toJson().toString())))
        assertEquals(AccountData(), AccountData.fromJson(JSONObject(AccountData().toJson().toString())))
        assertNull(data.speechKey)
        assertEquals("sk-x", data.copy(phoneVoiceOnly = false).speechKey)
    }
}
