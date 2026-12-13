package com.wenjh.fanyiapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import kotlin.math.sqrt

internal class PlaybackCaptureAudioSource private constructor(private val record: AudioRecord) {
    companion object {
        private const val RATE = 16000
        private const val MONO = AudioFormat.CHANNEL_IN_MONO
        private const val PCM = AudioFormat.ENCODING_PCM_16BIT

        fun create(context: Context, projection: MediaProjection?): PlaybackCaptureAudioSource {
            check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                "录音权限已关闭，请重新授权"
            }
            val minBuffer = AudioRecord.getMinBufferSize(RATE, MONO, PCM)
            check(minBuffer > 0) { "设备不支持所需音频格式" }
            val builder = AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder().setEncoding(PCM).setSampleRate(RATE).setChannelMask(MONO).build())
                .setBufferSizeInBytes(minBuffer.coerceAtLeast(RATE * 2))
            if (projection == null) {
                builder.setAudioSource(MediaRecorder.AudioSource.MIC)
            } else {
                builder.setAudioPlaybackCaptureConfig(
                    AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .excludeUid(android.os.Process.myUid())
                        .build()
                )
            }
            val record = try {
                builder.build()
            } catch (denied: SecurityException) {
                error("无法获取所选音频，请检查录音权限或重新授权")
            } catch (unsupported: UnsupportedOperationException) {
                error(if (projection == null) "麦克风不可用，请检查是否被占用" else "设备音频不可用，可改选麦克风")
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                error("无法初始化所选音频")
            }
            return PlaybackCaptureAudioSource(record)
        }

        fun normalizePcmLevel(buffer: ShortArray, read: Int): Float {
            if (read <= 0) return 0f
            var sum = 0.0
            for (i in 0 until read) {
                val sample = buffer[i].toDouble()
                sum += sample * sample
            }
            return (sqrt(sum / read) / 20.0).coerceIn(0.0, 100.0).toFloat()
        }
    }

    fun start() {
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "无法开始录音" }
    }

    fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size)
    fun stop() { runCatching { record.stop() } }
    fun release() = record.release()
}
