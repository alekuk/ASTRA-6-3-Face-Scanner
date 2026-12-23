package com.astra.facescanner

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File

/** Команды телефона, доступные агенту. */
object DeviceCommands {
    val ACTIONS = listOf(
        "search_youtube", "search_web", "open_maps", "open_website", "dial", "set_timer", "set_alarm",
        "volume_up", "volume_down", "media_play_pause", "media_next", "go_home"
    )

    /** canStartScreens — можно ли сейчас открывать другие экраны (Android запрещает это из фона без разрешения). */
    fun run(context: Context, tool: String, args: JSONObject?, canStartScreens: Boolean): JSONObject {
        if (tool == "remember" || tool == "forget") {
            val memory = Memory(File(context.filesDir, "memory.json"))
            return if (tool == "remember") {
                if (memory.remember(args?.optString("fact").orEmpty())) done()
                else failed("Не сохранено: пустой факт или постоянная память заполнена.")
            } else done().put("removed", memory.forget(args?.optString("query").orEmpty()))
        }
        if (tool == "screen_action") {
            return ScreenService.instance?.run(args)
                ?: failed("Пользователь не включил «ASTRA: управление приложениями» в специальных возможностях телефона.")
        }
        val action = args?.optString("action").orEmpty()
        val value = args?.optString("value").orEmpty()
        val audio = context.getSystemService(AudioManager::class.java)
        when (action.takeIf { tool == "phone_command" }) {
            "volume_up", "volume_down" -> {
                val direction = if (action == "volume_up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI) }
                return done()
            }
            "media_play_pause", "media_next" -> {
                val key = if (action == "media_next") KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                return done()
            }
        }
        if (!canStartScreens) {
            return failed("Нет разрешения открывать окна из фона. Пользователь должен включить «Поверх других приложений» для ASTRA.")
        }
        if (tool == "open_app") return AppLauncher.open(context, args?.optString("name").orEmpty())

        val intent = when (action) {
            "go_home" -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            "set_timer" -> {
                val seconds = value.trim().toIntOrNull()?.takeIf { it in 1..86_400 }
                    ?: return failed("value — число секунд от 1 до 86400.")
                Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            }
            "set_alarm" -> {
                val (hour, minute) = CommandLinks.time(value) ?: return failed("value — время в формате ЧЧ:ММ.")
                Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            }
            else -> {
                val uri = CommandLinks.uri(action, value) ?: return failed("Неизвестная команда или неверное значение.")
                // ACTION_DIAL только набирает номер: звонит сам пользователь.
                Intent(if (action == "dial") Intent.ACTION_DIAL else Intent.ACTION_VIEW, Uri.parse(uri))
            }
        }
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .fold({ done() }, { failed("На телефоне нет приложения для этой команды.") })
    }

    private fun done() = JSONObject().put("done", true)

    private fun failed(reason: String) = JSONObject().put("done", false).put("reason", reason)
}
