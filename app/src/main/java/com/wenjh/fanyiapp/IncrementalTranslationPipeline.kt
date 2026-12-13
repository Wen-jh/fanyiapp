package com.wenjh.fanyiapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * One consumer on the service's main scope. Replace pending guesses as ASR grows,
 * retain completed utterances ahead of guesses and bound lag on slow phones.
 */
internal class IncrementalTranslationPipeline(
    scope: CoroutineScope,
    translate: suspend (String) -> String,
    display: (String, String) -> Unit,
    failed: () -> Unit
) {
    private data class Line(val id: Long, val text: String, val final: Boolean)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queue = ArrayDeque<Line>()
    private var sentence = 0L
    private var version = ""
    private var lastSubmit = 0L
    private var completed = -1L

    init {
        scope.launch {
            var lastSource = ""
            var lastResult = ""
            for (ignored in wake) {
                while (queue.isNotEmpty()) {
                    val line = queue.removeFirst()
                    try {
                        val result = if (lastSource == line.text) lastResult else translate(line.text)
                        if (result.isBlank()) continue
                        lastSource = line.text
                        lastResult = result
                        if (line.final || (line.id > completed && version.startsWith(line.text))) {
                            display(line.text, result)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed()
                    }
                }
            }
        }
    }

    fun offer(event: AsrEvent, now: Long) {
        val text = event.text.replace(Regex("(?<=[\\p{IsHan}ぁ-ヿ])\\s+(?=[\\p{IsHan}ぁ-ヿ])"), "").trim()
        if (text.isBlank()) return
        val final = event is AsrEvent.Final
        if (!final) {
            version = text
            if (text.length < 7 || now - lastSubmit < 800) return
            lastSubmit = now
        }
        if (queue.lastOrNull()?.final == false) queue.removeLast()
        if (final && queue.size >= 3) queue.removeFirst()
        queue += Line(sentence, text, final)
        if (final) {
            completed = sentence++
            version = ""
            lastSubmit = 0
        }
        wake.trySend(Unit)
    }
}
