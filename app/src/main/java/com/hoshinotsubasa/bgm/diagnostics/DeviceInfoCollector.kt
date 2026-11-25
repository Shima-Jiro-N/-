package com.hoshinotsubasa.bgm.diagnostics

import android.content.Context
import android.os.Build
import com.hoshinotsubasa.bgm.BuildConfig
import com.hoshinotsubasa.bgm.audio.BgmUiState
import com.hoshinotsubasa.bgm.capture.CaptureUiState
import com.hoshinotsubasa.bgm.data.BgmAppSettings

data class DeviceDiagnostics(
    val appName: String,
    val applicationId: String,
    val versionName: String,
    val versionCode: Int,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val densityDpi: Int
) {
    fun toCopyableReport(captureState: CaptureUiState, bgmState: BgmUiState, settings: BgmAppSettings): String = buildString {
        appendLine("=== 星の翼 BGM自動切替 診断情報 ===")
        appendLine("アプリ名: $appName / $versionName (code=$versionCode)")
        appendLine("端末: $manufacturer $model / Android $androidVersion (API $apiLevel)")
        appendLine("画面解像度: ${screenWidthPx} x $screenHeightPx (${densityDpi}dpi)")
        appendLine("段階: 第2段階（BGM管理・同時再生検証）")
        appendLine("--- 画面取得 ---")
        appendLine("状態: ${captureState.status.label} / 横非黒: ${captureState.landscapeNonBlackFrames}/${captureState.landscapeFrames}")
        appendLine("--- BGM再生 ---")
        appendLine("状態: ${bgmState.status.label} / 曲: ${bgmState.currentTrackTitle}")
        appendLine("登録曲数: ${settings.tracks.size} / 音声モード: ${settings.audioFocusMode.label} / 音量: ${(settings.masterVolume * 100).toInt()}%")
        if (bgmState.lastError != null) appendLine("BGMエラー: ${bgmState.lastError}")
        if (captureState.lastError != null) appendLine("画面エラー: ${captureState.lastError}")
    }
}

object DeviceInfoCollector {
    fun collect(context: Context): DeviceDiagnostics {
        val m = context.resources.displayMetrics
        return DeviceDiagnostics(
            "星の翼 BGM自動切替", BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE,
            Build.VERSION.SDK_INT, m.widthPixels, m.heightPixels, m.densityDpi
        )
    }
}
