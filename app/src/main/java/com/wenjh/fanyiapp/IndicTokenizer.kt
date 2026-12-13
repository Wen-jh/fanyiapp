package com.wenjh.fanyiapp

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.json.JSONObject

internal class IndicTokenizer(
    config: JSONObject,
    targetVocabulary: JSONObject,
    private val fromEnglish: Boolean
) {
    private val vocab = config.getJSONObject("model").getJSONObject("vocab").let { entries ->
        entries.keys().asSequence().associateWith(entries::getInt)
    }
    private val mergeRanks = config.getJSONObject("model").getJSONArray("merges").let { merges ->
        (0 until merges.length()).associateBy { index ->
            val pair = merges.getJSONArray(index)
            pair.getString(0) + " " + pair.getString(1)
        }
    }
    private val targetPieces = targetVocabulary.keys().asSequence().associateBy(targetVocabulary::getInt)
    private val normalize = SentencePieceNormalizer(
        config.getJSONObject("normalizer").getJSONArray("normalizers").getJSONObject(0)
            .getString("precompiled_charsmap")
    )

    fun encode(text: String): LongArray {
        // The two language tags precede the input and are never split into subwords.
        val english = 4L
        val nepali = if (fromEnglish) 190L else 175L
        val cleaned = normalize.apply(text).replace(punctuation, " $0 ").trim()
        return buildList {
            add(if (fromEnglish) english else nepali)
            add(if (fromEnglish) nepali else english)
            for (word in cleaned.split(whitespace)) {
                if (word.isEmpty()) continue
                for (piece in splitWord("▁$word")) {
                    val id = vocab[piece]?.toLong()?.takeIf { it < sourceVocabularySize } ?: UNKNOWN
                    if (id != UNKNOWN || last() != UNKNOWN) add(id)
                }
            }
            add(EOS)
        }.toLongArray()
    }

    fun decode(tokens: List<Long>): String = buildString {
        for (token in tokens) {
            if (token > UNKNOWN) append(targetPieces[token.toInt()] ?: "")
        }
    }.replace('▁', ' ').trim()
        .replace(outputPunctuation, "$1")
        .replace(decimalSpaces, "$1")

    private val sourceVocabularySize = if (fromEnglish) 32322L else 122706L

    private fun splitWord(word: String): List<String> {
        val pieces = mutableListOf<String>()
        var offset = 0
        while (offset < word.length) {
            val end = offset + Character.charCount(word.codePointAt(offset))
            pieces.add(word.substring(offset, end))
            offset = end
        }
        while (pieces.size > 1) {
            var bestIndex = -1
            var bestRank = Int.MAX_VALUE
            for (index in 0 until pieces.lastIndex) {
                val rank = mergeRanks[pieces[index] + " " + pieces[index + 1]] ?: continue
                if (rank < bestRank) {
                    bestRank = rank
                    bestIndex = index
                }
            }
            if (bestIndex < 0) break
            pieces[bestIndex] += pieces.removeAt(bestIndex + 1)
        }
        return pieces
    }

    companion object {
        const val EOS = 2L
        const val UNKNOWN = 3L
        private val punctuation = Regex("[।॥!?;(),:：\"“”‘’]|(?<!\\p{Nd})[.,]|[.,](?!\\p{Nd})")
        private val whitespace = Regex("[\\p{Z}\\s]+")
        private val outputPunctuation = Regex("\\s+([।॥!?;,.:%)\\]])")
        private val decimalSpaces = Regex("(?<=\\p{Nd})([.,:])\\s+(?=\\p{Nd})")
    }
}

/** SentencePiece's precompiled normalizer stores UTF-8 rewrites in a double-array trie. */
private class SentencePieceNormalizer(encoded: String) {
    private val data = Base64.getDecoder().decode(encoded)
    private val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val trieBytes = header.int
    private val trie = IntArray(trieBytes / Int.SIZE_BYTES) { header.int }
    private val textOffset = Int.SIZE_BYTES + trieBytes

    private fun offset(unit: Int) = (unit ushr 10) shl ((unit and 512) ushr 6)

    fun apply(text: String): String {
        val input = text.toByteArray(Charsets.UTF_8)
        val normalized = ByteArrayOutputStream(input.size)
        var start = 0
        while (start < input.size) {
            var node = offset(trie[0])
            var end = start
            var replacement = -1
            for (i in start until input.size) {
                val label = input[i].toInt() and 255
                val unit = trie.getOrNull(node xor label) ?: break
                if (unit and (Int.MIN_VALUE or 255) != label) break
                node = node xor label xor offset(unit)
                if (unit and 256 != 0) {
                    replacement = textOffset + (trie[node] and Int.MAX_VALUE)
                    end = i + 1
                }
            }
            if (replacement < 0) {
                normalized.write(input[start].toInt())
                start++
            } else {
                while (data[replacement] != 0.toByte()) {
                    normalized.write(data[replacement++].toInt())
                }
                start = end
            }
        }
        return normalized.toString(Charsets.UTF_8.name())
    }
}
