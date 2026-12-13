package com.wenjh.fanyiapp

import android.content.Context
import java.io.File
import java.io.InputStream

internal object VoskModelManager {
    private const val ROOT = "model-ja-small"
    private val required = setOf(
        "am/final.mdl", "conf/mfcc.conf", "conf/model.conf",
        "graph/Gr.fst", "graph/HCLr.fst", "graph/phones/word_boundary.int",
        "ivector/final.ie", "ivector/final.dubm", "ivector/final.mat"
    )

    fun prepareModel(context: Context, checkActive: () -> Unit): File {
        val manifest = context.assets.open("$ROOT.manifest").bufferedReader().use { it.readLines() }
        val dir = File(context.filesDir, "vosk/$ROOT")
        install(dir, manifest, { context.assets.open("$ROOT/$it") }, checkActive)
        return dir
    }

    // A previous install may have a .ready marker despite a partial or corrupt file.
    // Validate each asset independently so a restart only copies missing or damaged files.
    internal fun install(
        dir: File, manifest: List<String>, open: (String) -> InputStream, checkActive: () -> Unit = {}
    ) {
        val paths = mutableSetOf<String>()
        val entries = manifest.map { line ->
            val fields = line.split(' ', limit = 3)
            check(fields.size == 3) { "日语模型清单无效" }
            val (hash, length, path) = fields
            check(path.split('/').none { it.isBlank() || it == "." || it == ".." } && paths.add(path)) {
                "日语模型路径无效"
            }
            val size = length.toLongOrNull() ?: error("日语模型长度无效")
            // The bundled Vosk model intentionally ships an empty CMVN configuration.
            check(size > 0 || (size == 0L && path == "ivector/online_cmvn.conf")) { "日语模型文件为空" }
            Triple(hash, size, path)
        }
        check(paths.containsAll(required)) { "日语模型不完整，请重新安装完整 APK" }
        for ((hash, length, path) in entries) {
            checkActive()
            VerifiedAsset.install(File(dir, path), length, hash, { open(path) }) { checkActive() }
        }
    }
}
