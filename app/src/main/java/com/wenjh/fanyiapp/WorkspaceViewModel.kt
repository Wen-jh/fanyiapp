package com.wenjh.fanyiapp

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal enum class Mode { TEXT, PHOTO, DOCUMENT, SUBTITLES }

internal data class Panel(
    val input: String = "",
    val output: String = "",
    val message: String = "",
    val busy: Boolean = false,
    val photo: Bitmap? = null,
    val document: SourceDocument? = null,
    val record: DocumentTranslationRecord? = null,
    val draft: DocumentDraft = DocumentDraft(),
    val page: Int = 0,
    val error: Boolean = false
) {
    val translations get() = record?.translations ?: draft.translations
    val resumable get() = record == null && draft.translations.isNotEmpty()
    fun clearInput() = if (photo == null) Panel() else cleared().copy(input = "")
    fun cleared() = copy(output = "", message = "", error = false, record = null, draft = DocumentDraft(), page = 0)
}

internal data class Workspace(
    val pair: LanguagePair,
    val mode: Mode = Mode.TEXT,
    val panels: Map<Mode, Panel> = emptyMap(),
    val recent: List<DocumentTranslationRecord> = emptyList()
) {
    val panel get() = panels[mode] ?: Panel()
    val busy get() = panels.values.any { it.busy }
    fun withoutHistory(): Workspace {
        val state = copy(recent = emptyList())
        return if (panels[Mode.DOCUMENT]?.record != null) state.modify(Mode.DOCUMENT) { Panel() } else state
    }

    fun modify(key: Mode, change: (Panel) -> Panel) =
        copy(panels = panels + (key to change(panels[key] ?: Panel())))
}

