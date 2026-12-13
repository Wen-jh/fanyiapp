package com.wenjh.fanyiapp

import android.content.Context
import java.io.File

/** Only a verified, completely flushed GGUF may appear at the path passed to JNI. */
internal object HyMtModelManager {
    private const val NAME = "Hy-MT1.5-1.8B-1.25bit.gguf"

    fun prepare(context: Context, progress: (String) -> Unit): File {
        val file = File(context.filesDir, "hy_mt/$NAME")
        val digest = context.assets.open("hy_mt.sha256").bufferedReader().use { it.readText().trim() }
        val length = context.assets.openFd("hy_mt/$NAME").use { it.length }
        check(length > 0) { "安装包缺少翻译模型" }
        progress("正在检查离线模型")
        return VerifiedAsset.install(file, length, digest, { context.assets.open("hy_mt/$NAME") }) {
            progress("首次解包离线模型  $it%")
        }
    }
}
