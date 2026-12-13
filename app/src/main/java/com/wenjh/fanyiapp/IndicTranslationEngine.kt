package com.wenjh.fanyiapp

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.LongBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class IndicTranslationEngine(private val context: Context) {
    private val lock = Mutex()
    private val sessions = mutableMapOf<Boolean, IndicSession>()

    suspend fun translate(text: String, intoNepali: Boolean, status: (String) -> Unit): Translation =
        withContext(Dispatchers.IO) {
            lock.withLock {
                try {
                    val session = sessions[intoNepali] ?: open(intoNepali, status).also { sessions[intoNepali] = it }
                    val owner = currentCoroutineContext()
                    session.translate(text) { owner.ensureActive() }
                } catch (e: OrtException) {
                    throw IllegalStateException("尼泊尔语离线模型运行失败，请重试或重新安装完整安装包", e)
                }
            }
        }

    private suspend fun open(intoNepali: Boolean, status: (String) -> Unit): IndicSession {
        val direction = if (intoNepali) "en-indic" else "indic-en"
        val dir = File(context.filesDir, "indic-trans2/$direction")
        val owner = currentCoroutineContext()
        status("正在准备尼泊尔语离线模型")
        val bundle = context.assets.open("indic-trans2.manifest").bufferedReader().use { manifest ->
            manifest.readLines().map { it.split(' ', limit = 3) }
                .filter { it[2].startsWith("$direction/") }
        }
        check(bundle.isNotEmpty()) { "安装包缺少尼泊尔语离线模型" }
        for ((index, entry) in bundle.withIndex()) {
            val (sha, size, path) = entry
            owner.ensureActive()
            VerifiedAsset.install(File(dir, path.substringAfter('/')), size.toLong(), sha,
                { context.assets.open("indic-trans2/$path") }) {
                owner.ensureActive()
                status("首次解包尼泊尔语模型  ${index + 1}/${bundle.size}  $it%")
            }
        }
        owner.ensureActive()
        status("正在加载尼泊尔语离线模型")
        return IndicSession(dir, intoNepali)
    }

}

internal class IndicSession(dir: File, private val intoNepali: Boolean) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val tokenizer = IndicTokenizer(
        JSONObject(File(dir, "tokenizer_src.json").readText()),
        JSONObject(File(dir, "dict.TGT.json").readText()),
        intoNepali
    )
    private val encoder: OrtSession
    private val initialDecoder: OrtSession
    private val cachedDecoder: OrtSession
    private val cacheNames: List<String>

    init {
        val opened = mutableListOf<OrtSession>()
        try {
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(3)
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                fun load(name: String): OrtSession =
                    env.createSession(File(dir, "$name.onnx").absolutePath, options).also(opened::add)
                encoder = load("encoder_model")
                initialDecoder = load("decoder_model")
                cachedDecoder = load("decoder_with_past_model")
            }
        } catch (e: Exception) {
            for (session in opened.asReversed()) session.close()
            throw e
        }
        cacheNames = cachedDecoder.inputNames.filter { it.startsWith("past_key_values.") }
    }

    fun translate(text: String, checkActive: () -> Unit): Translation {
        val result = translateOnce(text, checkActive)
        val prohibition = if (intoNepali) negativeInstruction.matchEntire(text.trim()) else null
        if (prohibition == null || nepaliNegation.containsMatchIn(result.text)) return result
        // The model can drop "not" in a polite instruction. Retry with an explicit prohibition.
        val retry = translateOnce("You must not ${prohibition.groupValues[1]}", checkActive)
        check(nepaliNegation.containsMatchIn(retry.text)) {
            "无法确认尼泊尔语译文保留了否定含义，请改写原句后重试"
        }
        return retry
    }

    private fun translateOnce(text: String, checkActive: () -> Unit): Translation {
        checkActive()
        val ids = tokenizer.encode(text)
        vector(ids).use { tokens ->
            vector(LongArray(ids.size) { 1L }).use { mask ->
                encoder.run(mapOf("input_ids" to tokens, "attention_mask" to mask)).use { hidden ->
                    return decode(hidden, mask, ids.size, checkActive)
                }
            }
        }
    }

    private fun decode(
        hidden: OrtSession.Result, mask: OnnxTensor, sourceSize: Int, checkActive: () -> Unit
    ): Translation {
        val output = mutableListOf<Long>()
        val initial = mapOf(
            "encoder_hidden_states" to hidden.tensor("last_hidden_state"),
            "encoder_attention_mask" to mask
        )
        val next = mutableMapOf("encoder_attention_mask" to mask)
        var result: OrtSession.Result? = null
        var token = IndicTokenizer.EOS
        val limit = (sourceSize * 3 + 16).coerceIn(32, 512)
        try {
            repeat(limit) {
                checkActive()
                val previous = result
                val session = if (previous == null) initialDecoder else cachedDecoder
                val inputs = if (previous == null) initial else next.apply {
                    for (name in cacheNames) put(name, previous.tensor(name.replaceFirst("past_key_values.", "present.")))
                }
                val step = vector(longArrayOf(token)).use { currentToken ->
                    session.run(inputs + ("input_ids" to currentToken))
                }
                result = step
                previous?.close()
                val scores = step.tensor("logits").floatBuffer
                var best = 0
                for (i in 1 until scores.limit()) {
                    if (scores[i] > scores[best]) best = i
                }
                token = best.toLong()
                if (token == IndicTokenizer.EOS) return Translation(tokenizer.decode(output), false)
                output.add(token)
            }
            return Translation(tokenizer.decode(output), true)
        } finally {
            result?.close()
        }
    }

    private fun vector(values: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(values), longArrayOf(1, values.size.toLong()))

    private fun OrtSession.Result.tensor(name: String): OnnxTensor =
        get(name).orElseThrow { IllegalStateException("离线模型缺少输出：$name") } as OnnxTensor

    override fun close() {
        cachedDecoder.close()
        initialDecoder.close()
        encoder.close()
    }

    companion object {
        private val negativeInstruction = Regex("(?:please\\s+)?(?:do\\s+not|don['’]t)\\s+(.+)", RegexOption.IGNORE_CASE)
        private val nepaliNegation = Regex("छैन|हुँदैन|हुन्न|(?<!\\p{L})न(?:\\s+)?[\\u0900-\\u097f]*?नुहोस्")
    }
}
