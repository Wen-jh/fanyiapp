package com.wenjh.fanyiapp

import android.os.Looper
import android.text.StaticLayout
import android.text.TextPaint
import android.view.LayoutInflater
import android.view.View
import com.wenjh.fanyiapp.databinding.OverlaySubtitleBinding
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h800dp")
class SubtitleWindowTest {
    @Test fun defaultOverlayHasNoToolbarOrSourceAndLimitedHeight() {
        val binding = OverlaySubtitleBinding.inflate(LayoutInflater.from(RuntimeEnvironment.getApplication()))
        assertEquals(View.GONE, binding.tools.visibility)
        assertEquals(View.GONE, binding.original.visibility)
        assertEquals(1, binding.original.maxLines)
        assertEquals(2, binding.translated.maxLines)
    }

    @Test fun gesturesAndExpiryKeepTheLatestPairTogether() {
        val app = RuntimeEnvironment.getApplication()
        val views = OverlaySubtitleBinding.inflate(LayoutInflater.from(app))
        var stopped = false
        val window = SubtitleWindow(app, views) { stopped = true }
        val main = shadowOf(Looper.getMainLooper())
        try {
            window.render("朝です", "早上了")
            views.root.performClick()
            views.toggle.performClick()
            assertEquals("朝です", views.original.text.toString())
            assertEquals(View.VISIBLE, views.original.visibility)
            window.render("昼です", "中午了")
            window.render("夜です", "晚上了")
            assertEquals("早上了", views.translated.text.toString())
            main.idleFor(Duration.ofMillis(1150))
            assertEquals("夜です", views.original.text.toString())
            assertEquals("晚上了", views.translated.text.toString())
            main.idleFor(Duration.ofSeconds(5))
            assertEquals(View.GONE, views.tools.visibility)
            assertEquals(View.GONE, views.root.visibility)
            window.render("朝です", "又到早上了")
            assertEquals(View.VISIBLE, views.root.visibility)
            views.root.performClick()
            views.close.performClick()
            assertTrue(stopped)
        } finally { window.close() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun longTextPaginatesWithoutLosingCharactersInPortraitAndLandscape() {
        val paint = TextPaint().apply { textSize = 38f }
        val text = "早上好。今天的天气很好，想一起去公园看看吗？我们可以带上相机，顺路买些水果。".repeat(3)
        for ((width, lines) in listOf(360 to 2, 720 to 1, 1100 to 1)) {
            val pages = CaptionPages.split(text, paint, width, lines)
            assertTrue(pages.size > 1)
            assertEquals(text, pages.joinToString("") { it.text(text) })
            for (page in pages.map { it.text(text) }) {
                assertTrue(StaticLayout.Builder.obtain(page, 0, page.length, paint, width).build().lineCount <= lines)
            }
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscapeShowsOneLineAndResizingPreservesTheCurrentSentence() {
        RuntimeEnvironment.setQualifiers("zh-rCN-w800dp-h360dp-land")
        val app = RuntimeEnvironment.getApplication()
        val views = OverlaySubtitleBinding.inflate(LayoutInflater.from(app))
        val window = SubtitleWindow(app, views) {}
        try {
            window.render("一つ、二つ。", "字幕第一句。字幕第二句。")
            assertEquals(1, views.translated.maxLines)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1700))
            assertEquals("字幕第二句。", views.translated.text.toString())
            views.size.performClick()
            assertEquals("字幕第二句。", views.translated.text.toString())
            RuntimeEnvironment.setQualifiers("zh-rCN-w360dp-h800dp-port")
            window.resize()
            assertEquals(2, views.translated.maxLines)
            assertEquals("字幕第二句。", views.translated.text.toString())
        } finally { window.close() }
    }
}
