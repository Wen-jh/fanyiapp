package com.wenjh.fanyiapp

import android.content.Context
import android.graphics.PixelFormat
import android.view.*
import androidx.core.view.isVisible
import com.wenjh.fanyiapp.databinding.OverlaySubtitleBinding
import kotlin.math.abs

internal class SubtitleWindow(context: Context, stop: () -> Unit) {
    private val views = OverlaySubtitleBinding.inflate(LayoutInflater.from(context))
    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics get() = views.root.resources.displayMetrics
    private val params = WindowManager.LayoutParams(
        minOf((360 * metrics.density).toInt(), metrics.widthPixels - 32),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 16
        y = metrics.heightPixels / 5
    }
    private var compact = false
    private var original = ""
    private var translated = ""

    init {
        views.close.setOnClickListener { stop() }
        views.toggle.setOnClickListener {
            compact = !compact
            views.toggle.text = if (compact) "双语" else "仅中文"
            render(original, translated)
        }
        var dx = 0f
        var dy = 0f
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        views.root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = event.rawX - params.x
                    dy = event.rawY - params.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = (event.rawX - dx).toInt()
                    val y = (event.rawY - dy).toInt()
                    if (abs(x - params.x) + abs(y - params.y) > slop) {
                        params.x = x.coerceIn(0, (metrics.widthPixels - v.width).coerceAtLeast(0))
                        params.y = y.coerceIn(0, (metrics.heightPixels - v.height).coerceAtLeast(0))
                        if (v.isAttachedToWindow) wm.updateViewLayout(v, params)
                    }
                }
                MotionEvent.ACTION_UP -> v.performClick()
            }
            true
        }
        wm.addView(views.root, params)
        render("", "正在准备离线字幕")
    }

    fun preview(text: String) {
        if (!compact) {
            views.original.isVisible = true
            views.original.text = text
        }
    }

    fun render(ja: String, zh: String) {
        original = ja
        translated = zh
        views.original.isVisible = !compact && ja.isNotEmpty()
        views.original.text = ja
        views.translated.text = zh
    }

    fun setGoogleAttribution(enabled: Boolean) {
        views.googleAttribution.isVisible = enabled
    }

    fun close() { runCatching { wm.removeViewImmediate(views.root) } }
}
