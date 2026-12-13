package com.wenjh.fanyiapp

object HyMtResultParser {
    private val prefix = Regex("^(翻译如下|译文|翻译|中文|Translation)[:：]\\s*", RegexOption.IGNORE_CASE)

    fun clean(rawOutput: String): String {
        val lines = rawOutput.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val start = lines.indexOfFirst { prefix.containsMatchIn(it) }
        if (start < 0) return lines.joinToString("\n")
        return lines.drop(start).takeWhile { !it.startsWith("说明：") }
            .joinToString("\n").replaceFirst(prefix, "").trim()
    }
}
