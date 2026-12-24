package com.astra.facescanner

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlin.concurrent.thread

/** Ждёт слова «Салам алейкум» и открывает приложение с включённым ИИ. */
class WakeService : Service() {
    companion object {
        private const val CHANNEL = "astra_wake"
        private const val ACTION_STOP = "com.astra.facescanner.STOP_WAKE"
        const val PREFERENCE = "wakeWord"
        private const val BLOCKED_CHANNEL = "astra_wake_heard"
        private const val BLOCKED_ID = 3

        @Volatile var running = false
            private set
        /** true, пока микрофон нужен самому приложению (разговор с ИИ, тест звонка). */
        @Volatile var aiActive = false
        @Volatile var testActive = false
    }

    @Volatile private var stopped = false
    private var listener: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("astra_ai", MODE_PRIVATE).edit().putBoolean(PREFERENCE, false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (runCatching { ServiceCompat.startForeground(this, 2, notification(), type) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (listener == null) listener = thread { listen() }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        var detector: WakeDetector? = null
        var recorder: AudioRecord? = null
        try {
            detector = WakeDetector(WakeModel.directory(filesDir))
            val audio = getSystemService(AudioManager::class.java)
            val keyguard = getSystemService(KeyguardManager::class.java)
            val buffer = ShortArray(3200)
            var quietUntil = 0L
            while (!stopped) {
                // Не мешаем разговору с ИИ и телефонным звонкам.
                if (aiActive || testActive || audio.mode != AudioManager.MODE_NORMAL) {
                    recorder?.release()
                    recorder = null
                    Thread.sleep(500)
                    continue
                }
                val mic = recorder ?: AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeDetector.SAMPLE_RATE.toInt(), AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, 32_000
                ).also { recorder = it; it.startRecording() }
                val read = mic.read(buffer, 0, buffer.size)
                if (read <= 0) {
                    mic.release()
                    recorder = null
                    Thread.sleep(2_000)
                    continue
                }
                // На заблокированном телефоне не открываемся: иначе ассистентом мог бы управлять кто угодно.
                if (detector.hear(buffer, read) && !keyguard.isKeyguardLocked && System.currentTimeMillis() > quietUntil) {
                    mic.release()
                    recorder = null
                    quietUntil = System.currentTimeMillis() + 10_000
                    openApp()
                    // Даём приложению занять микрофон.
                    Thread.sleep(4_000)
                }
            }
        } catch (e: Throwable) {
            if (!stopped) stopSelf()
        } finally {
            recorder?.release()
            detector?.close()
        }
    }

    private fun openIntent() = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_START_AI, true)

    private fun openApp() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.cancel(BLOCKED_ID)
        // Службе специальных возможностей Android разрешает открывать экраны из фона.
        val context: Context = ScreenService.instance ?: this
        val asked = SystemClock.elapsedRealtime()
        runCatching { context.startActivity(openIntent()) }
        // Некоторые прошивки молча запрещают открытие: тогда зовём пользователя уведомлением.
        Thread.sleep(2_500)
        if (stopped || MainActivity.openedByVoiceAt >= asked) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(BLOCKED_CHANNEL, "Фраза услышана", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val open = PendingIntent.getActivity(
            this, 4, openIntent(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            BLOCKED_ID, NotificationCompat.Builder(this, BLOCKED_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Ва алейкум ассалам! Нажмите, чтобы открыть")
                .setContentText("Телефон не разрешил открыть приложение самому")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Ожидание фразы", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 3, Intent(this, WakeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Жду «Салам алейкум»")
            .setContentText("Фраза распознаётся на телефоне")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Выключить", stop)
            .build()
    }

    override fun onDestroy() {
        stopped = true
        running = false
        super.onDestroy()
    }
}
