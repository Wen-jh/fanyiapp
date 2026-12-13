package com.wenjh.fanyiapp

import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class OfflineIntegrationTest {
    @Test fun truncatedModelIsNeverInstalledAndCorruptCacheIsReplaced() {
        val dir = createTempDirectory().toFile()
        val good = "GGUF012345".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) }
        val file = File(dir, "test.gguf")
        fun install(bytes: ByteArray) = VerifiedAsset.install(file, good.size.toLong(), hash, { bytes.inputStream() }) {}
        try {
            assertThrows(IllegalStateException::class.java) { install(good.copyOf(4)) }
            assertFalse(file.exists())
            assertEquals(0, dir.listFiles()!!.size)
            file.writeBytes(ByteArray(good.size))
            assertArrayEquals(good, install(good).readBytes())
            assertArrayEquals(good, install(ByteArray(0)).readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun detectingAndSwappingNeverPutsAutoInTarget() {
        val auto = LanguagePair.restore("invalid", "auto")
        assertEquals("auto", auto.source.code)
        assertEquals("zh", auto.target.code)
        assertEquals(LanguagePair.restore("zh", "ja"), auto.swap("おはよう"))
        assertEquals("en", auto.swap("test").target.code)
        assertEquals("zh", auto.select(auto.target, true).source.code)
        assertEquals("auto", LanguagePair.restore("ja", "ja").source.code)
    }

    @Test fun retryAndCancellation() = runBlocking {
        var calls = 0
        val translator = HyMtTranslationEngine(object : Inference {
            override suspend fun prepare(progress: (String) -> Unit) {}
            override suspend fun generate(prompt: String, maxTokens: Int): String {
                calls++
                return when (calls) {
                    1 -> "wrong script"
                    2 -> "译文：早上好"
                    else -> throw CancellationException()
                }
            }
        })
        val pair = LanguagePair.subtitles
        assertEquals("早上好", translator.translate("おはよう", pair).text)
        assertEquals(2, calls)
        try {
            translator.translate("おはよう", pair)
            fail("cancellation swallowed")
        } catch (_: CancellationException) {
            assertEquals(3, calls)
        }
    }

    @Test fun nepaliIsAvailableInTheWorkspaceWithDevanagariOcr() {
        val fromNepali = LanguagePair.restore("ne", "zh")
        val intoNepali = fromNepali.swap("")
        assertTrue(fromNepali.source in HyMtLanguageSupport.sourceLanguages)
        assertTrue(intoNepali.target in HyMtLanguageSupport.targetLanguages)
        assertEquals("ne", intoNepali.target.code)
        assertEquals(HyMtLanguageSupport.OcrScript.DEVANAGARI, fromNepali.source.ocrScript)
        assertTrue(PhotoReader.supported(fromNepali.source))
        assertTrue(HyMtLanguageSupport.outputMatchesTarget("काठमाडौँ", "ne"))
        assertFalse(HyMtLanguageSupport.outputMatchesTarget("加德满都", "ne"))
        assertEquals(LanguagePair.restore("ja", "zh"), LanguagePair.subtitles)
    }

    @Test fun neverCutsUtf16PairsOrExceedsBudget() {
        val text = "abc😀def。hi😀"
        val parts = HyMtTranslationEngine.splitForTranslation(text, 4)
        assertEquals(text, parts.joinToString("") { it.text })
        assertTrue(parts.all { it.text.length <= 4 && !it.text.last().isHighSurrogate() })
    }

    @Test fun finalReplacesInflightPartialWithoutStarvingNextSentence() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val wait = CompletableDeferred<Unit>()
        val output = mutableListOf<String>()
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val pipeline = IncrementalTranslationPipeline(scope, {
                ready.complete(Unit)
                wait.await()
                "译文"
            }, { source, _ -> output += source }, { fail("unexpected failure") })
            pipeline.offer(AsrEvent.Partial("今日はいい天気です"), 1000)
            withTimeout(2000) { ready.await() }
            pipeline.offer(AsrEvent.Final("今日は いい 天気ですね"), 1020)
            pipeline.offer(AsrEvent.Final("はい"), 1100)
            wait.complete(Unit)
            withTimeout(2000) { while (output.size < 2) yield() }
            assertEquals(listOf("今日はいい天気ですね", "はい"), output)
        } finally { scope.cancel() }
    }
}
