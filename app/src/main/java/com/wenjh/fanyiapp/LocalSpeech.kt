package com.wenjh.fanyiapp

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Only select an installed voice that declares no network requirement. */
internal class LocalSpeech(private val context: Context, private val notice: (String) -> Unit) {
    private var engine: TextToSpeech? = null
    private var pending: Pair<String, String>? = null
    private var ready = false

    fun play(text: String, code: String) {
        if (engine?.isSpeaking == true) {
            stop()
            return
        }
        if (text.length > TextToSpeech.getMaxSpeechInputLength()) {
            notice("译文过长，请分段朗读")
            return
        }
        if (ready) read(text, code) else {
            pending = text to code
            if (engine == null) engine = TextToSpeech(context) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) pending?.let { read(it.first, it.second) } else notice("设备没有可用的离线语音服务")
                pending = null
            }
        }
    }

    private fun read(text: String, code: String) {
        val tts = engine ?: return
        val lang = Locale.forLanguageTag(if (code == "tl") "fil" else code)
        val voice = tts.voices.orEmpty()
            .filter { it.locale.language == lang.language && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .maxByOrNull { if (it.locale.country == (if (code == "zh-Hant") "TW" else "CN")) 1 else 0 }
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS ||
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "translation") != TextToSpeech.SUCCESS) {
            notice("请先在系统设置中安装对应语言的离线语音")
        }
    }

    fun stop() { pending = null; engine?.stop() }
    fun close() { stop(); engine?.shutdown(); engine = null }
}
