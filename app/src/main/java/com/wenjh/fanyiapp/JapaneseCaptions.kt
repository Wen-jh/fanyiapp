package com.wenjh.fanyiapp

/** Vosk returns a growing, revisable transcript, with spaces between Japanese tokens. */
internal object JapaneseCaptions {
    private val spaces = Regex("\\s+")
    private val tokenGap = Regex("(?<=[\\p{IsHan}ぁ-ヿ]) (?=[\\p{IsHan}ぁ-ヿ0-9])|(?<=[0-9]) (?=[\\p{IsHan}ぁ-ヿ])")
    private val terminal = Regex("。|[！？!?]+|(?:でした|ました|ません|です|ます|ください|だったんだ|だった|だよ|だね)(?:か|よね|ね|よ)?(?![かがけのとしなれよね])")
    private val link = Regex("(?:けれども|けれど|ですが|ますが|なので|ので|けど|から|そして|それで|、|，|,)")
    private val open = Regex("(?:は|を|の|が|て|に|と|で|ので|から|けど|けれど|けれども|という|そして|この|その|あの)$")

    fun normalize(raw: String) = raw.trim().replace(spaces, " ").replace(tokenGap, "")
    fun dangling(text: String) = text.length in 2..16 && text !in greetings && open.containsMatchIn(text)
    private val greetings = setOf("こんにちは", "こんばんは", "ではまた", "どういたしまして", "待って", "やめて", "助けて")
    fun complete(text: String) = text.length >= 5 && terminal.findAll(text).any { it.range.last == text.lastIndex }

    /** Only commit a prefix after a second observation, with a little right context. */
    fun boundary(text: String, stable: Int, final: Boolean): Int {
        fun findEnd(pattern: Regex, min: Int): Int? = pattern.findAll(text)
            .map { it.range.last + 1 }
            .firstOrNull { end ->
                end >= min && end <= stable && end < text.length &&
                    (final || end + 2 <= stable) && text[end] !in "。！？!?"
            }
        findEnd(terminal, 1)?.let { return it }
        if (stable >= 21) findEnd(link, 9)?.takeIf { text.length - it >= 5 }?.let { return it }
        if (stable < 36) return 0
        val cut = (28 downTo 17).firstOrNull { text[it - 1] in "はがでにをとて" } ?: 28
        return if (text[cut - 1].isHighSurrogate()) cut - 1 else cut
    }
}
