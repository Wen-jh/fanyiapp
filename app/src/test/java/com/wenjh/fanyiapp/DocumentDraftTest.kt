package com.wenjh.fanyiapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DocumentDraftTest {
    private val paragraphs = listOf("一", "二", "三")

    @Test fun resumeStartsAtUnfinishedParagraphAndKeepsWarnings() = runBlocking {
        var saved = DocumentDraft()
        val snapshots = mutableListOf<List<String>>()
        val indices = mutableListOf<Int>()
        try {
            saved.finish(paragraphs, { i, text ->
                if (i == 2) throw CancellationException()
                Translation("T$text", i == 0)
            }) {
                saved = it
                snapshots += it.translations
            }
            fail("Should stop")
        } catch (_: CancellationException) {
            assertEquals(listOf(listOf("T一"), listOf("T一", "T二")), snapshots)
        }
        val result = saved.finish(paragraphs, { i, text ->
            indices += i
            Translation("T$text", false)
        }) { saved = it }
        assertEquals(listOf(2), indices)
        assertTrue(result.uncertain)
        assertEquals(listOf("T一", "T二", "T三"), result.translations)
        assertEquals(result, saved)
    }

    @Test fun failureKeepsFinishedParagraphsOutOfHistory() = runBlocking {
        var panel = Panel(document = SourceDocument("demo.txt", paragraphs))
        try {
            panel.draft.finish(paragraphs, { i, _ ->
                if (i == 1) error("retry")
                Translation("one", false)
            }) { draft -> panel = panel.copy(draft = draft) }
            fail("Expected failure")
        } catch (_: IllegalStateException) {
            assertTrue(panel.resumable)
            assertNull(panel.record)
            assertEquals(listOf("one"), panel.translations)
        }
    }

    private val saved = DocumentTranslationRecord("1", "old.txt", "中文 → 英语", 1L, listOf("一"), listOf("one"))

    @Test fun clearingHistoryKeepsPausedProgressAndOtherTabs() {
        val paused = Panel(document = SourceDocument("demo.txt", paragraphs),
            draft = DocumentDraft(listOf("one", "two")), page = 1)
        val state = Workspace(LanguagePair.restore("zh", "en"), recent = listOf(saved))
            .modify(Mode.TEXT) { Panel(input = "草稿") }
            .modify(Mode.DOCUMENT) { paused }
            .withoutHistory()
        assertTrue(state.recent.isEmpty())
        assertEquals("草稿", state.panel.input)
        assertEquals(paused, state.panels[Mode.DOCUMENT])
        assertTrue(state.panels.getValue(Mode.DOCUMENT).resumable)
    }

    @Test fun clearingHistoryRemovesDisplayedRecord() {
        val state = Workspace(LanguagePair.restore("zh", "en"), Mode.DOCUMENT, recent = listOf(saved))
            .modify(Mode.DOCUMENT) { Panel(record = saved, document = SourceDocument(saved.fileName, saved.paragraphs)) }
            .withoutHistory()
        assertEquals(Panel(), state.panel)
        assertTrue(state.recent.isEmpty())
    }

    @Test fun switchingTabsPreservesDraftButChangingLanguageClearsIt() {
        val doc = SourceDocument("demo.txt", paragraphs)
        val panel = Panel(document = doc, draft = DocumentDraft(listOf("one", "two")), page = 1)
        val state = Workspace(LanguagePair.restore("zh", "en")).modify(Mode.DOCUMENT) { panel }
        val restored = state.copy(mode = Mode.DOCUMENT).panel
        assertTrue(restored.resumable)
        assertEquals("two", restored.translations[restored.page])
        val cleared = restored.cleared()
        assertFalse(cleared.resumable)
        assertEquals(doc, cleared.document)
        assertEquals(0, cleared.page)
    }
}
