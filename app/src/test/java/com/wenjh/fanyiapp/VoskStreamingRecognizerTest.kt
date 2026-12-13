package com.wenjh.fanyiapp

import org.junit.Assert.*
import org.junit.Test

class VoskStreamingRecognizerTest {
    @Test fun partialCadenceUsesSamplesAndResetsAtFinal() {
        val cadence = PartialReadCadence(1600)
        assertFalse(cadence.shouldRead(800, final = false))
        assertTrue(cadence.shouldRead(800, final = false))
        assertFalse(cadence.shouldRead(1200, final = false))
        assertFalse(cadence.shouldRead(800, final = true))
        assertFalse(cadence.shouldRead(1200, final = false))
        assertTrue(cadence.shouldRead(400, final = false))
    }

    @Test
    fun parsePartialResultJson_returnsPartialText() {
        assertEquals("こんにちは", VoskStreamingRecognizer.parsePartial("{\"partial\":\"こんにちは\"}"))
    }

    @Test
    fun parseFinalResultJson_returnsFinalText() {
        assertEquals("ありがとうございます", VoskStreamingRecognizer.parseFinal("{\"text\":\"ありがとうございます\"}"))
    }

    @Test
    fun avoidDuplicatePartialChurn() {
        assertNull(VoskStreamingRecognizer.nextPartialEvent("""{"partial":"今日は"}""", "今日は"))
    }

    @Test
    fun avoidEmptyPartialChurn() {
        assertNull(
            VoskStreamingRecognizer.nextPartialEvent(
                json = "{\"partial\":\"   \"}",
                lastPartial = ""
            )
        )
    }

    @Test
    fun parseHelpers_ignoreMissingFields() {
        assertEquals("", VoskStreamingRecognizer.parsePartial("{}"))
        assertEquals("", VoskStreamingRecognizer.parseFinal("{}"))
    }
}
