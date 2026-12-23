package com.astra.facescanner

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Люди, которых пользователь добавил сам. Хранятся только числовые отпечатки, без фотографий. */
class FaceStore(private val file: File) {
    @Volatile var people: Map<String, List<FloatArray>> = load()
        private set

    private fun load(): Map<String, List<FloatArray>> = runCatching {
        val json = JSONObject(file.readText())
        json.keys().asSequence().associateWith { name ->
            val samples = json.getJSONArray(name)
            (0 until samples.length()).map { i ->
                val values = samples.getJSONArray(i)
                FloatArray(values.length()) { values.getDouble(it).toFloat() }
            }
        }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun put(name: String, samples: List<FloatArray>) = save(people + (name to samples))

    @Synchronized
    fun remove(name: String) = save(people - name)

    private fun save(updated: Map<String, List<FloatArray>>) {
        val json = JSONObject()
        updated.forEach { (name, samples) ->
            val list = JSONArray()
            samples.forEach { sample ->
                val values = JSONArray()
                sample.forEach { values.put(it.toDouble()) }
                list.put(values)
            }
            json.put(name, list)
        }
        file.writeText(json.toString())
        people = updated
    }
}
