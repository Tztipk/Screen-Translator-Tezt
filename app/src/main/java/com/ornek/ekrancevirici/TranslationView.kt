package com.ornek.ekrancevirici

import android.content.Context
import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View

class TranslationView(context: Context) : View(context) {
    var items: List<Pair<Rect, String>> = emptyList()
        set(value) { field = value; invalidate() }

    private val back = Paint().apply { color = Color.rgb(20, 20, 20) }
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun onDraw(canvas: Canvas) {
        val origin = IntArray(2)
        getLocationOnScreen(origin)
        for ((box, text) in items) {
            val width = box.width().coerceAtLeast(80)
            var size = (box.height() * 0.8f).coerceIn(24f, 48f)
            var layout: StaticLayout
            while (true) {
                paint.textSize = size
                layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
                if (layout.height <= box.height() || size <= 20f) break
                size -= 2f
            }
            canvas.save()
            canvas.translate((box.left - origin[0]).toFloat(), (box.top - origin[1]).toFloat())
            canvas.drawRect(-4f, -4f, width + 4f, maxOf(layout.height, box.height()) + 4f, back)
            layout.draw(canvas)
            canvas.restore()
        }
    }
}
