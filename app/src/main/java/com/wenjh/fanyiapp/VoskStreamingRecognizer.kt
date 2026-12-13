package com.wenjh.fanyiapp

import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.File

sealed class AsrEvent {
    abstract val text: String
    data class Partial(override val text: String) : AsrEvent()
    data class Final(override val text: String) : AsrEvent()
}

internal class PartialReadCadence(private val interval: Int) {
    private var samples = 0

    fun shouldRead(count: Int, final: Boolean): Boolean {
        if (final) {
            samples = 0
            return false
        }
        samples += count
        if (samples < interval) return false
        samples %= interval
        return true
    }
}

class VoskStreamingRecognizer(modelDir: File, sampleRate: Float, waitForSentence: Boolean = false) : Closeable {
    private val model = Model(modelDir.absolutePath)
    private val recognizer = try { Recognizer(model, sampleRate) } catch (e: Exception) {
        model.close()
        throw e
    }
    init {
        if (!waitForSentence) recognizer.setEndpointerDelays(5f, 0.45f, 10f)
    }
    private val partialReads = PartialReadCadence((sampleRate / 10).toInt().coerceAtLeast(1))
    private var lastPartial: String = ""

    companion object {
        fun parsePartial(json: String): String {
            return runCatching {
                JSONObject(json).optString("partial").trim()
            }.getOrDefault("")
        }

        fun parseFinal(json: String): String {
            return runCatching {
                JSONObject(json).optString("text").trim()
            }.getOrDefault("")
        }

        fun nextPartialEvent(
            json: String,
            lastPartial: String
        ): AsrEvent.Partial? {
            val text = parsePartial(json)
            return if (text.isBlank() || text == lastPartial) {
                null
            } else {
                AsrEvent.Partial(text)
            }
        }
    }

    fun accept(samples: ShortArray, count: Int): AsrEvent? {
        if (count <= 0) return null
        val done = recognizer.acceptWaveForm(samples, count)
        val readPartial = partialReads.shouldRead(count, done)
        return if (done) {
            // A boundary also closes an abandoned partial. Repeated utterances
            // are legitimate dialogue. Only the presenter deduplicates them.
            lastPartial = ""
            AsrEvent.Final(parseFinal(recognizer.result))
        } else if (readPartial) {
            nextPartialEvent(recognizer.partialResult, lastPartial)?.also { event ->
                lastPartial = event.text
            }
        } else null
    }

    override fun close() {
        recognizer.close()
        model.close()
    }
}
