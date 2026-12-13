package com.wenjh.fanyiapp

typealias Language = HyMtLanguageSupport.LanguageOption

data class LanguagePair(val source: Language, val target: Language) {
    init {
        require(target.code != "auto" && source.code != target.code)
    }

    val label get() = "${source.uiLabel} → ${target.uiLabel}"

    fun swap(input: String): LanguagePair {
        val detected = HyMtLanguageSupport.detectLanguageByScript(input)
        val next = if (source.code == "auto") detected?.takeUnless { it == target } ?: other(target) else source
        return LanguagePair(target, next)
    }

    fun select(language: Language, forSource: Boolean): LanguagePair = when {
        forSource && language == target -> swap("")
        forSource -> LanguagePair(language, target)
        language == source -> swap("")
        else -> LanguagePair(source, language)
    }

    companion object {
        private fun other(target: Language) = with(HyMtLanguageSupport) {
            if (target == defaultSource) defaultTarget else defaultSource
        }

        fun restore(from: String?, to: String?) = with(HyMtLanguageSupport) {
            val target = findByCode(to.orEmpty()) ?: defaultTarget
            val source = findByCode(from.orEmpty())?.takeUnless { it == target } ?: autoDetect
            LanguagePair(source, target)
        }
        val subtitles = restore("ja", "zh")
    }
}
