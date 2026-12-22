package com.ornek.ekrancevirici

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.*

class MainActivity : Activity() {
    private val sources = listOf("İngilizce" to "en", "Japonca" to "ja", "Korece" to "ko",
        "Çince" to "zh", "Almanca" to "de", "Fransızca" to "fr", "İspanyolca" to "es")
    private val targets = listOf("Türkçe" to "tr", "İngilizce" to "en", "Almanca" to "de",
        "Fransızca" to "fr", "İspanyolca" to "es")
    private val engines = listOf("Google (ücretsiz, anahtarsız)" to "gfree",
        "Gemini (ücretsiz anahtar)" to "gemini",
        "Çevrimdışı (cihazda)" to "mlkit", "Google Cloud (anahtarlı)" to "google", "DeepL" to "deepl")

    private lateinit var source: Spinner
    private lateinit var target: Spinner
    private lateinit var engine: Spinner
    private lateinit var key: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("ayar", MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setPadding(48, 48, 48, 48)
        }
        fun label(text: String) = root.addView(TextView(this).apply { this.text = text; setPadding(0, 32, 0, 8) })
        fun spinner(title: String, items: List<Pair<String, String>>, saved: String): Spinner {
            label(title)
            return Spinner(this).also { s ->
                s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items.map { it.first })
                s.setSelection(items.indexOfFirst { it.second == prefs.getString(saved, null) }.coerceAtLeast(0))
                root.addView(s)
            }
        }
        source = spinner("Ekrandaki dil", sources, "source")
        target = spinner("Çevrilecek dil", targets, "target")
        engine = spinner("Çeviri motoru", engines, "engine")
        label("API anahtarı (Gemini, Google Cloud veya DeepL için)")
        key = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("key", ""))
        }
        root.addView(key)
        root.addView(Button(this).apply { text = "BAŞLAT"; setOnClickListener { start() } })
        root.addView(Button(this).apply {
            text = "DURDUR"
            setOnClickListener { stopService(Intent(this@MainActivity, OverlayService::class.java)) }
        })
        label("Butona dokun: çevir / temizle\nBasılı tut: otomatik mod aç / kapat")
        setContentView(ScrollView(this).apply { addView(root) })
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    private fun start() {
        getSharedPreferences("ayar", MODE_PRIVATE).edit()
            .putString("source", sources[source.selectedItemPosition].second)
            .putString("target", targets[target.selectedItemPosition].second)
            .putString("engine", engines[engine.selectedItemPosition].second)
            .putString("key", key.text.toString().trim())
            .apply()
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Üstte gösterme iznini ver, sonra tekrar BAŞLAT", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), 1)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 1 || resultCode != RESULT_OK || data == null) return
        stopService(Intent(this, OverlayService::class.java))
        window.decorView.postDelayed({
            startForegroundService(Intent(this, OverlayService::class.java)
                .putExtra("code", resultCode).putExtra("data", data))
            moveTaskToBack(true)
        }, 300)
    }
}
