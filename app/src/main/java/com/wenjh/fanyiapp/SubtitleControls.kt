package com.wenjh.fanyiapp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.wenjh.fanyiapp.databinding.SubtitleControlsBinding

internal class SubtitleControls(private val host: AppCompatActivity, private val ui: SubtitleControlsBinding) {
    private val prefs = host.getSharedPreferences("caption_display", Context.MODE_PRIVATE)
    private val requestAudio = host.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else ui.state.text = "需授予录音权限，才能读取所选音频。"
    }
    private val requestProjection = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK && it.data != null) {
            start(false, it.data)
        } else ui.state.text = "已取消设备音频授权，没有开始录音。"
    }
    private val requestOverlay = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(host)) {
            ui.grant.isVisible = false
            ui.state.text = "悬浮窗已授权，点击开始即可。"
        } else ui.state.text = "请允许灵译在其他应用上层显示。"
    }

    init {
        ui.waitForSentence.isChecked = prefs.getBoolean("wait_for_sentence", false)
        ui.waitForSentence.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("wait_for_sentence", checked).apply()
        }
        ui.audioMode.setOnCheckedChangeListener { _, _ -> hint() }
        hint()
        ui.grant.setOnClickListener { overlay() }
        ui.start.setOnClickListener {
            when {
                SubtitleOverlayService.state.value.active ->
                    host.stopService(Intent(host, SubtitleOverlayService::class.java))
                !Settings.canDrawOverlays(host) -> overlay()
                host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                    requestAudio.launch(Manifest.permission.RECORD_AUDIO)
                else -> begin()
            }
        }
    }

    private fun hint() {
        ui.audioHint.text = if (ui.mic.isChecked) "适合面对面对话或外部播放的日语音频。"
            else "需要系统录音和投屏授权，仅使用音频。若播放器限制捕获，请停止后改选麦克风。"
    }

    private fun overlay() {
        runCatching {
            requestOverlay.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${host.packageName}")))
        }.onFailure { ui.state.text = "请在系统设置中允许灵译显示悬浮窗。" }
    }

    private fun begin() {
        if (ui.mic.isChecked) start(true, null)
        else runCatching {
            requestProjection.launch(host.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }.onFailure { ui.state.text = "设备音频不可用，请选择麦克风。" }
    }

    private fun start(mic: Boolean, data: Intent?) {
        val intent = Intent(host, SubtitleOverlayService::class.java)
            .putExtra(SubtitleOverlayService.MICROPHONE, mic)
            .putExtra(SubtitleOverlayService.WAIT_FOR_SENTENCE, ui.waitForSentence.isChecked)
            .putExtra(SubtitleOverlayService.PROJECTION, data)
        runCatching { ContextCompat.startForegroundService(host, intent) }
            .onFailure { ui.state.text = "无法启动，请在应用前台重试。" }
    }

    fun render(state: SubtitleState) = with(ui) {
        grant.isVisible = !Settings.canDrawOverlays(host)
        start.text = if (state.active) "停止字幕" else "开始实时字幕"
        waitForSentence.isEnabled = !state.active
        playback.isEnabled = !state.active
        mic.isEnabled = !state.active
        if (state.active) audioMode.check(if (state.mic) mic.id else playback.id)
        ui.state.text = state.message
        liveSource.isVisible = state.original.isNotEmpty()
        liveSource.text = state.original
        liveTarget.isVisible = state.translation.isNotEmpty()
        liveTarget.text = state.translation
    }
}
