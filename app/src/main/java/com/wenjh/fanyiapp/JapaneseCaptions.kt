package com.wenjh.fanyiapp

/** Vosk returns a growing, revisable transcript, with spaces between Japanese tokens. */
internal object JapaneseCaptions {
    private val spaces = Regex("\\s+")
    private val tokenGap = Regex("(?<=[\\p{IsHan}ぁ-ヿ]) (?=[\\p{IsHan}ぁ-ヿ0-9])|(?<=[0-9]) (?=[\\p{IsHan}ぁ-ヿ])")
    private val punctuation = Regex("[。！？!?]+[」』”’）)]*")
    private val ending = Regex("(?:ませんでした|でした|ました|ません|です|ます|ください|だったんだ|だった|だよ|だね)(?:かね|か|よね|ね|よ)?+")
    private val continuation = Regex("^(?:から|ら|が|け|の|と|って|し|な|れ|よ|ね|ん|か|でし|まし|ます|ません|[、，,。！？!?」』”’）)])")
    private val open = Regex("(?:は|を|の|が|て|に|と|で|この|その|あの)$")
    private val dependentClause = Regex("(?:ので|から|けど|けれど|けれども|ですが|ますが|という|そして)$")

    fun normalize(raw: String) = raw.trim().replace(spaces, " ").replace(tokenGap, "")
    fun dangling(text: String) = text !in greetings &&
        (dependentClause.containsMatchIn(text) || (text.length in 2..16 && open.containsMatchIn(text)))
    private val greetings = setOf("こんにちは", "こんばんは", "ではまた", "どういたしまして", "待って", "やめて", "助けて")
    fun complete(text: String) = text.length >= 5 &&
        (punctuation.findAll(text).any { it.range.last == text.lastIndex } ||
            ending.findAll(text).any { it.range.last == text.lastIndex })

    /** Only commit a prefix after a second observation, with a little right context. */
    fun boundary(text: String, stable: Int, final: Boolean): Int {
        fun findEnd(pattern: Regex): Int? = pattern.findAll(text)
            .map { it.range.last + 1 }
            .firstOrNull { end ->
                end < text.length && end <= stable && (final || end + 2 <= stable) &&
                    !continuation.containsMatchIn(text.substring(end).trimStart())
            }
        return findEnd(punctuation) ?: findEnd(ending) ?: 0
    }
}