/** The Activity only owns launchers and views. All operations outlive rotation. */
internal class WorkspaceViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FanyiApp
    private val prefs = app.getSharedPreferences("text_translation_prefs", 0)
    private val mutable = MutableStateFlow(Workspace(LanguagePair.restore(
        prefs.getString("source_language_code", null), prefs.getString("target_language_code", null)
    )))
    val state = mutable.asStateFlow()
    private val jobs = mutableMapOf<Mode, Job>()
    private val translator get() = app.workspaceTranslator
    private val current get() = mutable.value

    private var historyLoad: Job? = null

    init { history() }

    fun switch(mode: Mode) = mutable.update { it.copy(mode = mode) }

    fun edit(value: String) {
        if (current.panel.busy || current.panel.input == value) return
        update { it.cleared().copy(input = value) }
    }

    fun change(pair: LanguagePair, swapText: Boolean = false) {
        if (current.busy || pair == current.pair) return
        val sourceChanged = current.pair.source != pair.source
        mutable.update { s ->
            s.copy(pair = pair, panels = s.panels.mapValues { (mode, old) ->
                val panel = old.cleared()
                when {
                    mode == Mode.PHOTO && sourceChanged -> panel.copy(input = "")
                    mode == Mode.TEXT && swapText && old.output.isNotBlank() -> panel.copy(input = old.output)
                    else -> panel
                }
            })
        }
        prefs.edit().putString("source_language_code", pair.source.code)
            .putString("target_language_code", pair.target.code).apply()
    }

    fun clear() = update { it.clearInput() }
    fun removePhoto() = update(Mode.PHOTO) { Panel() }
    fun page(index: Int) = update { it.copy(page = index.coerceIn(0, it.translations.lastIndex.coerceAtLeast(0))) }
    fun show(record: DocumentTranslationRecord) {
        if (current.busy || record.paragraphs.isEmpty()) return
        update { Panel(record = record, document = SourceDocument(record.fileName, record.paragraphs)) }
    }

    private fun history() {
        historyLoad?.cancel()
        historyLoad = viewModelScope.launch {
            val items = withContext(Dispatchers.IO) { DocumentTranslationStore.load(app) }
            mutable.update { it.copy(recent = items) }
        }
    }

    fun clearHistory() {
        if (current.busy) return
        historyLoad?.cancel()
        DocumentTranslationStore.clear(app)
        mutable.update { it.withoutHistory() }
    }

    private fun update(key: Mode = current.mode, change: (Panel) -> Panel) = mutable.update { it.modify(key, change) }

    fun cancel() {
        val mode = current.mode
        jobs.remove(mode)?.cancel()
        update(mode) {
            val message = if (it.resumable) "已暂停，已译 ${it.translations.size} 段，可继续翻译" else "已取消"
            it.copy(busy = false, message = message)
        }
    }

    fun photo(uri: Uri, cameraFile: File? = null) = runTask(Mode.PHOTO) {
        try {
            val image = PhotoReader.decode(app.contentResolver, uri)
            update(Mode.PHOTO) { Panel(photo = image, busy = true) }
        } finally {
            cameraFile?.delete()
        }
        translatePanel(Mode.PHOTO)
    }

    fun document(uri: Uri) = runTask(Mode.DOCUMENT) {
        val doc = withContext(Dispatchers.IO) { DocumentTextExtractor.read(app, uri) }
        update(Mode.DOCUMENT) { Panel(document = doc, busy = true) }
        translatePanel(Mode.DOCUMENT)
    }

    fun translate() {
        val key = current.mode
        runTask(key) { translatePanel(key) }
    }

    suspend fun swappedPair(pair: LanguagePair, input: String): LanguagePair =
        pair.swap(input, translator.detectSource(pair, input))

    private fun runTask(key: Mode, block: suspend () -> Unit) {
        if (current.panels[key]?.busy == true) return
        update(key) {
            val panel = if (it.resumable) it else it.cleared()
            panel.copy(busy = true, error = false, message = "正在读取…")
        }
        jobs[key] = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is IllegalStateException, is IllegalArgumentException -> e.message
                    is SecurityException -> "没有读取权限，请重新选择文件"
                    else -> null
                }
                update(key) { it.copy(message = message ?: "处理失败，请检查文件是否损坏、加密或格式不受支持", error = true) }
            } catch (e: LinkageError) {
                update(key) { it.copy(message = "本机无法加载离线组件，请使用 ARM64 完整安装包", error = true) }
            } finally {
                if (currentCoroutineContext()[Job]?.isActive == true) update(key) { it.copy(busy = false) }
            }
        }
    }

    private suspend fun translatePanel(key: Mode) {
        val panel = current.panels.getValue(key)
        val pair = current.pair
        val owner = currentCoroutineContext()
        fun status(value: String) {
            owner.ensureActive()
            update(key) { it.copy(message = value) }
        }
        val source = if (key == Mode.PHOTO && panel.input.isBlank()) {
            status("正在识别图片文字")
            val text = PhotoReader.recognize(checkNotNull(panel.photo), pair.source)
            update(key) { it.copy(input = text) }
            text
        } else panel.input

        status("正在准备翻译")
        val doc = panel.document
        val uncertain: Boolean
        if (doc != null) {
            val draft = panel.draft.finish(doc.paragraphs, translate = { i, paragraph ->
                translator.translate(paragraph, pair, ::status) { _, _ ->
                    status("正在翻译第 ${i + 1} / ${doc.paragraphs.size} 段")
                }
            }, publish = { partial ->
                update(key) { it.copy(draft = partial) }
            })
            uncertain = draft.uncertain
            val now = System.currentTimeMillis()
            val record = DocumentTranslationRecord(now.toString(), doc.name, pair.label, now, doc.paragraphs, draft.translations)
            update(key) { it.copy(record = record, draft = DocumentDraft()) }
            withContext(Dispatchers.IO) { DocumentTranslationStore.save(app, record) }
            history()
        } else {
            val result = translator.translate(source, pair, ::status) { i, n ->
                status(if (n == 1) "正在本机翻译…" else "正在翻译  $i / $n")
            }
            uncertain = result.uncertain
            update(key) { it.copy(output = result.text) }
        }
        status(if (uncertain) "部分译文可能与目标语言不符，请核对" else "")
    }
}
