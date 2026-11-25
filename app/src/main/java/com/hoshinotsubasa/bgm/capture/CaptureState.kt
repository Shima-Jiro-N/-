package com.hoshinotsubasa.bgm.capture

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class CaptureStatus(val label: String) {
    STOPPED("停止中"),
    RUNNING("取得中"),
    STOPPED_BY_SYSTEM("OSまたは共有終了操作により停止"),
    ERROR("エラーで停止")
}

data class CaptureUiState(
    val status: CaptureStatus = CaptureStatus.STOPPED,
    val statusMessage: String = "「画面取得を開始」を押して許可してください。",
    val totalFrames: Int = 0,
    val landscapeFrames: Int = 0,
    val latestCaptureWidth: Int = 0,
    val latestCaptureHeight: Int = 0,
    val latestAvgLuma: Float = 0f,
    val latestBitmap: Bitmap? = null,
    val landscapeAvgLuma: Float = 0f,
    val landscapeBitmap: Bitmap? = null,
    val landscapeNonBlackFrames: Int = 0,
    val lastError: String? = null
)

object CaptureStateHolder {
    private val _state = MutableStateFlow(CaptureUiState())
    val state: StateFlow<CaptureUiState> = _state.asStateFlow()

    fun markStarted() {
        _state.value = CaptureUiState(
            status = CaptureStatus.RUNNING,
            statusMessage = "画面を取得しています。星の翼に切り替えてプレイしてください。"
        )
    }

    fun updateFrame(
        bitmap: Bitmap,
        avgLuma: Float,
        isLandscape: Boolean
    ) {
        _state.update { cur ->
            val isNonBlack = avgLuma >= 3.0f
            cur.copy(
                status = CaptureStatus.RUNNING,
                statusMessage = if (cur.landscapeNonBlackFrames > 0 || (isLandscape && isNonBlack)) {
                    "横画面の映像を取得できています（黒画面ではありません）。"
                } else {
                    "取得中です。星の翼（横画面）を開いて数秒お待ちください。"
                },
                totalFrames = cur.totalFrames + 1,
                landscapeFrames = cur.landscapeFrames + if (isLandscape) 1 else 0,
                latestCaptureWidth = bitmap.width,
                latestCaptureHeight = bitmap.height,
                latestAvgLuma = avgLuma,
                latestBitmap = bitmap,
                landscapeAvgLuma = if (isLandscape) avgLuma else cur.landscapeAvgLuma,
                landscapeBitmap = if (isLandscape) bitmap else cur.landscapeBitmap,
                landscapeNonBlackFrames = cur.landscapeNonBlackFrames + if (isLandscape && isNonBlack) 1 else 0,
                lastError = null
            )
        }
    }

    fun markStoppedByUser() {
        _state.update { cur ->
            cur.copy(
                status = CaptureStatus.STOPPED,
                statusMessage = "画面取得を停止しました。"
            )
        }
    }

    fun markStoppedBySystem(reason: String) {
        _state.update { cur ->
            cur.copy(
                status = CaptureStatus.STOPPED_BY_SYSTEM,
                statusMessage = reason
            )
        }
    }

    fun markError(message: String) {
        _state.update { cur ->
            cur.copy(
                status = CaptureStatus.ERROR,
                statusMessage = "エラーが発生したため停止しました。",
                lastError = message
            )
        }
    }
}
