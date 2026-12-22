package com.astra.facescanner.openai

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal data class HttpResult(val status: Int, val body: String) {
    fun json(): JSONObject? = runCatching { JSONObject(body) }.getOrNull()
}

internal object Http {
    fun connect(url: String, method: String, headers: Map<String, String>, readTimeoutMs: Int = 30_000) =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false // never forward credentials to another address
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }

    fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResult =
        connect(url, "GET", headers + ("Accept" to "application/json")).read()

    fun postForm(url: String, form: Map<String, String>): HttpResult {
        val connection = connect(
            url, "POST",
            mapOf("Content-Type" to "application/x-www-form-urlencoded", "Accept" to "application/json"),
        )
        connection.doOutput = true
        connection.outputStream.use { it.write(query(form).toByteArray()) }
        return connection.read()
    }

    fun query(params: Map<String, String>): String =
        params.entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun HttpURLConnection.read(): HttpResult = try {
        val status = responseCode
        val stream = if (status < 400) inputStream else errorStream
        HttpResult(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
    } finally {
        disconnect()
    }
}
