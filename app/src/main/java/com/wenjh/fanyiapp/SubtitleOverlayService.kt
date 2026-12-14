package com.wenjh.fanyiapp

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import androidx.core.content.IntentCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock

internal data class SubtitleState(
    val active: Boolean = false,
    val message: String = "选择音频来源，开始后可切换到视频应用。",
    val original: String = "",
    val translation: String = "",
    val mic: Boolean = false
)

class SubtitleOverlayService : Service() {
    companion object {
        const val PROJECTION = "projection"
        const val MICROPHONE = "microphone"
        const val OPEN_SUBTITLES = "open_subtitles"
        private const val STOP = "stop"
        private const val CHANNEL = "live_subtitles"
        private val mutable = MutableStateFlow(SubtitleState())
        internal val state = mutable.asStateFlow()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val translator get() = (application as FanyiApp).translator
    private var projection: MediaProjection? = null
    private var overlay: SubtitleWindow? = null
    private var running = false
    private var stopping = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finishSession("设备音频授权已结束")
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) {
            finishSession("字幕已停止")
            return START_NOT_STICKY
        }
        if (running || stopping) return START_NOT_STICKY
        running = true
        val mic = intent.getBooleanExtra(MICROPHONE, false)
        try {
            val type = when {
                !mic -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                android.os.Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else -> 0 // API 29 has no microphone service type.
            }
            startForeground(41, notification(mic), type)
            check(Settings.canDrawOverlays(this)) { "请先允许显示悬浮窗" }
            if (!mic) {
                val grant = checkNotNull(IntentCompat.getParcelableExtra(intent, PROJECTION, Intent::class.java))
                projection = checkNotNull(getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(Activity.RESULT_OK, grant))
                projection?.registerCallback(callback, Handler(Looper.getMainLooper()))
            }
            overlay = SubtitleWindow(this) { finishSession("字幕已停止") }
            mutable.value = SubtitleState(true, "正在准备离线字幕", mic = mic)
            scope.launch {
                try {
                    // Never load the 462 MB general-purpose LLM if the optional
                    // small offline subtitle backend is already installed.
                    val candidate = try { MlKitSubtitleTranslator() } catch (_: LinkageError) { null }
                    val fastReady = try { candidate?.readyOffline() == true } catch (_: Exception) { false }
                    val fast = if (fastReady) candidate else null
                    if (fast == null) {
                        candidate?.close()
                        status("轻量字幕模型未安装，正在使用 Hy-MT 兼容模式")
                        translator.prepare { message -> scope.launch { status(message) } }
                    } else {
                        status("已启用轻量离线字幕引擎（Google Translate）")
                    }
                    overlay?.setGoogleAttribution(fast != null)
                    try {
                        status(if (fast != null) "正在加载日语识别模型 · 快速模式" else "正在加载日语识别模型 · 兼容模式")
                        val pipeline = IncrementalTranslationPipeline(this,
                            translate = { text ->
                                if (fast != null) {
                                    val output = ChineseTextNormalizer.toSimplified(applicationContext, fast.translate(text))
                                    check(HyMtLanguageSupport.outputMatchesTarget(output, "zh", text)) {
                                        "轻量字幕引擎返回了非中文结果"
                                    }
                                    output
                                } else {
                                    val translation = translator.translate(text, LanguagePair.subtitles, live = true)
                                    if (translation.uncertain) error("请核对译文")
                                    translation.text
                                }
                            },
                            display = { ja, zh ->
                                mutable.value = mutable.value.copy(original = ja, translation = zh)
                                overlay?.render(ja, zh)
                            },
                            failed = { status("本句未能翻译，继续听取下一句") },
                            timing = { inferenceMs, asrToDisplayMs, final ->
                                Log.i("SubtitleLatency", "engine=${if (fast != null) "mlkit" else "hymt"}" +
                                    " final=$final translationMs=$inferenceMs asrToDisplayMs=$asrToDisplayMs")
                                if (final) mutable.value = mutable.value.copy(
                                    message = "${if (fast != null) "快速离线" else "Hy-MT"} · 翻译 ${inferenceMs} ms，识别结果→字幕 ${asrToDisplayMs} ms"
                                )
                            }
                        )
                        capture(mic, projection, pipeline)
                    } finally {
                        fast?.close()
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    finishSession((error as? IllegalStateException)?.message ?: "字幕启动失败，请检查录音权限和可用内存")
                } catch (error: LinkageError) {
                    finishSession("无法加载本地语音或翻译组件")
                }
            }
        } catch (error: Exception) {
            finishSession("启动失败，请检查悬浮窗、录音和设备音频授权")
        }
        return START_NOT_STICKY
    }

