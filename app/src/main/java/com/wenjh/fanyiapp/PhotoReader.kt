package com.wenjh.fanyiapp

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.wenjh.fanyiapp.HyMtLanguageSupport.OcrScript
import com.wenjh.fanyiapp.HyMtLanguageSupport.TextScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal object PhotoReader {
    fun supported(source: Language) = source.textScript in setOf(
        TextScript.LATIN, TextScript.CHINESE, TextScript.JAPANESE, TextScript.KOREAN, TextScript.DEVANAGARI
    )

    suspend fun decode(resolver: ContentResolver, uri: Uri) = withContext(Dispatchers.IO) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val scale = minOf(1f, 2048f / maxOf(info.size.width, info.size.height))
            decoder.setTargetSize(
                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                (info.size.height * scale).roundToInt().coerceAtLeast(1)
            )
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun recognizer(script: OcrScript): TextRecognizer = when (script) {
        OcrScript.CHINESE -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        OcrScript.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        OcrScript.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        OcrScript.DEVANAGARI -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        OcrScript.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognize(bitmap: Bitmap, source: Language): String = withContext(Dispatchers.Default) {
        require(supported(source)) { "暂不支持此文字的拍照识别，请选择其他原文语言" }
        val image = InputImage.fromBitmap(bitmap, 0)
        val scripts = if (source.code == "auto") OcrScript.entries else listOf(source.ocrScript)
        var best = ""
        var bestScore = 0
        for (script in scripts) {
            ensureActive()
            val client = recognizer(script)
            try {
                val result = client.process(image).await()
                val value = result.textBlocks.joinToString("\n\n") { it.text.trim() }.trim()
                val counts = HyMtLanguageSupport.ScriptCounts.of(value)
                val score = value.count { it.isLetterOrDigit() } +
                    when (script) {
                        OcrScript.LATIN -> 0
                        OcrScript.CHINESE -> counts.han * 2
                        OcrScript.JAPANESE -> counts.han + counts.kana * 4
                        OcrScript.KOREAN -> counts.hangul * 3
                        OcrScript.DEVANAGARI -> counts.devanagari * 3
                    }
                if (score > bestScore) {
                    bestScore = score
                    best = value
                }
            } finally {
                client.close()
            }
        }
        check(best.isNotBlank()) { "没有识别到文字，请调整光线、对焦或选择原文语言后重试" }
        best
    }
}
