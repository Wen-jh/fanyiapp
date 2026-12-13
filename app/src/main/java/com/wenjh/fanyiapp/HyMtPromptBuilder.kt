package com.wenjh.fanyiapp

object HyMtPromptBuilder {
    fun build(recognizedText: String, sourceLanguage: String?, targetLanguage: String): String {
        val text = recognizedText.trim()
        val target = targetLanguage.trim().ifBlank { "Chinese" }
        val source = sourceLanguage?.trim().orEmpty()
        return buildString {
            append("Translate the following segment ")
            if (source.isNotEmpty()) {
                append("from ").append(source).append(' ')
            }
            append("into ").append(target).append(", without additional explanation.")
            append("\n\n")
            append(text)
        }
    }

    /**
     * 输出语言校验没通过时的强指令模板。
     * 点名目标语言 + 明确禁止沿用原文语言，专门用来治「问日语答中文」。
     */
    fun buildStrict(recognizedText: String, targetLanguage: String, targetLocalName: String): String {
        val text = recognizedText.trim()
        val english = targetLanguage.trim().ifBlank { "Chinese" }
        val local = targetLocalName.trim().ifBlank { english }
        return buildString {
            append("把下面的文本翻译成").append(local)
            if (!local.equals(english, ignoreCase = true)) {
                append("（").append(english).append("）")
            }
            append("。\n")
            append("只输出").append(local).append("译文，不要解释，不要输出拼音，不要保留原文语言。\n\n")
            append(text)
        }
    }
}
