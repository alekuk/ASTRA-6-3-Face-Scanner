package com.astra.facescanner

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Читает экран и выполняет действия в других приложениях по просьбе пользователя. */
class ScreenService : AccessibilityService() {
    companion object {
        @Volatile var instance: ScreenService? = null
            private set
        private const val MAX_ELEMENTS = 100
    }

    private class Element(val node: AccessibilityNodeInfo, val label: String)

    /** Отправка, ждущая голосового «да». Запоминаем, что именно было набрано. */
    private class Pending(val item: Element, val app: String, val typed: String, val call: Boolean, val created: Long = SystemClock.elapsedRealtime())

    private var pending: Pending? = null

    private var elements = emptyList<Element>()
    private var dialog: View? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        closeDialog()
        super.onDestroy()
    }

    @Synchronized
    fun run(args: JSONObject?): JSONObject {
        val action = args?.optString("action").orEmpty()
        val root = rootInActiveWindow ?: return failed("Экран сейчас недоступен.")
        if (ScreenRules.isBlocked(root.packageName?.toString().orEmpty())) {
            return failed("Этим экраном управлять нельзя: настройки, установка приложений или сама ASTRA.")
        }
        if (dialog != null) return failed("Ждём, пока пользователь нажмёт кнопку в окне подтверждения.")
        return when (action) {
            "read" -> read(root)
            "tap" -> tap(root, args)
            "confirm" -> confirmByVoice(root)
            "cancel" -> {
                pending = null
                JSONObject().put("done", true).put("sent", false)
            }
            "type" -> type(args)
            "scroll_down", "scroll_up" -> scroll(root, action == "scroll_down")
            "back" -> result(performGlobalAction(GLOBAL_ACTION_BACK))
            else -> failed("Неизвестное действие.")
        }
    }

    private fun textOf(node: AccessibilityNodeInfo): String =
        if (node.isPassword) "" else listOfNotNull(node.text, node.contentDescription)
            .joinToString(" ") { it.toString() }.trim().ifEmpty { node.hintText?.toString().orEmpty() }

    /** Подпись элемента; у кнопки-контейнера она собирается из вложенных. */
    private fun labelOf(node: AccessibilityNodeInfo, depth: Int = 0): String {
        val own = textOf(node)
        if (own.isNotEmpty() || depth > 3) return own
        return (0 until node.childCount).mapNotNull { node.getChild(it) }
            .map { labelOf(it, depth + 1) }.filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun read(root: AccessibilityNodeInfo): JSONObject {
        val found = mutableListOf<Element>()
        val json = JSONArray()
        fun visit(node: AccessibilityNodeInfo, insideClickable: Boolean) {
            if (found.size >= MAX_ELEMENTS) return
            val interactive = node.isClickable || node.isEditable || node.isScrollable
            if (node.isVisibleToUser && !node.isPassword) {
                val label = if (node.isClickable) labelOf(node) else textOf(node)
                if (interactive || (label.isNotEmpty() && !insideClickable)) {
                    val kind = when {
                        node.isEditable -> "поле ввода"
                        node.isClickable -> "кнопка"
                        node.isScrollable -> "список"
                        else -> "текст"
                    }
                    val id = node.viewIdResourceName?.substringAfter('/').orEmpty()
                    json.put(JSONObject().put("id", found.size).put("kind", kind)
                        .put("text", label.ifEmpty { id }.take(200)))
                    found.add(Element(node, label))
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, insideClickable || node.isClickable) }
        }
        visit(root, false)
        elements = found
        return JSONObject().put("app", root.packageName?.toString().orEmpty()).put("elements", json)
    }

    /** Элемент из последнего чтения, если он всё ещё на экране и не изменился. */
    private fun element(args: JSONObject?): Element? {
        val item = elements.getOrNull(args?.optInt("id", -1) ?: -1) ?: return null
        if (!item.node.refresh() || !item.node.isVisibleToUser) return null
        val now = if (item.node.isClickable) labelOf(item.node) else textOf(item.node)
        return item.takeIf { it.node.isEditable || now == it.label }
    }

    private fun stale() = failed("Элемент не найден или изменился. Сначала прочитай экран заново.")

    private fun tap(root: AccessibilityNodeInfo, args: JSONObject?): JSONObject {
        val item = element(args) ?: return stale()
        var target: AccessibilityNodeInfo? = item.node
        while (target != null && !target.isClickable) target = target.parent
        val label = item.label + " " + target?.let { labelOf(it) }.orEmpty()
        val viewId = item.node.viewIdResourceName.orEmpty() + " " + target?.viewIdResourceName.orEmpty()
        val app = root.packageName?.toString().orEmpty()
        val kind = ScreenRules.confirmation(label, viewId, app)
        if (kind == ScreenRules.Confirm.VOICE && VoiceConsent.voiceActive) {
            pending = Pending(item, app, typedText(root), ScreenRules.isCall(label, viewId))
            VoiceConsent.reset()
            return JSONObject().put("done", false).put("needs_voice_confirmation", true).put(
                "next", "Ещё не выполнено. Коротко назови, кому звонишь или что и кому отправляешь, спроси «Позвонить?» или «Отправить?» и молча жди ответа. " +
                    "После согласия вызови screen_action confirm, после отказа — cancel."
            )
        }
        if (kind != ScreenRules.Confirm.NONE) {
            val shown = item.label.ifEmpty { viewId.trim().substringAfter('/') }
            handler.post { confirm(shown, item) }
            return failed("Нужно подтверждение: на экране показано окно. Попроси пользователя нажать «Разрешить», затем прочитай экран.")
        }
        return result(click(item.node, target))
    }

    private fun typedText(root: AccessibilityNodeInfo): String {
        val text = StringBuilder()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isEditable && !node.isPassword) text.append(node.text ?: "").append('\n')
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it) }
        }
        visit(root)
        return text.toString()
    }

    private fun confirmByVoice(root: AccessibilityNodeInfo): JSONObject {
        val waiting = pending ?: return failed("Нечего подтверждать.")
        if (SystemClock.elapsedRealtime() - waiting.created > 60_000) {
            pending = null
            return failed("Прошло слишком много времени. Прочитай экран и спроси заново.")
        }
        when (VoiceConsent.answer()) {
            null -> return failed("Приложение не услышало «да». Переспроси и дождись ответа.")
            false -> {
                pending = null
                return failed("Пользователь отказался. Не выполняй.")
            }
            true -> pending = null
        }
        val item = waiting.item
        val unchanged = root.packageName?.toString() == waiting.app && typedText(root) == waiting.typed &&
            item.node.refresh() && item.node.isVisibleToUser && (!item.node.isClickable || labelOf(item.node) == item.label)
        if (!unchanged) return failed("Экран изменился после вопроса, не отправлено. Прочитай экран и спроси заново.")
        var target: AccessibilityNodeInfo? = item.node
        while (target != null && !target.isClickable) target = target.parent
        val clicked = click(item.node, target)
        // Во время звонка ИИ не должен говорить в разговор и занимать звук: выключаемся.
        if (clicked && waiting.call) handler.postDelayed({ LiveService.onStopRequested?.invoke() }, 300)
        return result(clicked)
    }

    private fun click(node: AccessibilityNodeInfo, target: AccessibilityNodeInfo?): Boolean {
        if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        return gesture(bounds.exactCenterX(), bounds.exactCenterY(), bounds.exactCenterX(), bounds.exactCenterY(), 50)
    }

    private fun gesture(fromX: Float, fromY: Float, toX: Float, toY: Float, duration: Long): Boolean {
        val path = Path().apply { moveTo(fromX, fromY); lineTo(toX, toY) }
        val stroke = GestureDescription.StrokeDescription(path, 0, duration)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun type(args: JSONObject?): JSONObject {
        val item = element(args) ?: return stale()
        if (!item.node.isEditable || item.node.isPassword) return failed("Сюда печатать нельзя.")
        val value = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, args?.optString("text").orEmpty())
        }
        item.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return result(item.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value))
    }

    private fun scroll(root: AccessibilityNodeInfo, down: Boolean): JSONObject {
        val size = resources.displayMetrics
        val x = size.widthPixels / 2f
        val low = size.heightPixels * 0.75f
        val high = size.heightPixels * 0.3f
        // Свайп работает и в лентах, которые не объявляют себя прокручиваемыми.
        return result(root.isVisibleToUser && gesture(x, if (down) low else high, x, if (down) high else low, 300))
    }

    /** Окно подтверждения поверх чужого приложения: модель нажать его не может. */
    private fun confirm(label: String, item: Element) {
        closeDialog()
        val windows = getSystemService(WindowManager::class.java)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 12, 24))
            setPadding(40, 32, 40, 32)
        }
        box.addView(TextView(this).apply {
            text = "ASTRA AI хочет нажать:\n«${label.take(100)}»"
            textSize = 18f
            setTextColor(Color.WHITE)
        })
        box.addView(Button(this).apply {
            text = "Разрешить"
            setOnClickListener {
                closeDialog()
                // Даём окну закрыться, затем нажимаем, только если кнопка не изменилась.
                handler.postDelayed({
                    if (item.node.refresh() && item.node.isVisibleToUser && labelOf(item.node).let { it == item.label || !item.node.isClickable }) {
                        var target: AccessibilityNodeInfo? = item.node
                        while (target != null && !target.isClickable) target = target.parent
                        click(item.node, target)
                    }
                }, 300)
            }
        })
        box.addView(Button(this).apply {
            text = "Отмена"
            setOnClickListener { closeDialog() }
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }
        windows.addView(box, params)
        dialog = box
        handler.postDelayed({ if (dialog === box) closeDialog() }, 30_000)
    }

    private fun closeDialog() {
        dialog?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        dialog = null
    }

    private fun result(ok: Boolean) =
        if (ok) JSONObject().put("done", true).put("next", "Прочитай экран, чтобы увидеть результат.")
        else failed("Действие не выполнено.")

    private fun failed(reason: String) = JSONObject().put("done", false).put("reason", reason)
}
