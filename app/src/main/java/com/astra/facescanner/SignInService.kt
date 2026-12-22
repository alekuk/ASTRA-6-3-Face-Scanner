package com.astra.facescanner

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.astra.facescanner.openai.AstraClient
import com.astra.facescanner.openai.AuthException
import com.astra.facescanner.openai.OpenAiAuth
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Keeps the app running while the user signs in with ChatGPT in the browser. Android may freeze
 * or stop a hidden app, and the browser has to reach the app's local callback address.
 */
class SignInService : Service() {
    sealed interface Event {
        data class OpenBrowser(val url: String) : Event
        data class Finished(val message: String, val planConnected: Boolean) : Event
    }

    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        if (!started) {
            started = true
            val auth = OpenAiAuth(SecureStore(this))
            thread(name = "astra-sign-in") {
                val result = signIn(auth)
                main.post {
                    inProgress = false
                    synchronized(lock) { attempt = null }
                    deliver(result)
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android 14+ limits this service to a few minutes. The sign-in itself keeps waiting.
    override fun onTimeout(startId: Int) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun signIn(auth: OpenAiAuth): Event.Finished = try {
        val current = auth.prepareSignIn(returnLink = RETURN_LINK)
        val cancelled = synchronized(lock) { cancelRequested.also { if (!it) attempt = current } }
        if (cancelled) {
            current.cancel()
            throw AuthException("cancelled", "Вход отменён.")
        }
        main.post { deliver(Event.OpenBrowser(current.authorizationUrl)) }
        val session = current.await()
        val message = when {
            !session.planUsage ->
                "Вход выполнен, но приложению не разрешено тратить план ChatGPT. " +
                    "Нужен Plus, Pro или Business, либо добавьте API-ключ в настройках."
            auth.planOffersModel(AstraClient.MODEL) == false ->
                "Вход выполнен, но GPT-6.3 Astra нет в списке моделей вашего плана."
            else -> "Подключено. Нажмите «Спросить Astra»."
        }
        Event.Finished(message, session.planUsage)
    } catch (e: AuthException) {
        Event.Finished(e.message!!, false)
    } catch (e: IOException) {
        Event.Finished("Нет связи с OpenAI. Проверьте интернет.", false)
    } catch (e: Exception) {
        Event.Finished("Вход не удался (${e.javaClass.simpleName}).", false)
    }

    private fun notification(): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Вход в ChatGPT")
                .build(),
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Вход в ChatGPT")
            .setContentText("Подтвердите вход в браузере")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL = "sign_in"
        private const val RETURN_LINK = "astrafacescanner://signed-in"
        private val main = Handler(Looper.getMainLooper())
        private val lock = Any()
        private var attempt: OpenAiAuth.SignInAttempt? = null
        private var cancelRequested = false
        private var pending: Event? = null

        var inProgress = false
            private set

        /** Set while the screen is visible. An event that arrives while it is hidden waits. */
        var listener: ((Event) -> Unit)? = null
            set(value) {
                field = value
                val waiting = pending
                if (value != null && waiting != null) {
                    pending = null
                    value(waiting)
                }
            }

        fun start(context: Context) {
            if (inProgress) return
            synchronized(lock) { cancelRequested = false }
            inProgress = true
            ContextCompat.startForegroundService(context, Intent(context, SignInService::class.java))
        }

        fun cancel() {
            synchronized(lock) {
                cancelRequested = true
                attempt?.cancel()
            }
        }

        private fun deliver(event: Event) {
            val target = listener
            if (target != null) target(event) else pending = event
        }
    }
}