    private fun status(message: String) {
        if (stopping) return
        mutable.value = mutable.value.copy(message = message)
        overlay?.render("", message)
    }

    private suspend fun capture(mic: Boolean, grant: MediaProjection?, pipeline: IncrementalTranslationPipeline) =
        withContext(Dispatchers.IO) {
            val dir = modelLock.withLock {
                val job = currentCoroutineContext()
                VoskModelManager.prepareModel(applicationContext) { job.ensureActive() }
            }
            ensureActive()
            VoskStreamingRecognizer(dir, 16000f).use { recognizer ->
                ensureActive()
                val source = PlaybackCaptureAudioSource.create(applicationContext, if (mic) null else checkNotNull(grant))
                try {
                    source.start()
                    val listening = if (mic) "正在听取麦克风" else "正在听取设备音频"
                    withContext(Dispatchers.Main) { status(listening) }
                    val buffer = ShortArray(1600)
                    var lastAudio = SystemClock.elapsedRealtime()
                    var silent = false
                    var lastPermissionCheck = lastAudio
                    while (isActive) {
                        val count = source.read(buffer)
                        check(count > 0) { "音频中断，请重新启动字幕" }
                        val now = SystemClock.elapsedRealtime()
                        if (PlaybackCaptureAudioSource.normalizePcmLevel(buffer, count) > 0.5f) lastAudio = now
                        val quiet = now - lastAudio > 8000
                        if (now - lastPermissionCheck >= 1000) {
                            lastPermissionCheck = now
                            if (!Settings.canDrawOverlays(this@SubtitleOverlayService)) {
                                withContext(Dispatchers.Main) { finishSession("悬浮窗权限已关闭") }
                                break
                            }
                        }
                        if (quiet != silent) {
                            silent = quiet
                            withContext(Dispatchers.Main) {
                                status(if (!silent) listening else if (mic) "未听到声音，请靠近麦克风"
                                    else "未捕获声音，请检查播放状态或改选麦克风")
                            }
                        }
                        val event = recognizer.accept(buffer, count) ?: continue
                        withContext(Dispatchers.Main) {
                            overlay?.preview(event.text)
                            pipeline.offer(event, SystemClock.elapsedRealtime())
                        }
                    }
                } finally {
                    source.stop()
                    source.release()
                }
            }
        }

    private fun notification(mic: Boolean): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "实时字幕", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(OPEN_SUBTITLES, true)
        val stop = Intent(this, javaClass).setAction(STOP)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_subtitles)
            .setContentTitle("灵译 · 日语 → 中文")
            .setContentText(if (mic) "正在使用麦克风" else "正在获取设备音频")
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .addAction(Notification.Action.Builder(null, "停止字幕", PendingIntent.getService(this, 1, stop, flags)).build())
            .setOngoing(true).build()
    }

    private fun finishSession(message: String) {
        if (stopping) return
        stopping = true
        scope.cancel()
        mutable.value = SubtitleState(message = message)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        scope.cancel()
        overlay?.close()
        projection?.let { p ->
            runCatching { p.unregisterCallback(callback) }
            runCatching { p.stop() }
        }
        if (mutable.value.active) mutable.value = SubtitleState(message = "字幕已停止")
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

private val modelLock = kotlinx.coroutines.sync.Mutex()
