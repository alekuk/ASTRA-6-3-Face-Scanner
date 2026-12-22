package com.astra.facescanner

import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** Открывает установленное приложение по названию. */
object AppLauncher {
    fun open(context: Context, name: String): JSONObject {
        val manager = context.packageManager
        val apps = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val labels = apps.map { it.loadLabel(manager).toString() }
        val index = AppNames.find(name, labels)
            ?: return JSONObject()
                .put("opened", false)
                .put("reason", "Приложение не найдено. Если в списке есть подходящее, вызови open_app с его названием.")
                .put("installed", JSONArray(labels.sorted()))
        val activity = apps[index].activityInfo
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClassName(activity.packageName, activity.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { context.startActivity(intent) }.fold(
            { JSONObject().put("opened", true).put("app", labels[index]) },
            { JSONObject().put("opened", false).put("reason", "Не удалось открыть приложение.") }
        )
    }
}
