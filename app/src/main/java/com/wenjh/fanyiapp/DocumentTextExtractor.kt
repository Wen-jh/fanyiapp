package com.wenjh.fanyiapp

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.util.zip.ZipFile

internal data class SourceDocument(val name: String, val paragraphs: List<String>)

internal object DocumentTextExtractor {
    val types = mapOf(
        "text/plain" to "txt",
        "application/msword" to "doc",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx"
    )
    private const val MAX_FILE = 32 * 1024 * 1024
    private const val MAX_XML = 12 * 1024 * 1024
    private const val TOO_LARGE = "文档过大，请拆分后重试（最多 32 MB、10 万字或 2000 段）"

    fun read(context: Context, uri: Uri): SourceDocument {
        val resolver = context.contentResolver
        val column = OpenableColumns.DISPLAY_NAME
        val name = runCatching {
            resolver.query(uri, arrayOf(column), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(column)) else null
            }
        }.getOrNull() ?: "未命名文档"
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it in types.values }
            ?: types[resolver.getType(uri)] ?: error("请选择 TXT、Word 或 PowerPoint 文件")
        val temp = File.createTempFile("import-", ".$ext", context.cacheDir)
        return try {
            val stream = resolver.openInputStream(uri) ?: error("无法读取文档，请重新选择")
            stream.use { input -> temp.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_FILE) { TOO_LARGE }
                    output.write(buffer, 0, count)
                }
            } }
            SourceDocument(name, parse(temp, ext))
        } finally {
            temp.delete()
        }
    }

    internal fun parse(file: File, ext: String): List<String> {
        require(file.length() <= MAX_FILE) { TOO_LARGE }
        var chars = 0
        val blocks = ArrayList<String>()
        fun append(raw: String) {
            val text = raw.trim()
            if (text.isBlank()) return
            chars += text.length
            require(chars <= 100_000 && blocks.size < 2000) { TOO_LARGE }
            blocks += text
        }
        when (ext) {
            "txt" -> {
                require(file.length() <= 500_000) { TOO_LARGE }
                decodeText(file.readBytes()).lineSequence().forEach(::append)
            }
            "docx", "pptx" -> ZipFile(file).use { zip ->
                require(zip.size() <= 6000) { TOO_LARGE }
                var remaining = MAX_XML
                fun xml(path: String, visit: (XmlPullParser) -> Unit) {
                    val entry = zip.getEntry(path) ?: error("缺少正文，文件可能已损坏或加密")
                    require(entry.size in 0..remaining.toLong()) { TOO_LARGE }
                    remaining -= entry.size.toInt()
                    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
                    zip.getInputStream(entry).use { input ->
                        parser.setInput(LimitedInput(input, entry.size), null)
                        while (parser.nextToken() != XmlPullParser.END_DOCUMENT) {
                            require(parser.eventType != XmlPullParser.DOCDECL) { "不支持含 DTD 的文档" }
                            visit(parser)
                        }
                    }
                }

                val paths = if (ext == "docx") listOf("word/document.xml") else {
                    val slides = mutableListOf<String>()
                    val links = mutableMapOf<String, String>()
                    xml("ppt/presentation.xml") { p ->
                        if (p.eventType == XmlPullParser.START_TAG && p.name == "sldId") {
                            for (i in 0 until p.attributeCount) {
                                if (p.getAttributeName(i) == "id" && p.getAttributeNamespace(i).endsWith("/relationships")) {
                                    slides += p.getAttributeValue(i)
                                    require(slides.size <= 2000) { TOO_LARGE }
                                }
                            }
                        }
                    }
                    xml("ppt/_rels/presentation.xml.rels") { p ->
                        if (p.eventType == XmlPullParser.START_TAG && p.name == "Relationship") {
                            val target = p.getAttributeValue(null, "Target").orEmpty().removePrefix("/ppt/")
                            if (target.matches(Regex("slides/[^/]+\\.xml"))) {
                                links[p.getAttributeValue(null, "Id")] = "ppt/$target"
                            }
                        }
                    }
                    slides.map { links[it] ?: error("幻灯片索引不完整") }
                }
                for (path in paths) {
                    val paragraph = StringBuilder()
                    var reading = false
                    xml(path) { p ->
                        when (p.eventType) {
                            XmlPullParser.START_TAG -> when (p.name) {
                                "t" -> reading = true
                                "tab" -> paragraph.append('\t')
                                "br", "cr" -> paragraph.append('\n')
                            }
                            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF ->
                                if (reading) paragraph.append(p.text.orEmpty())
                            XmlPullParser.END_TAG -> when (p.name) {
                                "t" -> reading = false
                                "p" -> {
                                    append(paragraph.toString())
                                    paragraph.clear()
                                }
                            }
                        }
                        require(paragraph.length <= 100_000) { TOO_LARGE }
                    }
                }
            }
            "doc", "ppt" -> {
                require(file.length() <= 12 * 1024 * 1024) { "旧版 Office 文件最多支持 12 MB，请另存为新版格式" }
                LegacyOffice(file.readBytes()).extract(ext, ::append)
            }
            else -> error("不支持此文档格式")
        }
        require(blocks.isNotEmpty()) { "没有可提取的文字。扫描件可使用拍照翻译" }
        return blocks
    }

    private class LimitedInput(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else input.read().also { left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            return input.read(b, off, minOf(left, len.toLong()).toInt()).also { if (it > 0) left -= it }
        }
    }

    private fun decodeText(bytes: ByteArray): String {
        val bom = (bytes.getOrNull(0)?.toInt()?.and(255) ?: 0) * 256 +
            (bytes.getOrNull(1)?.toInt()?.and(255) ?: 0)
        fun decode(charset: Charset) = charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        return try {
            if (bom == 0xfffe || bom == 0xfeff) decode(Charsets.UTF_16) else decode(Charsets.UTF_8)
        } catch (e: CharacterCodingException) {
            decode(Charset.forName("GB18030"))
        }.removePrefix("\uFEFF").also { require('\u0000' !in it) { "无法读取编码，请另存为 UTF-8" } }
    }
}
