package com.wenjh.fanyiapp

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** In-memory progress only. A new document or language pair starts with an empty draft. */
internal data class DocumentDraft(
    val translations: List<String> = emptyList(),
    val uncertain: Boolean = false
) {
    suspend fun finish(
        paragraphs: List<String>,
        translate: suspend (index: Int, text: String) -> Translation,
        publish: (DocumentDraft) -> Unit
    ): DocumentDraft {
        require(translations.size <= paragraphs.size)
        var draft = this
        for (index in translations.size until paragraphs.size) {
            currentCoroutineContext().ensureActive()
            val result = translate(index, paragraphs[index])
            currentCoroutineContext().ensureActive()
            draft = DocumentDraft(draft.translations + result.text, draft.uncertain || result.uncertain)
            publish(draft)
        }
        return draft
    }
}
