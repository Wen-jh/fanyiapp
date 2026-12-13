package com.wenjh.fanyiapp

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Caller holds its model lock. Only checked, synced files are exposed to native code. */
internal object VerifiedAsset {
    fun install(
        file: File, size: Long, sha: String, open: () -> InputStream, progress: (Int) -> Unit
    ): File {
        check(size >= 0 && sha.length == 64) { "安装包缺少完整的离线模型" }
        val dir = requireNotNull(file.parentFile)
        check(dir.isDirectory || dir.mkdirs()) { "无法创建模型目录" }
        val temp = File(dir, file.name + ".part")
        temp.delete()
        if (file.isFile && file.length() == size && file.inputStream().use { digest(it) } == sha) return file
        if (file.exists()) check(file.delete()) { "无法替换损坏的模型" }
        check(dir.usableSpace > size + 16 * 1024 * 1024) { "存储空间不足，请清理后重试" }
        try {
            val actual = open().use { input ->
                temp.outputStream().use { output ->
                    var copied = 0L
                    var percent = -1
                    val hash = digest(input) { bytes, count ->
                        copied += count
                        check(copied <= size) { "模型文件大小异常" }
                        output.write(bytes, 0, count)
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
