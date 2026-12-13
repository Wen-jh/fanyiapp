package com.wenjh.fanyiapp

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CaptionPipelineTest {
    @Test fun captionRetryRejectsKanaAndRemovesRepeatedLines() = runBlocking {
        val calls = mutableListOf<Int>()
        val engine = HyMtTranslationEngine(object : Inference {
            override suspend fun prepare(progress: (String) -> Unit) {}
            override suspend fun generate(prompt: String, maxTokens: Int): String {
                calls += maxTokens
                return if (calls.size == 1) "おはよう" else "早上好。\n早上好。"
            }
        })
        val result = engine.translate("おはよう", LanguagePair.subtitles, live = true)
        assertFalse(result.uncertain)
        assertEquals("早上好。", result.text)
        assertEquals(listOf(32, 32), calls)
    }

    @Test fun longDialogueKeepsOnePromptAndHasRoomForACompleteTranslation() = runBlocking {
        val source = "この建物は昔から町の人たちに愛されていて、".repeat(4) + "来年も使う予定です。"
        val engine = HyMtTranslationEngine(object : Inference {
            override suspend fun prepare(progress: (String) -> Unit) {}
            override suspend fun generate(prompt: String, maxTokens: Int): String {
                assertTrue(prompt.endsWith(source))
                assertEquals(192, maxTokens)
                return "这座建筑一直深受当地居民喜爱，明年仍将继续使用。"
            }
        })
        assertFalse(engine.translate(source, LanguagePair.subtitles, live = true).uncertain)
    }

    @Test fun repeatedLineCanReappearAfterSilenceWithoutReinference() = runBlocking {
        var time = 0L
        var calls = 0
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        val seen = mutableListOf<String>()
        try {
            val pipe = IncrementalTranslationPipeline(worker, { calls++; "你好" },
                { _, t -> seen.add(t) }, { fail() }, { time })
            for (instant in listOf(0L, 300L, 5000L)) {
                time = instant
                pipe.offer(AsrEvent.Final("こんにちは"), instant)
                repeat(6) { yield() }
            }
            withTimeout(2000) { while (seen.size < 2) yield() }
            assertEquals(2, seen.size)
            assertEquals(1, calls)
        } finally { worker.cancel() }
    }

    @Test fun sentenceModeSkipsSpeculativePassButKeepsFinal() = runBlocking {
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        val calls = mutableListOf<String>()
        try {
            val pipe = IncrementalTranslationPipeline(worker, { calls.add(it); it }, { _, _ -> }, { fail() },
                previewEnabled = false)
            pipe.offer(AsrEvent.Partial("明日は晴れです"), 100)
            delay(250)
            assertTrue(calls.isEmpty())
            pipe.offer(AsrEvent.Final("明日は晴れですか"), 400)
            withTimeout(2000) { while (calls.isEmpty()) yield() }
            assertEquals(listOf("明日は晴れですか"), calls)
        } finally { worker.cancel() }
    }

    @Test fun stableBoundaryKeepsConjunctionsNegationAndEmbeddedQuestions() {
        val s = "晴れですが明日は雨ですか"
        assertEquals(0, JapaneseCaptions.boundary(s, s.length, true))
        assertTrue(JapaneseCaptions.complete(s))
        assertEquals(0, JapaneseCaptions.boundary("晴れです明日", 5, false))
        assertEquals(4, JapaneseCaptions.boundary("晴れです明日", 6, false))
        val connected = listOf(
            "今日は雨ですから窓を閉めてください",
            "今まで知りませんでしたが昨日の会議で聞きました",
            "明日来ますかと聞かれました",
            "「明日来ますか？」と聞かれました",
            "この建物が建てられた時にはInternationalに参加する人が増えていた",
            "風".repeat(27) + "😀" + "空".repeat(10)
        )
        connected.forEach { assertEquals(it, 0, JapaneseCaptions.boundary(it, it.length, true)) }
        val twoSentences = "明日は雨です。傘を持っていきます。"
        assertEquals("明日は雨です。".length, JapaneseCaptions.boundary(twoSentences, twoSentences.length, true))
        assertEquals("午後3時です New York", JapaneseCaptions.normalize("午後 3 時 です  New  York"))
    }

    @Test fun correctionWithdrawsThePreviewAndRestoresConfirmedDialogue() = runBlocking {
        val restored = CompletableDeferred<Pair<String, String>>()
        val shown = mutableListOf<String>()
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipe = IncrementalTranslationPipeline(worker, { "译文$it" }, { ja, _ -> shown.add(ja) }, { fail() },
                restore = { ja, zh -> restored.complete(ja to zh) })
            pipe.offer(AsrEvent.Final("はい"), 0)
            withTimeout(2000) { while (shown.size < 1) yield() }
            pipe.offer(AsrEvent.Partial("今日は雨です"), 500)
            withTimeout(2000) { while (shown.size < 2) yield() }
            pipe.offer(AsrEvent.Partial("今日は雨ですから窓を"), 1000)
            assertEquals("はい" to "译文はい", withTimeout(2000) { restored.await() })
            val final = "今日は雨ですから窓を閉めてください"
            pipe.offer(AsrEvent.Final(final), 1500)
            withTimeout(2000) { while (shown.size < 3) yield() }
            assertEquals(listOf("はい", "今日は雨です", final), shown)
        } finally { worker.cancel() }
    }

    @Test fun newDialogueCancelsAnOlderFinalStillRunningAfterThreeSeconds() = runBlocking {
        var now = 0L
        val entered = CompletableDeferred<Unit>()
        val shown = CompletableDeferred<String>()
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipe = IncrementalTranslationPipeline(worker, {
                if (it == "一") { entered.complete(Unit); awaitCancellation() }
                it
            }, { line, _ -> shown.complete(line) }, { fail() }, { now })
            pipe.offer(AsrEvent.Final("一"), now)
            withTimeout(2000) { entered.await() }
            now = 3100L
            pipe.offer(AsrEvent.Final("二"), now)
            assertEquals("二", withTimeout(2000) { shown.await() })
        } finally { worker.cancel() }
    }

    @Test fun growingPartialOnlyTranslatesStableClausesOnce() = runBlocking {
        val calls = mutableListOf<String>()
        val display = mutableListOf<String>()
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipeline = IncrementalTranslationPipeline(worker, { calls.add(it); "译文" },
                { s, _ -> display.add(s) }, { fail("unexpected failure") })
            listOf("明日", "明日 は 晴れ", "明日 は 晴れ です", "明日は晴れです午後", "明日は晴れです午後から").forEachIndexed { i, s ->
                pipeline.offer(AsrEvent.Partial(s), 1000L * i)
            }
            withTimeout(2000) { while (display.isEmpty()) yield() }
            pipeline.offer(AsrEvent.Final("明日は晴れです午後から出かけましょう"), 5100)
            withTimeout(2000) { while (display.size < 2) yield() }
            assertEquals(listOf("明日は晴れです", "午後から出かけましょう"), display)
            assertEquals(display, calls)
        } finally { worker.cancel() }
    }

    @Test fun shortPauseJoinsDependentPhraseButNotSeparateReplies() = runBlocking {
        val seen = mutableListOf<String>()
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipe = IncrementalTranslationPipeline(worker, { it }, { s, _ -> seen.add(s) }, { fail() })
            pipe.offer(AsrEvent.Final("今日 は"), 100)
            pipe.offer(AsrEvent.Partial("お休み"), 600)
            pipe.offer(AsrEvent.Final("お休みです"), 1100)
            pipe.offer(AsrEvent.Final("はい"), 1700)
            withTimeout(2000) { while (seen.size < 2) yield() }
            assertEquals(listOf("今日はお休みです", "はい"), seen)
        } finally { worker.cancel() }
    }

    @Test fun finalCancelsObsoleteInferenceAndDisplaysOnlyCorrectedPair() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val shown = CompletableDeferred<String>()
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipe = IncrementalTranslationPipeline(worker, {
                if (it == "今日は晴れです") {
                    started.complete(Unit)
                    awaitCancellation()
                }
                "今天下雨。"
            }, { s, t -> shown.complete("$s/$t") }, { fail() })
            pipe.offer(AsrEvent.Partial("今日は晴れです"), 1000)
            withTimeout(2000) { started.await() }
            pipe.offer(AsrEvent.Final("今日は雨です"), 1500)
            assertEquals("今日は雨です/今天下雨。", withTimeout(2000) { shown.await() })
        } finally { worker.cancel() }
    }

    @Test fun slowInferenceSkipsStaleBacklogAndRecoversFromFailure() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        var time = 0L
        val worker = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipe = IncrementalTranslationPipeline(worker, {
                if (it == "一") { entered.complete(Unit); go.await() }
                if (it == "失敗") error("bad result")
                it
            }, { s, _ -> seen.add(s) }, { seen.add("retry") }, { time })
            pipe.offer(AsrEvent.Final("一"), 0)
            withTimeout(2000) { entered.await() }
            listOf("二", "三", "四").forEach { pipe.offer(AsrEvent.Final(it), 0) }
            time = 5000
            go.complete(Unit)
            withTimeout(2000) { while (seen.isEmpty()) yield() }
            assertEquals(listOf("四"), seen)
            pipe.offer(AsrEvent.Final("失敗"), time)
            withTimeout(2000) { while ("retry" !in seen) yield() }
            pipe.offer(AsrEvent.Final("五"), time)
            withTimeout(2000) { while ("五" !in seen) yield() }
            assertEquals(listOf("四", "retry", "五"), seen)
        } finally { worker.cancel() }
    }
}
