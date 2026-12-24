package com.astra.facescanner

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaAgentTest {
    @Test
    fun runsToolThenAnswers() {
        val sent = mutableListOf<JSONObject>()
        val replies = ArrayDeque(listOf(
            """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"open_app","arguments":"{\\"name\\":\\"YouTube\\"}"}}]}}]}""",
            """{"choices":[{"message":{"role":"assistant","content":"Открыл"}}]}"""
        ))
        val opened = mutableListOf<String>()
        val agent = ArenaAgent({ sent.add(JSONObject(it)); HttpReply(200, replies.removeFirst()) }, "m",
            device = { _, args -> opened.add(args!!.getString("name")); JSONObject().put("opened", true) })
        assertEquals("Открыл", agent.reply(listOf("user" to "привет", "model" to "салам"), "открой ютуб", null))
        assertEquals(listOf("YouTube"), opened)
        assertEquals("assistant", sent[0].getJSONArray("messages").getJSONObject(2).getString("role"))
        val last = sent[1].getJSONArray("messages")
        assertEquals("c1", last.getJSONObject(last.length() - 1).getString("tool_call_id"))
        assertTrue(sent[0].getInt("max_tokens") > 0)
    }

    @Test
    fun convertsToolsModelsAndErrors() {
        val tools = ArenaAgent.tools().toString()
        assertTrue(tools.contains("\"type\":\"object\""))
        assertTrue(!tools.contains("OBJECT") && !tools.contains("STRING"))
        assertEquals(listOf("a", "b"), ArenaAgent.models("""{"data":[{"id":"b"},{"id":"a"}]}"""))
        assertTrue(ArenaAgent.describeError(401, """{"error":{"message":"bad"}}""").contains("bad"))
    }
}
