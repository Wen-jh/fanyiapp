package com.wenjh.fanyiapp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** Read-only subset of MS-CFB, MS-DOC (Word 97+ Piece Table) and MS-PPT.
 * No embedded objects, macros or external relationships are opened. */
internal class LegacyOffice(private val file: ByteArray) {
    private fun ByteArray.int(i: Int) = ByteBuffer.wrap(this, i, 4).order(ByteOrder.LITTLE_ENDIAN).int
    private fun ByteArray.short(i: Int) = (this[i].toInt() and 255) or ((this[i + 1].toInt() and 255) shl 8)
    private fun invalid(): Nothing = error("无法读取旧版 Office 正文，请去除密码并另存为 DOCX 或 PPTX")
    private val sector: Int
    private val fat: IntArray
    private val entries = mutableMapOf<String, Entry>()
    private data class Entry(val start: Int, val size: Int)

    init {
        if (file.size < 512 || file.int(0) != 0xe011cfd0.toInt() || file.int(4) != 0xe11ab1a1.toInt()) invalid()
        sector = when (file.short(30)) { 9 -> 512; 12 -> 4096; else -> invalid() }
        val count = file.int(44)
        // A 12 MiB document normally needs at most two DIFAT continuation sectors.
        if (count !in 1..256 || file.short(32) != 6) invalid()
        val ids = (0 until minOf(count, 109)).map { file.int(76 + it * 4) }.toMutableList()
        var next = file.int(68)
        while (ids.size < count) {
            val start = offset(next)
            for (j in 0 until sector / 4 - 1) {
                if (ids.size == count) break
                ids += file.int(start + 4 * j)
            }
            next = file.int(start + sector - 4)
        }
        fat = IntArray(count * sector / 4) { file.int(offset(ids[it / (sector / 4)]) + (it * 4) % sector) }
        var block = file.int(48)
        val seen = mutableSetOf<Int>()
        while (block != -2) {
            if (!seen.add(block) || seen.size > 512) invalid()
            val base = offset(block)
            for (i in base until base + sector step 128) {
                if (file[i + 66].toInt() !in listOf(2, 5)) continue
                val length = file.short(i + 64)
                if (length !in 2..64) invalid()
                val name = String(file, i, length - 2, Charsets.UTF_16LE)
                entries.putIfAbsent(name, Entry(file.int(i + 116), file.int(i + 120)))
            }
            block = fat.getOrNull(block) ?: invalid()
        }
    }

    private fun offset(id: Int): Int {
        if (id !in 0 until file.size / sector - 1) invalid()
        return (id + 1) * sector
    }

    private fun read(entry: Entry, mini: Boolean = false): ByteArray {
        if (entry.size !in 0..file.size) invalid()
        val size = if (mini) 64 else sector
        val bytes = if (mini) miniStream else file
        val out = ByteArray(entry.size)
        var id = entry.start
        val seen = mutableSetOf<Int>()
        for (i in out.indices step size) {
            if (!seen.add(id) || id !in 0 until bytes.size / size) invalid()
            val pos = if (mini) id * size else offset(id)
            bytes.copyInto(out, i, pos, pos + minOf(size, out.size - i))
            id = if (mini) miniFat.int(4 * id) else fat.getOrNull(id) ?: invalid()
        }
        return out
    }

    private val miniStream: ByteArray by lazy { read(entries["Root Entry"] ?: invalid()) }
    private val miniFat: ByteArray by lazy {
        val sectors = file.int(64)
        if (sectors !in 1..file.size / sector) invalid()
        read(Entry(file.int(60), sectors * sector))
    }
    private fun stream(name: String): ByteArray {
        val entry = entries[name] ?: invalid()
        return read(entry, entry.size < 4096)
    }

    fun extract(ext: String, append: (String) -> Unit) {
        if ("EncryptedPackage" in entries || "EncryptedSummary" in entries) invalid()
        if (ext == "doc") word(append) else presentation(append)
    }

    private fun word(append: (String) -> Unit) {
        val doc = stream("WordDocument")
        val flags = doc.short(10)
        if (flags and 0x8100 != 0 || doc.short(2) < 0xc1) invalid()
        val table = stream(if (flags and 0x200 != 0) "1Table" else "0Table")
        val chars = doc.int(76)
        if (chars !in 1..120_000) error("正文为空或过长，请拆分文件")
        var pos = doc.int(418)
        while (table[pos].toInt() == 1) pos += 3 + table.short(pos + 1)
        if (table[pos].toInt() != 2) invalid()
        val n = (table.int(pos + 1) - 4) / 12
        if (n !in 1..120_000) invalid()
        pos += 5
        val text = StringBuilder()
        for (i in 0 until n) {
            val start = table.int(pos + 4 * i)
            if (start >= chars) break
            val length = minOf(chars, table.int(pos + 4 * (i + 1))) - start
            if (start != text.length || length !in 0..chars) invalid()
            val fc = table.int(pos + 4 * (n + 1) + 8 * i + 2)
            val compressed = fc and 0x40000000 != 0
            val offset = fc and 0x3fffffff
            text.append(if (compressed) String(doc, offset / 2, length, Charset.forName("windows-1252"))
                else String(doc, offset, length * 2, Charsets.UTF_16LE))
        }
        if (text.length != chars) invalid()
        text.toString().replace('\u0007', '\n').replace('\u000b', '\n')
            .replace(Regex("[\\x00-\\x06\\x08\\x0C\\x0E-\\x1F]"), "").lineSequence().forEach(append)
    }

    private fun presentation(append: (String) -> Unit) {
        val data = stream("PowerPoint Document")
        fun walk(start: Int, end: Int, body: Boolean, depth: Int) {
            if (depth > 32) invalid()
            var pos = start
            while (pos + 8 <= end) {
                val info = data.short(pos)
                val type = data.short(pos + 2)
                val size = data.int(pos + 4)
                pos += 8
                if (size !in 0..end - pos) invalid()
                if (info and 15 == 15) {
                    // Slide, or the slides (not notes/master) SlideListWithText.
                    val content = body || type == 1006 || type == 4080 && info ushr 4 == 0
                    walk(pos, pos + size, content, depth + 1)
                } else if (body && (type == 4000 || type == 4008)) {
                    if (size > 250_000) invalid()
                    val encoding = if (type == 4000) Charsets.UTF_16LE else Charsets.ISO_8859_1
                    String(data, pos, size, encoding).replace('\u000b', '\n').lineSequence().forEach(append)
                }
                pos += size
            }
        }
        walk(0, data.size, false, 0)
    }
}
