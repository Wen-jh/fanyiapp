package com.wenjh.fanyiapp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalTranslationPipelineTest {
    @Test fun finalDoesNotWaitForPartialThrottle() = runBlocking {
        val results = mutableListOf<String>()
        val pipeline = IncrementalTranslationPipeline(
            this, { "翻译:$it" }, { _, zh -> results.add(zh) }, { error("translation failed") }
        )
        pipeline.offer(AsrEvent.Final("こんにちは"), 1000)
        yield()
        assertEquals(listOf("翻译:こんにちは"), results)
    }

    @Test fun identicalFinalPromotesRunningPartialInsteadOfTranslatingTwice() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val results = mutableListOf<String>()
        var calls = 0
        val pipeline = IncrementalTranslationPipeline(this, { text ->
            calls++
            started.complete(Unit)
            gate.await()
            "译文:$text"
        }, { _, zh -> results.add(zh) }, { error("translation failed") })
        pipeline.offer(AsrEvent.Partial("今日はいい天気です"), 1000)
        delay(165) // stabilize the partial
        started.await()
        pipeline.offer(AsrEvent.Final("今日はいい天気です"), 1190)
        gate.complete(Unit)
        yield()
        assertEquals(1, calls)
        assertEquals(listOf("译文:今日はいい天気です"), results)
    }

    @Test fun newPartialCancelsSlowGuessAndOnlyPublishesNewest() = runBlocking {
        val results = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val pipeline = IncrementalTranslationPipeline(this, { text ->
            if (text == "最初の字幕です") {
                started.complete(Unit)
                delay(1000)
            }
            "译文:$text"
        }, { _, zh -> results.add(zh) }, { error("translation failed") })
        pipeline.offer(AsrEvent.Partial("最初の字幕です"), 1000)
        delay(165)
        started.await()
        pipeline.offer(AsrEvent.Partial("新しい字幕です"), 1500)
        delay(10)
        assertEquals(listOf("译文:新しい字幕です"), results)
    }

    @Test fun stalePartialNeverOverridesNewerFinal() = runBlocking {
        val results = mutableListOf<String>()
        val pipeline = IncrementalTranslationPipeline(this, { text ->
            if (text == "古い字幕です") delay(300)
            "译文:$text"
        }, { _, zh -> results.add(zh) }, { error("translation failed") })
        pipeline.offer(AsrEvent.Partial("古い字幕です"), 1000)
        delay(165)
        pipeline.offer(AsrEvent.Final("確定した字幕です"), 1250)
        delay(20)
        assertEquals(listOf("译文:確定した字幕です"), results)
    }

    @Test fun normalizeVoskJapaneseSpacing() = runBlocking {
        val inputs = mutableListOf<String>()
        val pipeline = IncrementalTranslationPipeline(this, { ja ->
            inputs += ja
            "你好"
        }, { _, _ -> }, { error("translation failed") })
        pipeline.offer(AsrEvent.Final("今 何 時 です か"), 1000)
        yield()
        assertEquals(listOf("今何時ですか"), inputs)
    }

    @Test fun successiveSameSentenceUsesCache() = runBlocking {
        var calls = 0
        val pipeline = IncrementalTranslationPipeline(this, {
            calls++
            "你好"
        }, { _, _ -> }, { error("translation failed") })
        pipeline.offer(AsrEvent.Final("こんにちは"), 1000)
        yield()
        pipeline.offer(AsrEvent.Final("こんにちは"), 2000)
        yield()
        assertEquals(1, calls)
    }
}
