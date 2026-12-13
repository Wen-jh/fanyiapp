package com.wenjh.fanyiapp

import android.app.Application
import android.content.Context
import com.arm.aichat.internal.InferenceEngineImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FanyiApp : Application() {
    internal val translator by lazy { HyMtTranslationEngine(HyMtNativeBridge(this)) { ChineseTextNormalizer.toSimplified(this, it) } }
    internal val workspaceTranslator by lazy { WorkspaceTranslator(translator, IndicTranslationEngine(this)) }
}

internal interface Inference {
    suspend fun prepare(progress: (String) -> Unit)
    suspend fun generate(prompt: String, maxTokens: Int): String
}

/** The JNI library owns one process-global context. Hold the lock for ONE segment
 * so that a large document cannot starve the subtitle service. */
internal class HyMtNativeBridge(private val context: Context) : Inference {
    private val mutex = Mutex()
    private var engine: InferenceEngineImpl? = null

    override suspend fun prepare(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (engine != null) return@withLock
            val model = HyMtModelManager.prepare(context, progress)
            ensureActive()
            progress("正在加载 Hy-MT 1.8B")
            val instance = InferenceEngineImpl(context.applicationInfo.nativeLibraryDir)
            instance.loadModel(model.absolutePath)
            try {
                instance.prepareModel()
                engine = instance
            } catch (e: Exception) {
                instance.unloadModel()
                throw e
            }
        }
    }

    override suspend fun generate(prompt: String, maxTokens: Int) = withContext(Dispatchers.Default) {
        mutex.withLock {
            val instance = checkNotNull(engine) { "模型尚未加载，请重试" }
            // processSystemPrompt clears the native chat history and KV cache for a fresh segment.
            instance.setSystemPrompt("Translate only the requested text. Output only the translation.")
            instance.processPrompt(prompt, maxTokens)
            val ctx = currentCoroutineContext()
            instance.generateAllTokens { ctx.ensureActive() }
        }
    }
}
