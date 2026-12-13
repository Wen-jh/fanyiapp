package com.wenjh.fanyiapp

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Only a verified, completely flushed GGUF may appear at the path passed to JNI. */
internal object HyMtModelManager {
    private const val NAME = "Hy-MT1.5-1.8B-1.25bit.gguf"

    fun prepare(context: Context, progress: (String) -> Unit): File {
        val file = File(context.filesDir, "hy_mt/$NAME")
        val digest = context.assets.open("hy_mt.sha256").bufferedReader().use { it.readText().trim() }
        val length = context.assets.openFd("hy_mt/$NAME").use { it.length }
        progress("正在检查离线模型")
        return install(file, length, digest, { context.assets.open("hy_mt/$NAME") }) {
            progress("首次解包离线模型  $it%")
        }
    }

    internal fun install(
        file: File, size: Long, sha: String, open: () -> InputStream, progress: (Int) -> Unit
    ): File {
        check(size > 0 && sha.length == 64) { "安装包缺少完整的离线模型" }
        val dir = requireNotNull(file.parentFile)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建模型目录" }
        val temp = File(dir, file.name + ".part")
        temp.delete()
        if (file.isFile && file.length() == size && file.inputStream().use { digest(it) } == sha) return file
        if (file.exists()) check(file.delete()) { "无法替换损坏的模型" }
        check(dir.usableSpace > size + 16 * 1024 * 1024) { "存储空间不足，请至少留出 500 MB 后重试" }
        try {
            val actual = open().use { input ->
                temp.outputStream().use { output ->
                    var copied = 0L
                    var percent = -1
                    val hash = digest(input) { bytes, count ->
                        output.write(bytes, 0, count)
                        copied += count
                        val next = (copied * 100 / size).toInt()
                        if (percent != next) {
                            percent = next
                            progress(percent)
                        }
                    }
                    output.fd.sync()
                    hash
                }
            }
            check(temp.length() == size && actual == sha) { "模型校验失败，请重新安装完整 APK" }
            check(temp.renameTo(file)) { "保存模型失败，请检查剩余空间" }
            return file
        } finally {
            temp.delete()
        }
    }

    private fun digest(input: InputStream, write: ((ByteArray, Int) -> Unit)? = null): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            hash.update(buffer, 0, count)
            write?.invoke(buffer, count)
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
