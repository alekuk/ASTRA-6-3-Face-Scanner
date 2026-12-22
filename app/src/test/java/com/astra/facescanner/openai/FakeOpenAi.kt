package com.astra.facescanner.openai

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class MemoryStore(private var data: AccountData = AccountData()) : CredentialStore {
    override fun load() = data
    override fun save(data: AccountData) {
        this.data = data
    }
}

data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
    fun form(): Map<String, String> = parseQuery(body)
}

data class Response(val status: Int, val body: String, val contentType: String = "application/json")

fun parseQuery(query: String): Map<String, String> =
    query.split('&').filter { it.isNotEmpty() }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to
            URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
    }

/** A local stand-in for auth.openai.com and api.openai.com. */
class FakeOpenAi : Closeable {
    private val socket = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val url = "http://127.0.0.1:${socket.localPort}"
    val apiBase = "$url/v1"
    val requests = CopyOnWriteArrayList<Request>()
    val signingKey: KeyPair = newKey()
    var handler: (Request) -> Response? = { null }

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                thread(isDaemon = true) { client.use(::serve) }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().buffered()
        val requestLine = readLine(input).split(' ')
        if (requestLine.size < 2) return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
        }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var read = 0
        while (read < body.size) {
            val count = input.read(body, read, body.size - read)
            if (count < 0) break
            read += count
        }
        val request = Request(requestLine[0], requestLine[1].substringBefore('?'), headers, String(body))
        requests.add(request)
        val response = handler(request) ?: standard(request) ?: Response(404, "{}")
        val bytes = response.body.toByteArray()
        client.getOutputStream().apply {
            write(
                ("HTTP/1.1 ${response.status} X\r\nContent-Type: ${response.contentType}\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            write(bytes)
            flush()
        }
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0 || byte == '\n'.code) break
            if (byte != '\r'.code) line.append(byte.toChar())
        }
        return line.toString()
    }

    private fun standard(request: Request): Response? = when (request.path) {
        "/.well-known/openid-configuration" -> Response(
            200,
            JSONObject()
                .put("issuer", url)
                .put("authorization_endpoint", "$url/authorize")
                .put("token_endpoint", "$url/token")
                .put("jwks_uri", "$url/jwks")
                .put("revocation_endpoint", "$url/revoke")
                .toString(),
        )
        "/jwks" -> {
            val key = signingKey.public as RSAPublicKey
            val jwk = JSONObject()
                .put("kty", "RSA")
                .put("kid", "test-key")
                .put("n", base64(key.modulus.toByteArray()))
                .put("e", base64(key.publicExponent.toByteArray()))
            Response(200, JSONObject().put("keys", JSONArray().put(jwk)).toString())
        }
        else -> null
    }

    fun idToken(audience: String, nonce: String?, key: KeyPair = signingKey, subject: String = "user-1"): String {
        val header = JSONObject().put("alg", "RS256").put("kid", "test-key")
        val now = System.currentTimeMillis() / 1000
        val claims = JSONObject()
            .put("iss", url)
            .put("aud", audience)
            .put("sub", subject)
            .put("email", "user@example.com")
            .put("iat", now)
            .put("exp", now + 3600)
        if (nonce != null) claims.put("nonce", nonce)
        val signed = base64(header.toString().toByteArray()) + "." + base64(claims.toString().toByteArray())
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key.private)
            update(signed.toByteArray())
            sign()
        }
        return "$signed.${base64(signature)}"
    }

    fun tokens(access: String, refresh: String, idToken: String?, scope: String? = OpenAiAuth.SCOPES): Response {
        val json = JSONObject()
            .put("access_token", access)
            .put("refresh_token", refresh)
            .put("token_type", "Bearer")
            .put("expires_in", 3600)
        if (idToken != null) json.put("id_token", idToken)
        if (scope != null) json.put("scope", scope)
        return Response(200, json.toString())
    }

    override fun close() = socket.close()

    companion object {
        fun newKey(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

        fun base64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
