package com.hoshinotsubasa.bgm.audio

import com.hoshinotsubasa.bgm.data.AudioFocusMode
import com.hoshinotsubasa.bgm.data.GameScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class BgmPlaybackStatus(val label: String) { STOPPED("停止中"), PLAYING("再生中"), PAUSED("一時停止中"), ERROR("再生エラー") }

data class BgmUiState(
    val status: BgmPlaybackStatus = BgmPlaybackStatus.STOPPED,
    val currentTrackId: String? = null,
    val currentTrackTitle: String = "なし",
    val currentScene: GameScene? = null,
    val isPreview: Boolean = false,
    val isLooping: Boolean = false,
    val effectiveVolume: Float = 1.0f,
    val audioFocusMode: AudioFocusMode = AudioFocusMode.MIX_WITH_GAME,
    val lastError: String? = null
)

object BgmStateHolder {
    private val _state = MutableStateFlow(BgmUiState())
    val state: StateFlow<BgmUiState> = _state.asStateFlow()
    fun update(transform: (BgmUiState) -> BgmUiState) = _state.update(transform)
}
