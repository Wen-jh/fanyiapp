package com.wenjh.fanyiapp

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoskModelManagerTest {
    @get:Rule val temp = TemporaryFolder()
    private val manifest = File("src/main/assets/model-ja-small.manifest").readLines()
    private val paths = manifest.map { it.substringAfterLast(' ') }
    private val empty = "ivector/online_cmvn.conf"
    private val samples = paths.associateWith { if (it == empty) "" else "test-$it" }
    private val smallManifest = samples.map { (path, text) ->
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        "$hash ${text.length} $path"
    }
    private fun sample(path: String) = samples.getValue(path).byteInputStream()

    @Test fun shippedAssetsMatchManifestIncludingEmptyConfiguration() {
        val source = File("src/main/assets/model-ja-small")
        val files = source.walkTopDown().filter { it.isFile }.map { it.relativeTo(source).path }.toSet()
        assertEquals(files, paths.toSet())
        VoskModelManager.install(temp.newFolder(), manifest, { File(source, it).inputStream() })
    }

    @Test fun emptyConfigAndCorrectCacheCanBeReused() {
        val dir = temp.newFolder()
        VoskModelManager.install(dir, smallManifest, ::sample)
        assertTrue(File(dir, empty).isFile)
        VoskModelManager.install(dir, smallManifest, { error("Unexpected copy") })
    }

    @Test fun staleReadyMarkerDoesNotHideCorruptionOrMissingFiles() {
        val dir = temp.newFolder()
        VoskModelManager.install(dir, smallManifest, ::sample)
        File(dir, ".ready").writeText("ready")
        val graph = "graph/Gr.fst"
        File(dir, graph).writeText("x".repeat(samples.getValue(graph).length))
        File(dir, "ivector/final.ie").delete()
        val opened = mutableListOf<String>()
        VoskModelManager.install(dir, smallManifest, { opened += it; sample(it) })
        assertEquals(listOf(graph, "ivector/final.ie"), opened)
        assertEquals(samples[graph], File(dir, graph).readText())
    }

    @Test fun truncatedOrOversizedSourceIsNeverPublished() {
        for (text in listOf("", "x".repeat(1000))) {
            val dir = temp.newFolder()
            assertThrows(IllegalStateException::class.java) {
                VoskModelManager.install(dir, smallManifest, { text.byteInputStream() })
            }
            assertTrue(dir.listFiles()!!.isEmpty())
        }
    }

    @Test fun cancellationRemovesPartialAndKeepsCompletedFiles() {
        val dir = temp.newFolder()
        var files = 0
        assertThrows(CancellationException::class.java) {
            VoskModelManager.install(dir, smallManifest, { files++; sample(it) }) {
                if (files == 2) throw CancellationException()
            }
        }
        assertTrue(File(dir, paths.first()).isFile)
        assertFalse(dir.walkTopDown().any { it.name.endsWith(".part") })
        VoskModelManager.install(dir, smallManifest, { assertNotEquals(paths.first(), it); sample(it) })
    }

    @Test fun incompleteOrInvalidManifestStopsBeforeCopy() {
        val invalid = listOf(
            smallManifest.filterNot { it.endsWith(" am/final.mdl") },
            smallManifest + smallManifest.first(),
            smallManifest + "hash 1 ../bad",
            smallManifest + "hash 0 empty"
        )
        for (entries in invalid) {
            assertThrows(IllegalStateException::class.java) {
                VoskModelManager.install(temp.newFolder(), entries, { throw AssertionError("Should not copy") })
            }
        }
    }
}
