package com.astra.facescanner.narration

/**
 * The hands-free loop: take a frame, ask Astra about it, say the answer, pause, repeat.
 * One step runs at a time. Every call and callback happens on the same thread.
 */
class Narrator(
    private val host: Host,
    private val warmUpMs: Long = 1_500, // the camera needs a moment to set its exposure
    private val pauseMs: Long = 6_000,
    private val retryMs: Long = 10_000,
    private val speechTimeoutMs: Long = 60_000,
    private val sessionLimitMs: Long = 10 * 60_000L,
) {
    sealed interface Reply {
        data class Comment(val text: String) : Reply

        /** [fatal] means that trying again would not help. */
        data class Failure(val message: String, val fatal: Boolean) : Reply
    }

    interface Host {
        fun schedule(delayMs: Long, action: () -> Unit)

        /** Milliseconds from a clock that never goes backwards. */
        fun now(): Long

        /** Takes one camera frame; null if the camera gave none. */
        fun capture(done: (ByteArray?) -> Unit)

        fun describe(jpeg: ByteArray, earlier: List<String>, done: (Reply) -> Unit)

        fun speak(text: String, done: () -> Unit)

        /** The narrator stopped on its own. */
        fun stopped(reason: String, fatal: Boolean)
    }

    var running = false
        private set
    private var session = 0 // callbacks from an earlier session are ignored
    private var startedAt = 0L
    private var failures = 0
    private val earlier = ArrayDeque<String>()

    fun start() {
        if (running) return
        running = true
        session++
        failures = 0
        earlier.clear()
        startedAt = host.now()
        val current = session
        host.schedule(warmUpMs) { next(current) }
    }

    fun stop() {
        running = false
        session++
    }

    private fun next(current: Int) {
        if (current != session) return
        if (host.now() - startedAt >= sessionLimitMs) {
            end("Прошло 10 минут, и я замолчал, чтобы не тратить лимит. Нажмите «Комментируй», чтобы продолжить.", false)
            return
        }
        host.capture { jpeg ->
            if (current != session) return@capture
            if (jpeg == null) {
                failed(current, "Камера не даёт кадр.", false)
            } else {
                host.describe(jpeg, earlier.toList()) { reply -> onReply(current, reply) }
            }
        }
    }

    private fun onReply(current: Int, reply: Reply) {
        if (current != session) return
        when (reply) {
            is Reply.Failure -> failed(current, reply.message, reply.fatal)
            is Reply.Comment -> {
                failures = 0
                earlier.addLast(reply.text)
                while (earlier.size > 3) earlier.removeFirst()
                var finished = false
                val goOn = {
                    if (!finished && current == session) {
                        finished = true
                        host.schedule(pauseMs) { next(current) }
                    }
                }
                host.speak(reply.text, goOn)
                host.schedule(speechTimeoutMs) { goOn() } // in case the voice never reports back
            }
        }
    }

    private fun failed(current: Int, message: String, fatal: Boolean) {
        failures++
        if (fatal || failures >= 3) {
            end(message, fatal)
        } else {
            host.schedule(retryMs) { next(current) }
        }
    }

    private fun end(reason: String, fatal: Boolean) {
        stop()
        host.stopped(reason, fatal)
    }
}
