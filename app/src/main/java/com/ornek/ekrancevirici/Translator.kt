package com.ornek.ekrancevirici

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** translate() arka plan iş parçacığında çağrılmalı. */
class Translator(private val engine: String, private val source: String,
                 private val target: String, private val key: String) {
    private val offline = if (engine == "mlkit") Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()) else null
    private val cache = HashMap<String, String>()
    private val pool = Executors.newFixedThreadPool(4)

    fun translate(texts: List<String>): List<String> {
        val missing = texts.filter { it !in cache }.distinct()
        missing.chunked(50).forEach { part ->
            val result = when (engine) {
                "gfree" -> part.map { pool.submit(Callable { googleFree(it) }) }.map { it.get() }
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

    // Resmî olmayan adres: anahtar istemez ama Google sınırlayabilir.
    private fun googleFree(text: String): String {
        val from = if (source == "zh") "zh-CN" else source
        val c = URL("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=$from&tl=$target")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write("q=${URLEncoder.encode(text, "UTF-8")}".toByteArray()) }
            if (c.responseCode != 200) throw Exception("Google şu an yanıt vermiyor (${c.responseCode})")
            val parts = JSONArray(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray(0)
            return (0 until parts.length()).joinToString("") { parts.getJSONArray(it).getString(0) }
        } finally {
            c.disconnect()
        }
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

    fun close() { pool.shutdown(); offline?.close() }
}
