package com.astra.facescanner.openai

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal const val CALLBACK_PATH = "/auth/callback"

/** Receives the browser redirect at http://127.0.0.1:<port>/auth/callback. */
internal class LoopbackServer(private val returnLink: String?) : Closeable {
    private val socket = ServerSocket(0, 16, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val results = LinkedBlockingQueue<Map<String, String>>() // empty map = cancelled
    val redirectUri = "http://127.0.0.1:${socket.localPort}$CALLBACK_PATH"

    /** Blocks until a callback with the right `state` arrives, [close] is called, or time runs out. */
    fun awaitCallback(state: String, timeoutMs: Long): Map<String, String> {
        thread(name = "astra-callback", isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                // Browsers open idle connections in advance, so each one gets its own thread.
                thread(isDaemon = true) { client.use { handle(it, state) } }
            }
        }
        val result = results.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: throw AuthException("timeout", "Время входа истекло. Попробуйте ещё раз.")
        if (result.isEmpty()) throw AuthException("cancelled", "Вход отменён.")
        return result
    }

    private fun handle(client: Socket, state: String) {
        try {
            client.soTimeout = 10_000
            val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine()?.split(' ') ?: return
            var host: String? = null
            for (i in 0 until 100) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
                if (line.startsWith("Host:", ignoreCase = true)) host = line.substring(5).trim()
            }
            val target = requestLine.getOrNull(1).orEmpty()
            if (requestLine.getOrNull(0) != "GET" || host != "127.0.0.1:${socket.localPort}" ||
                target.substringBefore('?') != CALLBACK_PATH
            ) {
                respond(client, "404 Not Found", page("Не найдено", ""))
                return
            }
            val params = parse(target.substringAfter('?', ""))
            val returned = params?.get("state")?.toByteArray()
            if (params == null || returned == null || !MessageDigest.isEqual(returned, state.toByteArray())) {
                // A stray request must not use up the pending sign-in.
                respond(client, "400 Bad Request", page("Неверный запрос входа", "Вернитесь на вкладку, где вы начали вход."))
                return
            }
            val title = if ("error" in params) "Вход не выполнен" else "Вход подтверждён"
            respond(client, "200 OK", page(title, "Вернитесь в приложение, чтобы закончить."))
            results.offer(params)
        } catch (e: Exception) {
            // Closed connection or malformed request; keep waiting for the real one.
        }
    }

    /** Null when a parameter is repeated, which a real redirect never does. */
    private fun parse(query: String): Map<String, String>? {
        val params = mutableMapOf<String, String>()
        for (pair in query.split('&').filter { it.isNotEmpty() }) {
            val name = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
            if (params.put(name, value) != null) return null
        }
        return params
    }

    private fun page(title: String, text: String): String {
        val link = returnLink?.let { "<p><a href=\"$it\">Вернуться в ASTRA 6.3</a></p>" }.orEmpty()
        return "<!doctype html><html lang=\"ru\"><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>$title</title><style>body{font:18px system-ui;margin:15vh 24px;text-align:center}" +
            "a{display:inline-block;padding:14px 22px;background:#000;color:#fff;border-radius:8px;text-decoration:none}" +
            "</style><h1>$title</h1><p>$text</p>$link</html>"
    }

    private fun respond(client: Socket, status: String, html: String) {
        val body = html.toByteArray()
        val head = "HTTP/1.1 $status\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\n" +
            "Connection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    override fun close() {
        socket.close()
        results.offer(emptyMap())
    }
}
