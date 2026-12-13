package com.wenjh.fanyiapp

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.view.*
import androidx.core.view.isVisible
import com.wenjh.fanyiapp.databinding.OverlaySubtitleBinding
import kotlin.math.abs
import kotlin.math.roundToInt

/** Use the actual subtitle font and pixel width, including system font scaling. */
internal object CaptionPages {
    fun split(text: String, paint: TextPaint, width: Int): List<String> = buildList {
        for (sentence in text.split(Regex("(?<=[。！？!?])(?=[^。！？!?」』”])|\\n+"))) {
            addSentence(sentence, paint, width)
        }
    }

    private fun MutableList<String>.addSentence(sentence: String, paint: TextPaint, width: Int) {
        var rest = sentence.trim()
        while (rest.isNotEmpty()) {
            val layout = StaticLayout.Builder.obtain(rest, 0, rest.length, paint, width.coerceAtLeast(1))
                .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE)
                .setIncludePad(false).build()
            if (layout.lineCount <= 2) {
                add(rest)
                break
            }
            val end = layout.getLineEnd(1).coerceAtLeast(1)
            val boundary = (end - 1 downTo end / 2).firstOrNull { rest[it] in "，。！？、；：,.!? " }
            var cut = boundary?.plus(1) ?: end
            if (cut < rest.length && rest[cut - 1].isHighSurrogate()) cut++
            rest.substring(0, cut).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            rest = rest.substring(cut).trimStart()
        }
    }
}

internal class SubtitleWindow(
    private val context: Context,
    private val views: OverlaySubtitleBinding = OverlaySubtitleBinding.inflate(LayoutInflater.from(context)),
    stop: () -> Unit
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val metrics get() = context.resources.displayMetrics
    private fun dp(n: Int) = (n * metrics.density).roundToInt()
    private val prefs = context.getSharedPreferences("caption_display", Context.MODE_PRIVATE)
    private val sizes = intArrayOf(15, 17, 20)
    private var sizeIndex = prefs.getInt("size", 1).coerceIn(sizes.indices)
    private var bilingual = prefs.getBoolean("bilingual", false)
    private val handler = Handler(Looper.getMainLooper())
    private var pages = emptyList<String>()
    private var page = 0
    private var source = ""
    private var translation = ""
    private var dragged = false
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL }

    private var expires = false
    private var shownAt = -1L
    private var pending: Runnable? = null
    private val hideTools = Runnable { tools(false) }
    private val advance = Runnable {
        if (page + 1 < pages.size) {
            page++
            showPage()
        } else if (!views.tools.isVisible) hide()
        else expires = true
    }

    init {
        views.root.setOnClickListener { tools(!views.tools.isVisible) }
        views.close.setOnClickListener { stop() }
        views.toggle.setOnClickListener {
            bilingual = !bilingual
            prefs.edit().putBoolean("bilingual", bilingual).apply()
            updateLabels()
            tools(true)
        }
        views.size.setOnClickListener {
            sizeIndex = (sizeIndex + 1) % sizes.size
            prefs.edit().putInt("size", sizeIndex).apply()
            layoutText()
            tools(true)
        }
        var fromX = 0f
        var fromY = 0f
        var startX = 0
        var startY = 0
        var moving = false
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        views.root.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fromX = event.rawX
                    fromY = event.rawY
                    startX = params.x
                    startY = params.y
                    moving = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - fromX).roundToInt()
                    val dy = (event.rawY - fromY).roundToInt()
                    if (moving || abs(dx) + abs(dy) > slop) {
                        moving = true
                        dragged = true
                        val limit = ((metrics.widthPixels - v.width) / 2).coerceAtLeast(0)
                        params.x = (startX + dx).coerceIn(-limit, limit)
                        params.y = (startY - dy).coerceIn(0, (metrics.heightPixels - v.height).coerceAtLeast(0))
                        reposition()
                    }
                }
                MotionEvent.ACTION_UP -> if (!moving) v.performClick()
            }
            true
        }
        views.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val limit = ((metrics.widthPixels - views.root.width) / 2).coerceAtLeast(0)
            val x = params.x.coerceIn(-limit, limit)
            if (x != params.x) {
                params.x = x
                reposition()
            }
        }
        resize()
        wm.addView(views.root, params)
        render("", "正在准备离线字幕")
    }

    private fun reposition() {
        if (views.root.isAttachedToWindow) wm.updateViewLayout(views.root, params)
    }

    fun resize() {
        val width = minOf(dp(620), metrics.widthPixels - dp(44)).coerceAtLeast(1)
        views.translated.maxWidth = width
        views.original.maxWidth = width
        params.x = 0
        params.y = if (dragged) params.y.coerceIn(0, (metrics.heightPixels - dp(94)).coerceAtLeast(0))
            else (metrics.heightPixels * 0.12f).roundToInt()
        layoutText()
        reposition()
    }

    private fun tools(show: Boolean) {
        handler.removeCallbacks(hideTools)
        views.tools.isVisible = show
        if (show) handler.postDelayed(hideTools, 3500)
        else if (expires) hide()
    }

    private fun updateLabels() {
        views.toggle.setText(if (bilingual) R.string.chinese_only else R.string.bilingual)
        views.size.text = "字号 ${sizes[sizeIndex]}"
        views.original.text = source
        views.original.isVisible = bilingual && source.isNotBlank()
    }

    fun render(ja: String, zh: String) {
        pending?.let(handler::removeCallbacks)
        val wait = if (ja.isBlank() || source.isBlank()) 0L else shownAt + 1050 - SystemClock.uptimeMillis()
        val update = Runnable {
            pending = null
            source = ja
            translation = zh
            layoutText()
        }
        if (wait > 0) {
            pending = update
            handler.postDelayed(update, wait)
        } else update.run()
    }

    private fun layoutText() {
        views.translated.textSize = sizes[sizeIndex].toFloat()
        updateLabels()
        handler.removeCallbacks(advance)
        pages = CaptionPages.split(translation, views.translated.paint, views.translated.maxWidth)
        page = 0
        if (pages.isNotEmpty()) showPage()
    }

    private fun showPage() {
        expires = false
        shownAt = SystemClock.uptimeMillis()
        val text = pages[page]
        views.translated.text = text
        views.root.isVisible = true
        val duration = if (page < pages.lastIndex) (700L + text.length * 85L).coerceIn(1400L, 3200L)
            else (1800L + text.length * 95L).coerceIn(2800L, 5200L)
        handler.postDelayed(advance, duration)
    }

    private fun hide() {
        expires = false
        views.root.isVisible = false
        source = ""
        translation = ""
        pages = emptyList()
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        runCatching { wm.removeViewImmediate(views.root) }
    }
}
