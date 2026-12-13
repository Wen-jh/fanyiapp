package com.wenjh.fanyiapp

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** All state belongs to the service main scope. Only inference runs off-thread. */
internal class IncrementalTranslationPipeline(
    private val scope: CoroutineScope,
    private val translate: suspend (String) -> String,
    private val display: (String, String) -> Unit,
    private val failed: () -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val previewEnabled: Boolean = true
) {
    private class Line(val text: String, var final: Boolean, val created: Long)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queue = ArrayDeque<Line>()
    private var active: Line? = null
    private var inference: Deferred<String>? = null
    private val cache = linkedMapOf<String, String>()
    private var committed = ""
    private var previous = ""
    private var held = ""
    private var heldUntil = 0L
    private var prefix = ""
    private var flush: Job? = null
    private var preview: Job? = null
    private var lastPreview = ""
    private var triedPrefix = false
    private var lastShown = ""
    private var lastTime = Long.MIN_VALUE

    init {
        scope.launch {
            for (ignored in wake) {
                while (queue.isNotEmpty()) {
                    val line = queue.removeFirst()
                    if (queue.isNotEmpty() && clock() - line.created > 3000) continue
                    active = line
                    try {
                        val result = cache[line.text] ?: supervisorScope {
                            val task = async(start = CoroutineStart.LAZY) { translate(line.text) }
                            inference = task
                            task.await()
                        }
                        ensureActive()
                        if (result.isBlank() || inference?.isCancelled == true) continue
                        if (cache.size >= 24) cache.remove(cache.keys.first())
                        cache[line.text] = result
                        val now = clock()
                        if (line.text == lastShown && now - lastTime < 2600L) continue
                        if (queue.any { it.final } && now - line.created > 3800L) continue
                        lastShown = line.text
                        lastTime = now
                        display(line.text, result)
                    } catch (cancel: CancellationException) {
                        ensureActive() // A superseded preview cancels only its child, never capture.
                    } catch (_: Exception) {
                        if (line.final && queue.isEmpty()) failed()
                    } finally {
                        active = null
                        inference = null
                    }
                }
            }
        }
    }

    private fun submit(text: String, final: Boolean) {
        if (text.isBlank()) return
        val running = active
        if (running?.text == text && inference?.isCancelled != true) {
            if (final) running.final = true
            return
        }
        if (queue.lastOrNull()?.final == false) queue.removeLast()
        if (running?.final == false) inference?.cancel()
        if (!final && (queue.isNotEmpty() || running?.final == true)) return
        if (queue.lastOrNull()?.text == text) return
        if (queue.size == 2) queue.removeFirst()
        queue += Line(text, final, clock())
        wake.trySend(Unit)
    }

    private fun invalidatePreview() {
        preview?.cancel()
        if (active?.final == false) inference?.cancel()
        if (queue.lastOrNull()?.final == false) queue.removeLast()
        lastPreview = ""
    }

    fun offer(event: AsrEvent, now: Long) {
        val final = event is AsrEvent.Final
        val text = JapaneseCaptions.normalize(event.text)
        if (text.isEmpty()) {
            if (final) {
                invalidatePreview()
                triedPrefix = false
                committed = ""
                previous = ""
                if (prefix.isNotEmpty()) submit(prefix, true)
                prefix = ""
            }
            return
        }
        preview?.cancel()
        flush?.cancel()
        if (held.isNotEmpty()) {
            // A short fragment ending in a particle belongs with the next utterance.
            if (now <= heldUntil) prefix = held else submit(held, true)
            held = ""
        }
        val full = prefix + text
        if (!full.startsWith(committed)) {
            // Vosk revised an earlier word. Re-evaluate the corrected utterance.
            committed = ""
            previous = ""
        }
        val stable = if (final) full.length else previous.commonPrefixWith(full).length
        previous = full
        var rest = full.drop(committed.length)
        while (rest.isNotBlank()) {
            val cut = JapaneseCaptions.boundary(rest, stable - committed.length, final)
            if (cut == 0) break
            val clause = rest.take(cut)
            submit(clause.trim(), true)
            committed += clause
            rest = rest.drop(cut)
            lastPreview = ""
            triedPrefix = false
        }
        rest = rest.trim()
        if (lastPreview.isNotEmpty() && (if (final) rest != lastPreview else !rest.startsWith(lastPreview))) {
            invalidatePreview()
        }
        if (final) {
            committed = ""
            previous = ""
            triedPrefix = false
            val joined = prefix.isNotEmpty()
            prefix = ""
            lastPreview = ""
            if (JapaneseCaptions.dangling(rest) && !joined) {
                held = rest
                heldUntil = now + 750
                flush = scope.launch {
                    delay(750)
                    submit(held, true)
                    held = ""
                }
            } else submit(rest, true)
        } else if (!previewEnabled) return
        else if (JapaneseCaptions.complete(rest) && rest != lastPreview) {
            // Give ASR a chance to revise the ending. A matching final reuses this job.
            val candidate = rest
            preview = scope.launch {
                delay(180)
                lastPreview = candidate
                submit(candidate, false)
            }
        } else if (!triedPrefix && lastPreview.isEmpty() && stable - committed.length >= 12) {
            // Continuous speech without a pause: translate one confirmed prefix, not
            // each successive ASR hypothesis. The final replaces it on screen.
            val candidate = full.substring(committed.length, stable).trim()
            if (!JapaneseCaptions.dangling(candidate)) {
                triedPrefix = true
                lastPreview = candidate
                submit(candidate, false)
            }
        }
    }
}
