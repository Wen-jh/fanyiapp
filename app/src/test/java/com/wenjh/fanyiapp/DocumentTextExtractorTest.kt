package com.wenjh.fanyiapp

import java.io.File
import java.util.zip.ZipInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import org.junit.Assert.*
import org.junit.Test

class DocumentTextExtractorTest {
    private fun sample(name: String): List<String> {
        val dir = createTempDirectory().toFile()
        try {
            val stream = checkNotNull(javaClass.getResourceAsStream("/office-samples.zip"))
            ZipInputStream(stream).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: error("Missing test fixture")
                    if (entry.name == name) {
                        val file = File(dir, name)
                        file.outputStream().use { zip.copyTo(it) }
                        return DocumentTextExtractor.parse(file, file.extension)
                    }
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private val word = listOf("Offline test & tea", "明日は晴れです。")
    private val slides = listOf("Offline first", "Second slide", "日本語テスト")

    @Test fun extractsWordRunsAndEntities() = assertEquals(word, sample("hello.docx"))
    @Test fun extractsLegacyWord() = assertEquals(word, sample("hello.doc"))
    @Test fun extractsSlides() = assertEquals(slides, sample("slides.pptx"))
    @Test fun extractsLegacySlides() = assertEquals(slides, sample("slides.ppt"))

    @Test fun txtSupportsChineseWindowsAndUnicode() {
        val file = File.createTempFile("fixture", ".txt")
        try {
            for (encoding in listOf("UTF-8", "UTF-16", "GB18030")) {
                file.writeBytes("你好\r\n\n离线翻译".toByteArray(charset(encoding)))
                assertEquals(listOf("你好", "离线翻译"), DocumentTextExtractor.parse(file, "txt"))
            }
            file.writeText("\uFEFF明日は晴れです。")
            assertEquals(listOf(word.last()), DocumentTextExtractor.parse(file, "txt"))
            file.writeText("a".repeat(100_001))
            assertThrows(IllegalArgumentException::class.java) { DocumentTextExtractor.parse(file, "txt") }
        } finally { file.delete() }
    }

    @Test fun slideOrderFollowsPresentationNotZipOrFileName() {
        val file = File.createTempFile("fixture", ".pptx")
        try {
            ZipOutputStream(file.outputStream()).use { out ->
                fun add(name: String, body: String) {
                    out.putNextEntry(ZipEntry(name))
                    out.write(body.toByteArray())
                    out.closeEntry()
                }
                add("ppt/presentation.xml", """<slides xmlns:q="urn:test/relationships"><sldId q:id="b"/><sldId q:id="a"/></slides>""")
                add("ppt/_rels/presentation.xml.rels", """<rels><Relationship Id="a" Target="slides/slide1.xml"/><Relationship Id="b" Target="slides/slide2.xml"/></rels>""")
                add("ppt/slides/slide1.xml", "<p><t>one</t></p>")
                add("ppt/slides/slide2.xml", "<p><t>two</t><t>&amp; three</t></p>")
            }
            assertEquals(listOf("two& three", "one"), DocumentTextExtractor.parse(file, "pptx"))
        } finally { file.delete() }
    }
}
