package com.wenjh.fanyiapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class Translation(val text: String, val uncertain: Boolean)

/** Pure translation policy, independent of Activities and the audio capture loop. */
internal class HyMtTranslationEngine(
    private val inference: Inference,
    private val simplify: (String) -> String = { it }
) {
    suspend fun prepare(progress: (String) -> Unit = {}) = inference.prepare(progress)

    suspend fun translate(
        text: String,
        pair: LanguagePair,
        live: Boolean = false,
        progress: (Int, Int) -> Unit = { _, _ -> }
    ): Translation = withContext(Dispatchers.Default) {
        val parts = splitForTranslation(text)
        require(parts.isNotEmpty()) { "请输入需要翻译的文字" }
        var uncertain = false
        val translated = parts.mapIndexed { index, part ->
            currentCoroutineContext().ensureActive()
            progress(index + 1, parts.size)
            val target = pair.target
            val source = pair.source.takeUnless { it.code == "auto" }?.promptName
            val caption = live && pair == LanguagePair.subtitles
            val limit = if (caption) (part.text.length * 2 + 16).coerceIn(32, 192) else if (live) 96 else 384
            fun matches(value: String) = HyMtLanguageSupport.outputMatchesTarget(value, target.code, part.text)
            val prompt = if (caption) "将以下日语翻译成简体中文，只输出译文。\n\n${part.text}"
                else HyMtPromptBuilder.build(part.text, source, target.promptName)
            var output = HyMtResultParser.clean(inference.generate(prompt, limit))
            if (!matches(output) && (!live || output.isEmpty() || caption)) {
                currentCoroutineContext().ensureActive()
                val strict = HyMtPromptBuilder.buildStrict(part.text, target.promptName, target.uiLabel)
                val retry = HyMtResultParser.clean(inference.generate(strict, limit))
                if (retry.isNotEmpty()) output = retry
            }
            check(output.isNotBlank()) { "模型没有返回译文，请缩短原文并重试" }
            if (!matches(output)) uncertain = true
            val result = if (target.code == "zh") simplify(output) else output
            val clean = if (caption) result.lineSequence().map(String::trim).filter(String::isNotEmpty)
                .fold(mutableListOf<String>()) { lines, line ->
                    if (lines.lastOrNull() != line) lines.add(line)
                    lines
                }.joinToString("\n") else result
            TranslatedSegment(clean, part.breakType)
        }
        Translation(mergeTranslatedSegments(translated), uncertain)
    }

    internal data class TranslationSegment(val text: String, val breakType: SegmentBreakType)
    internal data class TranslatedSegment(val text: String, val breakType: SegmentBreakType)
    internal enum class SegmentBreakType { PARAGRAPH, CONTINUATION }

    companion object {
        internal fun splitForTranslation(
            text: String, maxCharsPerSegment: Int = 240, extraSentenceEndings: String = ""
        ): List<TranslationSegment> = buildList {
            require(maxCharsPerSegment >= 2)
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            for (raw in normalized.split(Regex("\\n[ \\t]*\\n+"))) {
                val paragraph = raw.trim()
                var start = 0
                while (start < paragraph.length) {
                    var end = minOf(start + maxCharsPerSegment, paragraph.length)
                    if (end < paragraph.length) {
                        val low = start + maxCharsPerSegment / 2
                        val positions = end - 1 downTo low
                        val boundary = positions.firstOrNull {
                            paragraph[it] in "\n.!?。！？;；" || paragraph[it] in extraSentenceEndings
                        }
                            ?: positions.firstOrNull { paragraph[it] in ",，:：、 " }
                        if (boundary != null) end = boundary + 1
                        if (paragraph[end - 1].isHighSurrogate()) end--
                    }
                    val part = paragraph.substring(start, end).trim()
                    if (part.isNotEmpty()) {
                        val type = if (start == 0) SegmentBreakType.PARAGRAPH else SegmentBreakType.CONTINUATION
                        add(TranslationSegment(part, type))
                    }
                    start = end
                    while (start < paragraph.length && paragraph[start].isWhitespace()) start++
                }
            }
        }

        internal fun mergeTranslatedSegments(segments: List<TranslatedSegment>): String = buildString {
            for ((text, type) in segments) {
                if (text.isBlank()) continue
                if (isNotEmpty()) {
                    if (type == SegmentBreakType.PARAGRAPH) append("\n\n")
                    else if (!compact(last()) && !compact(text.first())) append(' ')
                }
                append(text.trim())
            }
        }

        private fun compact(char: Char) = char in '\u3000'..'\u30ff' || char in '\u3400'..'\u9fff' ||
            char in "，。！？：；、"
    }
}
