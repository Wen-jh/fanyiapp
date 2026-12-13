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
    private val previewEnabled: Boolean = true,
    private val restore: (String, String) -> Unit = display
) {
    private companion object {
        const val MAX_BACKLOG_AGE_MS = 3000L
        const val HOLD_MS = 750L
    }
    private class Line(val text: String, var final: Boolean, val created: Long)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val queue = ArrayDeque<Line>()
    private var active: Line? = null
    private var inference: Deferred<String>? = null
    private val cache = linkedMapOf<String, String>()
    private var previous = ""
    private var held = ""
    private var heldUntil = 0L
    private var prefix = ""
    private var flush: Job? = null
    private var preview: Job? = null
    private var expireInference: Job? = null
    private var previewCandidate = ""
    private var lastPreview = ""
    private var lastShown = ""
    private var lastTime = Long.MIN_VALUE
    private var shownPreview = false
    private var confirmed: Pair<String, String>? = null
    private var confirmedAt = Long.MIN_VALUE

    init {
        scope.launch {
            for (ignored in wake) {
                while (queue.isNotEmpty()) {
                    val line = queue.removeFirst()
                    if (queue.any { it.final } && clock() - line.created >= MAX_BACKLOG_AGE_MS) continue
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
                        if (queue.any { it.final } && now - line.created >= MAX_BACKLOG_AGE_MS) continue
                        if (line.final) {
                            confirmed = line.text to result
                            confirmedAt = now
                        }
                        if (line.text == lastShown && now - lastTime < 2600L) {
                            if (line.final) shownPreview = false
                            continue
                        }
                        lastShown = line.text
                        lastTime = now
                        shownPreview = !line.final
                        display(line.text, result)
                    } catch (cancel: CancellationException) {
                        ensureActive() // A superseded preview cancels only its child, never capture.
                    } catch (_: Exception) {
                        if (line.final && queue.isEmpty()) failed()
                    } finally {
                        expireInference?.cancel()
                        expireInference = null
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
        if (!final && (queue.isNotEmpty() || running?.final == true)) return
        if (queue.lastOrNull()?.text == text) {
            if (final) queue.last().final = true
            return
        }
        if (queue.lastOrNull()?.final == false) queue.removeLast()
        if (running?.final == false) inference?.cancel()
        if (queue.size == 2) queue.removeFirst()
        queue += Line(text, final, clock())
        if (final && running?.final == true && expireInference == null) {
            val remaining = running.created + MAX_BACKLOG_AGE_MS - clock()
            if (remaining <= 0) inference?.cancel()
            else expireInference = scope.launch {
                delay(remaining)
                if (active === running) inference?.cancel()
            }
        }
        wake.trySend(Unit)
    }

    private fun invalidatePreview() {
        preview?.cancel()
        previewCandidate = ""
        if (active?.final == false) inference?.cancel()
        if (queue.lastOrNull()?.final == false) queue.removeLast()
        lastPreview = ""
        if (shownPreview) {
            val prior = confirmed?.takeIf { clock() - confirmedAt <= 5200 }
            lastShown = prior?.first.orEmpty()
            lastTime = if (prior == null) Long.MIN_VALUE else confirmedAt
            shownPreview = false
            restore(lastShown, prior?.second.orEmpty())
        }
    }

    fun offer(event: AsrEvent, now: Long) {
        val final = event is AsrEvent.Final
        val text = JapaneseCaptions.normalize(event.text)
        if (text.isEmpty()) {
            if (final) {
                invalidatePreview()
                previous = ""
                if (prefix.isNotEmpty()) submit(prefix, true)
                prefix = ""
            }
            return
        }
        flush?.cancel()
        if (held.isNotEmpty()) {
            // A short fragment ending in a particle belongs with the next utterance.
            if (now <= heldUntil) prefix = held else submit(held, true)
            held = ""
        }
        val full = prefix + text
        val stable = if (final) full.length else previous.commonPrefixWith(full).length
        previous = full
        val cut = JapaneseCaptions.boundary(full, stable, final)
        val first = if (cut > 0) full.take(cut).trim() else full
        if (final) {
            preview?.cancel()
            previewCandidate = ""
            if (lastPreview.isNotEmpty() && lastPreview != first) invalidatePreview()
            previous = ""
            val joined = prefix.isNotEmpty()
            prefix = ""
            lastPreview = ""
            var rest = full
            var end = cut
            while (end > 0) {
                submit(rest.take(end).trim(), true)
                rest = rest.drop(end).trimStart()
                end = JapaneseCaptions.boundary(rest, rest.length, true)
            }
            if (JapaneseCaptions.dangling(rest) && !joined) {
                held = rest
                heldUntil = now + HOLD_MS
                flush = scope.launch {
                    delay(HOLD_MS)
                    submit(held, true)
                    held = ""
                }
            } else submit(rest, true)
        } else if (previewEnabled) {
            val candidate = if (cut > 0 || JapaneseCaptions.complete(first)) first else ""
            if (lastPreview.isNotEmpty() && candidate != lastPreview) invalidatePreview()
            if (candidate == previewCandidate || candidate == lastPreview) return
            preview?.cancel()
            previewCandidate = candidate
            if (candidate.isEmpty()) return
            preview = scope.launch {
                delay(180)
                lastPreview = candidate
                submit(candidate, false)
            }
        }
    }
}
