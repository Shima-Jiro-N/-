package com.hoshinotsubasa.bgm.recognition

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DebugScene(val label: String) {
    LOBBY("ロビー"),
    CUSTOM_ROOM("カスタムルーム"),
    BAN_PICK("BAN / PICK"),
    VS("VS（ID含む）"),
    BATTLE("対戦中"),
    TRAINING("訓練所"),
    LOADING("ローディング（無音）"),
    GUIDE_VIDEO("攻略コーナー（無音）"),
    RESULT_HOLD("勝敗ロゴ停止"),
    VICTORY("勝利・リザルト"),
    DEFEAT("敗北・リザルト"),
    OUT_OF_GAME("ゲーム外（停止）"),
    UNCERTAIN("判定保留")
}

data class FeatureBreakdown(
    val lobbyScore: Float = 0f,
    val customRoomScore: Float = 0f,
    val banPickScore: Float = 0f,
    val vsScore: Float = 0f,
    val loadingSilentScore: Float = 0f,
    val battleScore: Float = 0f,
    val trainingScore: Float = 0f,
    val guideScore: Float = 0f,
    val victoryScore: Float = 0f,
    val defeatScore: Float = 0f,
    val detailText: String = "-"
)

data class RecognitionSnapshot(
    val stabilizedScene: DebugScene = DebugScene.UNCERTAIN,
    val rawScene: DebugScene = DebugScene.UNCERTAIN,
    val confidence: Float = 0f,
    val consecutiveCount: Int = 0,
    val requiredCount: Int = 2,
    val reason: String = "待機中（画面取得を開始すると判定します）",
    val activeBoundsText: String = "-",
    val avgLuma: Float = 0f,
    val breakdown: FeatureBreakdown = FeatureBreakdown(),
    val recentTransitions: List<String> = emptyList()
)

object RecognitionStateHolder {
    private val _state = MutableStateFlow(RecognitionSnapshot())
    val state: StateFlow<RecognitionSnapshot> = _state.asStateFlow()
    fun updateSnapshot(transform: (RecognitionSnapshot) -> RecognitionSnapshot) = _state.update(transform)
    fun clearHistory() = _state.update { it.copy(recentTransitions = emptyList()) }
}
// === END_OF_FILE ===
