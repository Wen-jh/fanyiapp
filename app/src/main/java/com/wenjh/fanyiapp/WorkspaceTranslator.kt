package com.wenjh.fanyiapp

import com.google.mlkit.nl.languageid.LanguageIdentification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

internal class WorkspaceTranslator(
    private val hyMt: HyMtTranslationEngine,
    private val indic: IndicTranslationEngine
) {
    suspend fun detectSource(pair: LanguagePair, text: String): Language? {
        if (pair.source.code != "auto") return pair.source
        if (text.isBlank()) return null
        val script = HyMtLanguageSupport.detectLanguageByScript(text)
        if (pair.target.code != "ne" && text.none { it in '\u0900'..'\u097f' && it.isLetter() }) {
            return script
        }
        val client = LanguageIdentification.getClient()
        try {
            return HyMtLanguageSupport.findByCode(client.identifyLanguage(text).await()) ?: script
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return script
        } finally {
            client.close()
        }
    }

    suspend fun translate(
        text: String,
        pair: LanguagePair,
        status: (String) -> Unit,
        progress: (Int, Int) -> Unit
    ): Translation {
        val detected = detectSource(pair, text)
        if (pair.target.code == "ne" && detected?.code == "ne") return Translation(text.trim(), false)
        if (detected?.code != "ne" && pair.target.code != "ne") {
            hyMt.prepare(status)
            return hyMt.translate(text, pair, progress = progress)
        }

        val parts = HyMtTranslationEngine.splitForTranslation(text, 180, extraSentenceEndings = "।॥")
        require(parts.isNotEmpty()) { "请输入需要翻译的文字" }
        val english = HyMtLanguageSupport.defaultSource
        val intoNepali = pair.target.code == "ne"
        val bridge = when {
            intoNepali && detected?.code != "en" ->
                LanguagePair(pair.source, english)
            !intoNepali && pair.target.code != "en" ->
                LanguagePair(english, pair.target)
            else -> null
        }
        if (bridge != null) hyMt.prepare(status)
        var uncertain = false
        val result = parts.mapIndexed { i, part ->
            progress(i + 1, parts.size)
            val original = part.text
            if (original.codePoints().noneMatch(Character::isLetter)) {
                return@mapIndexed HyMtTranslationEngine.TranslatedSegment(original, part.breakType)
            }
            val englishInput = if (intoNepali && bridge != null) {
                val first = hyMt.translate(original, bridge)
                check(!first.uncertain) { "英语中转译文不完整，请核对原文语言后重试" }
                first.text
            } else original
            val indicOutput = indic.translate(englishInput, intoNepali, status)
            check(indicOutput.text.isNotBlank()) { "尼泊尔语模型未生成译文，请缩短原文后重试" }
            uncertain = uncertain || indicOutput.uncertain ||
                !HyMtLanguageSupport.outputMatchesTarget(indicOutput.text, if (intoNepali) "ne" else "en", englishInput)
            val translated = if (!intoNepali && bridge != null) {
                val last = hyMt.translate(indicOutput.text, bridge)
                uncertain = uncertain || last.uncertain
                last.text
            } else indicOutput.text
            HyMtTranslationEngine.TranslatedSegment(translated, part.breakType)
        }
        return Translation(HyMtTranslationEngine.mergeTranslatedSegments(result), uncertain)
    }
}
