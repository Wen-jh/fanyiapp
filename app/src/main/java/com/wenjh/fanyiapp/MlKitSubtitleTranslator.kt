package com.wenjh.fanyiapp

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await
import java.io.Closeable

/**
 * Optional, small on-device subtitle backend. Users explicitly download the
 * Japanese + Chinese language packs on Wi-Fi; subsequent inference is offline.
 * Never start a download from an overlay/foreground service.
 *
 * ML Kit can pivot Japanese -> English -> Chinese; evaluate correctness on
 * actual speech before claiming it is an accuracy replacement for Hy-MT.
 */
internal class MlKitSubtitleTranslator : Closeable {
    private val client = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.JAPANESE)
            .setTargetLanguage(TranslateLanguage.CHINESE)
            .build()
    )

    suspend fun readyOffline(): Boolean {
        val installed = RemoteModelManager.getInstance()
            .getDownloadedModels(TranslateRemoteModel::class.java).await()
            .map { it.language }.toSet()
        return TranslateLanguage.JAPANESE in installed && TranslateLanguage.CHINESE in installed
    }

    suspend fun downloadOnWifi() {
        client.downloadModelIfNeeded(DownloadConditions.Builder().requireWifi().build()).await()
        check(readyOffline()) { "语言包未完成安装，请连接 Wi-Fi 后重试" }
    }

    suspend fun translate(text: String): String = client.translate(text).await().trim()

    override fun close() = client.close()
}
