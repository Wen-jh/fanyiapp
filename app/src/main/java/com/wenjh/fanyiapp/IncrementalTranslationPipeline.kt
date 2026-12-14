package com.wenjh.fanyiapp

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Real-time subtitles: do not feed every Vosk revision to the translator.
 *
 * All methods/callbacks are confined to the service's Main scope. A changing
 * partial is debounced for 140 ms, but is also sampled every ~350 ms during
 * continuous speech. Finals are prioritized; at most two await translation.
 * Cancelled/stale results must never overwrite a newer subtitle.
 */
internal class IncrementalTranslationPipeline(
    private val scope: CoroutineScope,
    private val translate: suspend (String) -> String,
    private val display: (String, String) -> Unit,
    private val failed: () -> Unit,
    private val timing: (Long, Long, Boolean) -> Unit = { _, _, _ -> },
    private val clockMillis: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private data class Line(val id: Long, val text: String, val final: Boolean, val offeredAt: Long)

    private val finals = ArrayDeque<Line>()
    private val translations = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > 32
    }
    private val japaneseSpacing = Regex("(?<=[\\p{IsHan}ぁ-ヿ])\\s+(?=[\\p{IsHan}ぁ-ヿ])")

    private var sentenceId = 0L
    private var currentPartial = ""
    private var firstPartialAt = 0L
    private var lastPartialSubmission = Long.MIN_VALUE
    private var lastSubmittedText = ""
    private var lastRenderedId = -1L
    private var pendingPartial: Line? = null
    private var partialTimer: Job? = null
    private var activeJob: Job? = null
    private var activeLine: Line? = null

    fun offer(event: AsrEvent, now: Long) {
        val text = event.text.replace(japaneseSpacing, "").trim()
        if (text.isBlank()) return

        if (event is AsrEvent.Final) {
            partialTimer?.cancel()
            partialTimer = null
            currentPartial = ""
            pendingPartial = null
            lastSubmittedText = ""
            lastPartialSubmission = Long.MIN_VALUE
            val line = Line(sentenceId++, text, true, now)
            // A final identical to the in-flight partial is the SAME request.
            // Promote it so that we don't launch another model inference.
            if (activeLine?.id == line.id && activeLine?.text == line.text) {
                activeLine = line
                return
            }
            finals.add(line)
            // Prioritize sync with video if inference cannot keep up.
            while (finals.size > 2) finals.removeFirst()
            cancelActivePartial()
            startNext()
            return
        }

        if (text == currentPartial) return
        if (currentPartial.isEmpty()) firstPartialAt = now
        currentPartial = text
        partialTimer?.cancel()
        partialTimer = null
        if (text.length < 5) {
            pendingPartial = null
            cancelActivePartial()
            return
        }
        val hasContext = now - firstPartialAt >= 140L
        val due = lastPartialSubmission == Long.MIN_VALUE || now - lastPartialSubmission >= 350L
        if (hasContext && due) {
            submitPartial(text, now)
        } else {
            val id = sentenceId
            partialTimer = scope.launch {
                delay(140L)
                if (id == sentenceId && currentPartial == text) submitPartial(text, now + 140L)
            }
        }
    }

    private fun submitPartial(text: String, at: Long) {
        if (currentPartial != text || lastSubmittedText == text) return
        lastSubmittedText = text
        lastPartialSubmission = at
        pendingPartial = Line(sentenceId, text, false, at)
        cancelActivePartial()
        startNext()
    }

    private fun cancelActivePartial() {
        if (activeLine?.final == false) {
            activeJob?.cancel()
            activeJob = null
            activeLine = null
        }
    }

    private fun startNext() {
        if (activeJob != null) return
        val line = if (finals.isNotEmpty()) {
            finals.removeFirst()
        } else {
            val partial = pendingPartial ?: return
            pendingPartial = null
            if (partial.id != sentenceId || partial.text != currentPartial) return
            partial
        }
        activeLine = line
        // LAZY ensures activeJob is assigned before a fast cached translation completes.
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            val startedAt = clockMillis()
            try {
                val translated = translations[line.text] ?: translate(line.text).also {
                    if (it.isNotBlank()) translations[line.text] = it
                }
                val latest = activeLine
                val isCurrent = activeJob === job && isActive &&
                    latest?.id == line.id && latest.text == line.text &&
                    (latest.final || (line.id == sentenceId && currentPartial == line.text)) &&
                    line.id >= lastRenderedId
                if (translated.isNotBlank() && isCurrent) {
                    lastRenderedId = line.id
                    display(line.text, translated)
                    timing(
                        (clockMillis() - startedAt).coerceAtLeast(0L),
                        (clockMillis() - latest!!.offeredAt).coerceAtLeast(0L),
                        latest.final
                    )
                } else if (translated.isBlank() && activeJob === job) {
                    failed()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (activeJob === job) failed()
            } finally {
                if (activeJob === job) {
                    activeJob = null
                    activeLine = null
                    startNext()
                }
            }
        }
        activeJob = job
        job.start()
    }
}
