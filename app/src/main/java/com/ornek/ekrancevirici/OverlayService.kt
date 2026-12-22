package com.ornek.ekrancevirici

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import kotlin.math.abs

class OverlayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var windows: WindowManager
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var frame: Image? = null
    private var button: TextView? = null
    private var overlay: TranslationView? = null
    private lateinit var recognizer: TextRecognizer
    private lateinit var translator: Translator
    private var auto = false
    private var busy = false
    private var alive = true
    private var generation = 0
    private var lastText = ""
    private var lastItems: List<Pair<Rect, String>> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP" || intent == null) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        notifyForeground()

        val prefs = getSharedPreferences("ayar", MODE_PRIVATE)
        val source = prefs.getString("source", "en")!!
        recognizer = TextRecognition.getClient(when (source) {
            "ja" -> JapaneseTextRecognizerOptions.Builder().build()
            "ko" -> KoreanTextRecognizerOptions.Builder().build()
            "zh" -> ChineseTextRecognizerOptions.Builder().build()
            else -> TextRecognizerOptions.DEFAULT_OPTIONS
        })
        translator = Translator(prefs.getString("engine", "gfree")!!, source,
            prefs.getString("target", "tr")!!, prefs.getString("key", "")!!)
        windows = getSystemService(WindowManager::class.java)

        val manager = getSystemService(MediaProjectionManager::class.java)
        projection = manager.getMediaProjection(intent.getIntExtra("code", 0),
            intent.getParcelableExtra("data")!!)
        projection!!.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)

        val (w, h) = screenSize()
        reader = newReader(w, h)
        display = projection!!.createVirtualDisplay("ceviri", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, handler)
        addOverlay()
        addButton()
        return START_NOT_STICKY
    }

    private fun notifyForeground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("ceviri", "Ekran Çevirici", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, OverlayService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "ceviri")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Ekran Çevirici çalışıyor")
            .addAction(Notification.Action.Builder(null, "Durdur", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        val p = Point()
        windows.defaultDisplay.getRealSize(p)
        return p.x to p.y
    }

    // En son kareyi elde tutar; çeviri istenince bitmap'e çevrilir.
    private fun newReader(w: Int, h: Int) = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ r ->
            val next = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            frame?.close()
            frame = next
        }, handler)
    }

    private fun grab(): Bitmap? {
        val image = frame ?: return null
        val plane = image.planes[0]
        val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, image.height, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        full.copyPixelsFromBuffer(plane.buffer)
        return Bitmap.createBitmap(full, 0, 0, image.width, image.height)
    }

    private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun addOverlay() {
        overlay = TranslationView(this)
        val p = params(-1, -1, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        p.alpha = 0.8f // Android 12+: dokunmaların alttaki uygulamaya geçmesi için
        if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        windows.addView(overlay, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addButton() {
        val size = (56 * resources.displayMetrics.density).toInt()
        val view = TextView(this).apply {
            text = "Çevir"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        button = view
        paintButton()
        val p = params(size, size, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        p.y = 300
        var startX = 0; var startY = 0
        var downX = 0f; var downY = 0f
        var moved = false; var held = false
        val hold = Runnable { held = true; toggleAuto() }
        view.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x; startY = p.y; downX = e.rawX; downY = e.rawY
                    moved = false; held = false
                    handler.postDelayed(hold, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (abs(dx) > 20 || abs(dy) > 20) { moved = true; handler.removeCallbacks(hold) }
                    if (moved) {
                        p.x = startX + dx.toInt(); p.y = startY + dy.toInt()
                        windows.updateViewLayout(view, p)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(hold)
                    if (!moved && !held) tap()
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(hold)
            }
            true
        }
        windows.addView(view, p)
    }

    private fun paintButton() {
        button?.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(if (auto) Color.rgb(46, 125, 50) else Color.rgb(21, 101, 192))
        }
        button?.text = if (auto) "Oto" else "Çevir"
    }

    private val autoLoop = object : Runnable {
        override fun run() {
            if (!auto) return
            translateScreen()
            handler.postDelayed(this, 3000)
        }
    }

    private fun toggleAuto() {
        auto = !auto
        paintButton()
        handler.removeCallbacks(autoLoop)
        clear()
        if (auto) handler.post(autoLoop)
    }

    private fun tap() {
        if (auto) toggleAuto()
        else if (overlay!!.items.isNotEmpty()) clear()
        else translateScreen()
    }

    private fun clear() {
        generation++
        busy = false
        lastText = ""
        overlay?.items = emptyList()
        button?.visibility = View.VISIBLE
    }

    private fun translateScreen() {
        if (busy) return
        busy = true
        val run = ++generation
        // Kendi çevirimizi okumamak için önce gizle
        overlay?.visibility = View.INVISIBLE
        button?.visibility = View.INVISIBLE
        handler.postDelayed({
            if (!alive) return@postDelayed
            val bitmap = grab()
            overlay?.visibility = View.VISIBLE
            button?.visibility = View.VISIBLE
            if (run != generation) return@postDelayed
            if (bitmap == null) { busy = false; return@postDelayed }
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { result ->
                    if (!alive || run != generation) return@addOnSuccessListener
                    val blocks = result.textBlocks.filter { it.boundingBox != null }
                    val text = blocks.joinToString("\n") { it.text }
                    if (text == lastText && overlay!!.items.isNotEmpty()) {
                        busy = false
                        return@addOnSuccessListener
                    }
                    worker.execute {
                        val outcome = runCatching {
                            translator.translate(blocks.map { it.text.replace("-\n", "").replace('\n', ' ') })
                        }
                        handler.post {
                            if (!alive || run != generation) return@post
                            busy = false
                            outcome.onSuccess { list ->
                                lastText = text
                                lastItems = blocks.map { it.boundingBox!! }.zip(list)
                                overlay?.items = lastItems
                            }.onFailure { toast(it.message ?: "Çevrilemedi") }
                        }
                    }
                }
                .addOnFailureListener { busy = false; toast("Yazı okunamadı") }
        }, 200)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val d = display ?: return
        val (w, h) = screenSize()
        clear()
        frame?.close(); frame = null
        val old = reader
        reader = newReader(w, h)
        d.resize(w, h, resources.displayMetrics.densityDpi)
        d.surface = reader!!.surface
        old?.close()
    }

    override fun onDestroy() {
        alive = false
        auto = false
        handler.removeCallbacksAndMessages(null)
        button?.let { windows.removeView(it) }
        overlay?.let { windows.removeView(it) }
        display?.release()
        frame?.close(); frame = null
        reader?.close()
        projection?.stop()
        worker.execute { if (::translator.isInitialized) translator.close() }
        worker.shutdown()
        if (::recognizer.isInitialized) recognizer.close()
        super.onDestroy()
    }
}
