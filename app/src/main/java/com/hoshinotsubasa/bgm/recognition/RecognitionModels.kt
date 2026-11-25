package com.hoshinotsubasa.bgm.recognition

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DebugScene(val label: String) {
    LOBBY("ロビー"),
    BATTLE("対戦中"),
    UNCERTAIN("判定保留")
}

data class FeatureBreakdown(
    val battleScore: Float = 0f,
    val lobbyScore: Float = 0f,
    val radarScore: Float = 0f,
    val teamGaugeScore: Float = 0f,
    val timerScore: Float = 0f,
    val boostScore: Float = 0f,
    val lobbyTopYellowScore: Float = 0f,
    val lobbyBottomRightYellowScore: Float = 0f,
    val lobbyBottomMenuScore: Float = 0f,
    val otherScreenPenalty: Float = 0f
)

data class RecognitionSnapshot(
    val stabilizedScene: DebugScene = DebugScene.UNCERTAIN,
    val rawScene: DebugScene = DebugScene.UNCERTAIN,
    val confidence: Float = 0f,
    val consecutiveCount: Int = 0,
    val requiredCount: Int = 3,
    val reason: String = "待機中（画面取得を開始すると判定します）",
    val activeBoundsText: String = "-",
    val avgLuma: Float = 0f,
    val breakdown: FeatureBreakdown = FeatureBreakdown(),
    val recentTransitions: List<String> = emptyList()
)

object RecognitionStateHolder {
    private val _state = MutableStateFlow(RecognitionSnapshot())
    val state: StateFlow<RecognitionSnapshot> = _state.asStateFlow()

    fun updateSnapshot(transform: (RecognitionSnapshot) -> RecognitionSnapshot) {
        _state.update(transform)
    }

    fun clearHistory() {
        _state.update { it.copy(recentTransitions = emptyList()) }
    }
}
