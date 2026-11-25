package com.hoshinotsubasa.bgm.diagnostics

import android.content.Context
import android.os.Build
import com.hoshinotsubasa.bgm.BuildConfig
import com.hoshinotsubasa.bgm.capture.CaptureUiState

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
    fun toCopyableReport(captureState: CaptureUiState): String {
        return buildString {
            appendLine("=== 星の翼 BGM自動切替 診断情報 ===")
            appendLine("アプリ名: $appName")
            appendLine("パッケージID: $applicationId")
            appendLine("バージョン: $versionName (code=$versionCode)")
            appendLine("端末: $manufacturer $model")
            appendLine("Android OS: $androidVersion (API $apiLevel)")
            appendLine("画面解像度(px): ${screenWidthPx} x $screenHeightPx (${densityDpi}dpi)")
            appendLine("現在の開発段階: 第1段階（画面取得検証）")
            appendLine("--- 画面取得状態 ---")
            appendLine("状態: ${captureState.status.label}")
            appendLine("メッセージ: ${captureState.statusMessage}")
            appendLine("総取得枚数: ${captureState.totalFrames}")
            appendLine("横画面枚数: ${captureState.landscapeFrames} (非黒: ${captureState.landscapeNonBlackFrames})")
            appendLine("横画面平均明るさ: ${"%.1f".format(captureState.landscapeAvgLuma)}")
            if (captureState.lastError != null) {
                appendLine("エラー: ${captureState.lastError}")
            }
        }
    }
}

object DeviceInfoCollector {
    fun collect(context: Context): DeviceDiagnostics {
        val metrics = context.resources.displayMetrics
        return DeviceDiagnostics(
            appName = "星の翼 BGM自動切替",
            applicationId = BuildConfig.APPLICATION_ID,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            screenWidthPx = metrics.widthPixels,
            screenHeightPx = metrics.heightPixels,
            densityDpi = metrics.densityDpi
        )
    }
}
