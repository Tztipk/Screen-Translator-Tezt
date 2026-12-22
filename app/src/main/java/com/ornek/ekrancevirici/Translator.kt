package com.ornek.ekrancevirici

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** translate() arka plan iş parçacığında çağrılmalı. */
class Translator(private val engine: String, private val source: String,
                 private val target: String, private val key: String) {
    private val offlineClient = lazy { Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()) }
    private var blockedUntil = 0L
    private val cache = HashMap<String, String>()

    fun translate(texts: List<String>): List<String> {
        val missing = texts.filter { it !in cache }.distinct()
        missing.chunked(50).forEach { part ->
            val result = when (engine) {
                "gfree" -> {
                    val online = if (System.currentTimeMillis() < blockedUntil) null
                        else runCatching { googleFree(part) }.getOrNull()
                    if (online == null) {
                        // Google reddederse 5 dakika cihaz içi çeviriye geç; sonucu saklama.
                        if (System.currentTimeMillis() >= blockedUntil)
                            blockedUntil = System.currentTimeMillis() + 5 * 60_000
                        val local = missing.zip(offline(missing)).toMap()
                        return texts.map { cache[it] ?: local[it] ?: it }
                    }
                    online
                }
                "gemini" -> gemini(part)
                "google" -> google(part)
                "deepl" -> deepl(part)
                else -> offline(part)
            }
            part.zip(result).forEach { cache[it.first] = it.second }
        }
        return texts.map { cache[it] ?: it }
    }

    private fun offline(texts: List<String>): List<String> {
        val client = offlineClient.value
        Tasks.await(client.downloadModelIfNeeded())
        return texts.map { Tasks.await(client.translate(it)) }
    }

    // Resmî olmayan adres. Bütün ekran tek istekte, her yazı ayrı satırda gider.
    private fun googleFree(texts: List<String>): List<String> {
        val from = if (source == "zh") "zh-CN" else source
        val c = URL("https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=$from&tl=$target")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 10000
            c.readTimeout = 15000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val q = URLEncoder.encode(texts.joinToString("\n"), "UTF-8")
            c.outputStream.use { it.write("q=$q".toByteArray()) }
            if (c.responseCode != 200) throw Exception("Google ${c.responseCode}")
            val parts = JSONArray(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray(0)
            val lines = (0 until parts.length())
                .joinToString("") { parts.getJSONArray(it).getString(0) }.split("\n")
            if (lines.size != texts.size) throw Exception("Eksik yanıt")
            return lines
        } finally {
            c.disconnect()
        }
    }

    private fun gemini(texts: List<String>): List<String> {
        val prompt = "These are OCR texts from one phone screen. Translate each from language '$source' " +
            "to '$target', using the others as context and fixing obvious OCR mistakes. " +
            "Reply only with a JSON array of ${texts.size} strings in the same order.\n" + JSONArray(texts)
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject()
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val json = post("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
            body, "x-goog-api-key" to key)
        val parts = json.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        val answer = (0 until parts.length()).map { parts.getJSONObject(it) }
            .filterNot { it.optBoolean("thought") }.joinToString("") { it.optString("text") }
        val list = JSONArray(answer)
        if (list.length() != texts.size) throw Exception("Gemini eksik yanıt verdi, tekrar dene")
        return List(list.length()) { list.getString(it) }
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
            if (c.responseCode != 200) throw Exception(if (c.responseCode == 429) "Sınır doldu, biraz bekle (429)"
                else "Çeviri hatası ${c.responseCode}, anahtarı kontrol et")
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    fun close() { if (offlineClient.isInitialized()) offlineClient.value.close() }
}
