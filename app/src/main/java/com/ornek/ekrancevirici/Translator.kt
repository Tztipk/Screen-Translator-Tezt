package com.ornek.ekrancevirici

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** translate() arka plan iş parçacığında çağrılmalı. */
class Translator(private val engine: String, private val source: String,
                 private val target: String, private val key: String) {
    private val offline = if (engine == "mlkit") Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()) else null
    private val cache = HashMap<String, String>()

    fun translate(texts: List<String>): List<String> {
        val missing = texts.filter { it !in cache }.distinct()
        missing.chunked(50).forEach { part ->
            val result = when (engine) {
                "google" -> google(part)
                "deepl" -> deepl(part)
                else -> {
                    Tasks.await(offline!!.downloadModelIfNeeded())
                    part.map { Tasks.await(offline.translate(it)) }
                }
            }
            part.zip(result).forEach { cache[it.first] = it.second }
        }
        return texts.map { cache[it] ?: it }
    }

    private fun google(texts: List<String>): List<String> {
        val body = JSONObject().put("q", JSONArray(texts)).put("source", source)
            .put("target", target).put("format", "text")
        val json = post("https://translation.googleapis.com/language/translate/v2",
            body, "X-goog-api-key" to key)
        val list = json.getJSONObject("data").getJSONArray("translations")
        return List(list.length()) { list.getJSONObject(it).getString("translatedText") }
    }

    private fun deepl(texts: List<String>): List<String> {
        val host = if (key.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val body = JSONObject().put("text", JSONArray(texts)).put("source_lang", source.uppercase())
            .put("target_lang", if (target == "en") "EN-US" else target.uppercase())
        val json = post("https://$host/v2/translate", body, "Authorization" to "DeepL-Auth-Key $key")
        val list = json.getJSONArray("translations")
        return List(list.length()) { list.getJSONObject(it).getString("text") }
    }

    private fun post(url: String, body: JSONObject, auth: Pair<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty(auth.first, auth.second)
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) throw Exception("Çeviri hatası ${c.responseCode}, anahtarı kontrol et")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    fun close() { offline?.close() }
}
