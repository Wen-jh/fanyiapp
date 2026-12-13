package com.wenjh.fanyiapp

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.text.LineBreaker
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
    data class Page(val start: Int, val end: Int) {
        fun text(caption: String) = caption.substring(start, end)
    }

    private val separator = Regex("[。！？!?]+[」』”’）)]*|\\n+")

    fun split(text: String, paint: TextPaint, width: Int, lines: Int): List<Page> = buildList {
        var start = 0
        for (boundary in separator.findAll(text)) {
            val end = boundary.range.last + 1
            addSentence(text, start, end, paint, width, lines)
            start = end
        }
        addSentence(text, start, text.length, paint, width, lines)
    }

    private fun MutableList<Page>.addSentence(
        caption: String, sentenceStart: Int, sentenceEnd: Int, paint: TextPaint, width: Int, lines: Int
    ) {
        var start = sentenceStart
        val end = (sentenceEnd - 1 downTo start).firstOrNull { !caption[it].isWhitespace() }?.plus(1) ?: return
        while (start < end) {
            while (start < end && caption[start].isWhitespace()) start++
            val layout = StaticLayout.Builder.obtain(caption, start, end, paint, width.coerceAtLeast(1))
                .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
                .setIncludePad(false).build()
            val fit = if (layout.lineCount <= lines) end else layout.getLineEnd(lines - 1).coerceAtLeast(start + 1)
            val boundary = (fit - 1 downTo start + (fit - start) / 2)
                .firstOrNull { caption[it] in "，。！？、；：,.!? " }
            var cut = if (fit < end && boundary != null) boundary + 1 else fit
            if (cut < end && caption[cut - 1].isHighSurrogate()) cut++
            val visibleEnd = (cut - 1 downTo start).first { !caption[it].isWhitespace() } + 1
            add(Page(start, visibleEnd))
            start = cut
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
    private var pages = emptyList<CaptionPages.Page>()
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
            layoutText(preservePosition = true)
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
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val width = minOf(dp(if (landscape) 760 else 620), metrics.widthPixels - dp(44)).coerceAtLeast(1)
        views.translated.maxWidth = width
        views.translated.maxLines = if (landscape) 1 else 2
        views.original.maxWidth = width
        if (!dragged) params.x = 0
        params.y = if (dragged) params.y.coerceIn(0, (metrics.heightPixels - dp(94)).coerceAtLeast(0))
            else (metrics.heightPixels * if (landscape) 0.08f else 0.12f).roundToInt()
        layoutText(preservePosition = true)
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

    fun restore(ja: String, zh: String) {
        pending?.let(handler::removeCallbacks)
        pending = null
        if (zh.isBlank()) {
            handler.removeCallbacks(hideTools)
            views.tools.isVisible = false
            hide()
            return
        }
        source = ja
        translation = zh
        layoutText()
    }

    private fun layoutText(preservePosition: Boolean = false) {
        val start = if (preservePosition) pages.getOrNull(page)?.start ?: 0 else 0
        views.translated.textSize = sizes[sizeIndex].toFloat()
        updateLabels()
        handler.removeCallbacks(advance)
        pages = CaptionPages.split(translation, views.translated.paint, views.translated.maxWidth, views.translated.maxLines)
        page = pages.indexOfLast { it.start <= start }.coerceAtLeast(0)
        if (pages.isNotEmpty()) showPage()
    }

    private fun showPage() {
        expires = false
        shownAt = SystemClock.uptimeMillis()
        val text = pages[page].text(translation)
        views.translated.text = text
        views.root.isVisible = true
        val duration = if (page < pages.lastIndex) (700L + text.length * 85L).coerceIn(1400L, 3200L)
            else (1800L + text.length * 95L).coerceIn(2800L, 5200L)
        handler.postDelayed(advance, duration)
    }

    private fun hide() {
        handler.removeCallbacks(advance)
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
