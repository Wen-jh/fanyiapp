package com.wenjh.fanyiapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wenjh.fanyiapp.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {
    private val vm by viewModels<WorkspaceViewModel>()
    private val state get() = vm.state.value
    private lateinit var ui: ActivityMainBinding
    private lateinit var controls: SubtitleControls
    private val speech = LocalSpeech(this, ::notice)
    private var cameraFile: File? = null
    private var rendering = false
    private var previousPanel: Panel? = null
    private var previousHistory: List<DocumentTranslationRecord>? = null
    private val modes = mapOf(R.id.nav_text to Mode.TEXT, R.id.nav_photo to Mode.PHOTO,
        R.id.nav_document to Mode.DOCUMENT, R.id.nav_subtitles to Mode.SUBTITLES)

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile ?: return@registerForActivityResult
        cameraFile = null
        if (success && file.length() > 0) vm.photo(uri(file), file) else file.delete()
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { it?.let { uri -> vm.photo(uri) } }
    private val document = registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::document) }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val record = state.panels[Mode.DOCUMENT]?.record ?: return@registerForActivityResult
        if (uri != null) lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    checkNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
                        record.translations.forEach { text ->
                            out.write(text)
                            out.newLine()
                            out.newLine()
                        }
                    }
                }
            }
            notice(if (result.isSuccess) "译文已保存" else "保存失败，请重新选择位置")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ViewCompat.setOnApplyWindowInsetsListener(ui.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        controls = SubtitleControls(this, ui.subtitles)
        cameraFile = savedInstanceState?.getString("camera")?.let(::File)
        bind()
        if (savedInstanceState == null) handle(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.state.collect(::render) }
                launch { SubtitleOverlayService.state.collect(controls::render) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.getBooleanExtra(SubtitleOverlayService.OPEN_SUBTITLES, false)) vm.switch(Mode.SUBTITLES)
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            vm.switch(Mode.TEXT)
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { vm.edit(it.toString()) }
        }
    }

    private fun bind() = with(ui) {
        navigation.setOnItemSelectedListener { item ->
            val mode = modes.getValue(item.itemId)
            if (mode != state.mode) {
                speech.stop()
                hideKeyboard()
                previousPanel = null
                vm.switch(mode)
                scroll.post { scroll.scrollTo(0, 0) }
            }
            true
        }
        about.setOnClickListener {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle("灵译  ·  ${BuildConfig.VERSION_NAME}")
                .setMessage("翻译  ·  Hy-MT 1.5 1.8B、IndicTrans2\n日语识别  ·  Vosk\n图片识别  ·  本地 ML Kit\n\n模型随安装包提供，首次使用需解包。翻译不需要网络。文档记录可在文档页清除。朗读使用系统已安装的离线语音。")
                .setPositiveButton("知道了", null).show()
        }
        source.setOnClickListener { chooseLanguage(true) }
        target.setOnClickListener { chooseLanguage(false) }
        swap.setOnClickListener {
            val snapshot = state
            lifecycleScope.launch {
                val swapped = vm.swappedPair(snapshot.pair, snapshot.panel.input)
                if (snapshot.pair == state.pair && snapshot.mode == state.mode &&
                    snapshot.panel.input == state.panel.input) {
                    changeLanguage(swapped, snapshot.mode == Mode.TEXT)
                }
            }
        }
        input.doAfterTextChanged { if (!rendering) vm.edit(it.toString()) }
        paste.setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val value = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text else null
            if (value.isNullOrBlank()) notice("剪贴板中没有文本") else vm.edit(value.toString())
        }
        clear.setOnClickListener { speech.stop(); vm.clear() }
        translate.setOnClickListener {
            hideKeyboard()
            speech.stop()
            if (state.panel.busy) vm.cancel() else vm.translate()
        }
        copy.setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("译文", output.text))
            notice("译文已复制")
        }
        speak.setOnClickListener { speech.play(output.text.toString(), state.pair.target.code) }
        removePhoto.setOnClickListener { speech.stop(); vm.removePhoto() }
        camera.setOnClickListener {
            runCatching {
                val dir = File(cacheDir, "camera").apply { mkdirs() }
                val file = File.createTempFile("capture-", ".jpg", dir)
                cameraFile = file
                this@MainActivity.camera.launch(uri(file))
            }.onFailure {
                cameraFile?.delete()
                cameraFile = null
                notice("无法打开相机，请从相册选择图片")
            }
        }
        gallery.setOnClickListener {
            runCatching { this@MainActivity.gallery.launch("image/*") }.onFailure { notice("无法打开相册") }
        }
        pickFile.setOnClickListener {
            val types = DocumentTextExtractor.types.keys + "application/octet-stream"
            confirmDraftReplacement("更换文档") {
                runCatching { document.launch(types.toTypedArray()) }.onFailure { notice("无法打开文件选择器") }
            }
        }
        export.setOnClickListener {
            val file = state.panel.record?.fileName ?: return@setOnClickListener
            runCatching { this@MainActivity.export.launch(file.substringBeforeLast('.') + "-译文.txt") }
                .onFailure { notice("无法打开保存位置") }
        }
        previous.setOnClickListener { vm.page(state.panel.page - 1) }
        next.setOnClickListener { vm.page(state.panel.page + 1) }
        clearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(this@MainActivity).setTitle("清除本机文档记录？")
                .setMessage("将移除最近的原文和译文。原文件及导出的文件会保留。")
                .setNegativeButton("取消", null).setPositiveButton("清除") { _, _ ->
                    vm.clearHistory()
                }.show()
        }
    }

    private fun confirmDraftReplacement(action: String, proceed: () -> Unit) {
        val panel = state.panels[Mode.DOCUMENT]
        if (panel == null || !panel.resumable) {
            proceed()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("放弃未完成的文档翻译？")
            .setMessage("《${panel.document?.name}》已译 ${panel.translations.size} 段。${action}后，这些进度会丢失。")
            .setNegativeButton("保留进度", null)
            .setPositiveButton(action) { _, _ -> proceed() }
            .show()
    }

    private fun changeLanguage(pair: LanguagePair, swapText: Boolean = false) {
        if (pair == state.pair) return
        confirmDraftReplacement("切换语言") {
            speech.stop()
            vm.change(pair, swapText)
        }
    }

    private fun chooseLanguage(from: Boolean) {
        val options = with(HyMtLanguageSupport) {
            (if (from) sourceLanguages else targetLanguages)
                .filter { !from || state.mode != Mode.PHOTO || PhotoReader.supported(it) }
                .sortedBy { listOf("auto", "zh", "en", "ne", "ja", "ko", "zh-Hant").indexOf(it.code).let { n ->
                    if (n < 0) Int.MAX_VALUE else n
                } }
        }
        val selected = if (from) state.pair.source else state.pair.target
        MaterialAlertDialogBuilder(this).setTitle(if (from) "原文语言" else "译文语言")
            .setSingleChoiceItems(options.map { it.uiLabel }.toTypedArray(), options.indexOf(selected)) { dialog, i ->
                changeLanguage(state.pair.select(options[i], from))
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun render(s: Workspace) = with(ui) {
        rendering = true
        val p = s.panel
        val text = s.mode == Mode.TEXT
        val photo = s.mode == Mode.PHOTO
        val doc = s.mode == Mode.DOCUMENT
        val live = s.mode == Mode.SUBTITLES
        val id = modes.entries.first { it.value == s.mode }.key
        if (navigation.selectedItemId != id) navigation.selectedItemId = id
        subtitles.root.isVisible = live
        languages.isVisible = !live
        source.text = s.pair.source.uiLabel
        target.text = s.pair.target.uiLabel
        source.contentDescription = "原文语言，${source.text}"
        target.contentDescription = "译文语言，${target.text}"
        listOf(source, target, swap).forEach { it.isEnabled = !s.busy }
        photoCard.isVisible = photo
        preview.isVisible = p.photo != null
        removePhoto.isVisible = p.photo != null
        removePhoto.isEnabled = !p.busy
        preview.setImageBitmap(p.photo)
        documentCard.isVisible = doc
        fileName.text = p.document?.name ?: "文档翻译"
        pickFile.text = if (p.document == null) "选择文档" else "更换文档"
        listOf(camera, gallery, pickFile, paste, clear, input).forEach { it.isEnabled = !p.busy }
        editor.isVisible = text || (photo && p.photo != null)
        inputLabel.text = if (photo) "识别原文" else "原文"
        paste.isVisible = text || photo
        clear.isVisible = p.input.isNotEmpty()
        if (input.text.toString() != p.input) {
            input.setText(p.input)
            input.setSelection(p.input.length)
        }
        count.text = getString(R.string.input_count, p.input.length)
        taskState.isVisible = p.message.isNotBlank()
        status.text = p.message
        status.setTextColor(getColor(if (p.error) R.color.danger else R.color.soft))
        spinner.isVisible = p.busy
        translate.isVisible = text || p.busy || p.photo != null || p.document != null
        translate.isEnabled = p.busy || p.input.isNotBlank() || p.photo != null || p.document != null
        translate.text = when {
            p.busy && p.resumable -> "暂停翻译"
            p.busy -> "取消"
            p.resumable -> "继续翻译"
            photo && p.input.isBlank() -> "重新识别并翻译"
            p.record != null || p.output.isNotEmpty() -> "重新翻译"
            else -> "翻译"
        }
        val record = p.record
        val result = p.translations.getOrNull(p.page) ?: p.output
        resultCard.isVisible = text || result.isNotEmpty()
        resultTools.isVisible = result.isNotEmpty()
        output.text = result
        outputLabel.text = record?.languagePair ?: "译文  ·  ${s.pair.target.uiLabel}"
        speak.isVisible = !doc
        val hasPages = p.translations.isNotEmpty()
        pages.isVisible = hasPages
        paragraph.isVisible = hasPages
        export.isVisible = record != null
        if (hasPages) {
            page.text = getString(R.string.page_count, p.page + 1, p.translations.size)
            previous.isEnabled = p.page > 0
            next.isEnabled = p.page < p.translations.lastIndex
            paragraph.text = p.document?.paragraphs?.getOrNull(p.page)
        }
        history.isVisible = doc && s.recent.isNotEmpty() && !s.busy
        if (previousHistory !== s.recent) renderHistory(s.recent)
        if (previousPanel?.busy == true && !p.busy && result.isNotEmpty() && !p.resumable) {
            scroll.post { scroll.smoothScrollTo(0, resultCard.top) }
        }
        previousPanel = p
        rendering = false
    }

    private fun renderHistory(items: List<DocumentTranslationRecord>) {
        previousHistory = items
        ui.recent.removeAllViews()
        val pad = (resources.displayMetrics.density * 14).toInt()
        items.forEach { item ->
            ui.recent.addView(TextView(this).apply {
                text = getString(R.string.recent_info, item.fileName, item.languagePair, DateFormat.format("MM-dd HH:mm", item.timestamp))
                textSize = 15f
                setLineSpacing(pad / 3f, 1f)
                setTextColor(getColor(R.color.ink))
                setPadding(0, pad, 0, pad)
                setOnClickListener {
                    confirmDraftReplacement("打开记录") {
                        vm.show(item)
                        ui.scroll.post { ui.scroll.scrollTo(0, ui.resultCard.top) }
                    }
                }
            })
        }
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    private fun notice(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun hideKeyboard() {
        ui.input.clearFocus()
        WindowCompat.getInsetsController(window, ui.root).hide(WindowInsetsCompat.Type.ime())
    }
    override fun onSaveInstanceState(outState: Bundle) {
        cameraFile?.let { outState.putString("camera", it.absolutePath) }
        super.onSaveInstanceState(outState)
    }
    override fun onStop() { speech.stop(); super.onStop() }
    override fun onDestroy() { speech.close(); super.onDestroy() }
}
