package com.hoshinotsubasa.bgm.recognition

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DebugScene(val label: String) {
    LOBBY("ロビー"),
    CUSTOM_ROOM("カスタムルーム"),
    MATCHING("マッチング中"),
    MATCH_SUCCESS("マッチング成功"),
    BAN_PICK("BAN / PICK"),
    VS("VS"),
    LOADING_ID("ロード中・ID"),
    BATTLE_START("対戦開始"),
    BATTLE("対戦中"),
    VICTORY("勝利・リザルト"),
    DEFEAT("敗北・リザルト"),
    UNCERTAIN("判定保留")
}

data class FeatureBreakdown(
    val lobbyScore: Float = 0f,
    val customRoomScore: Float = 0f,
    val matchingScore: Float = 0f,
    val matchSuccessScore: Float = 0f,
    val banPickScore: Float = 0f,
    val vsScore: Float = 0f,
    val loadingIdScore: Float = 0f,
    val battleStartScore: Float = 0f,
    val battleScore: Float = 0f,
    val victoryScore: Float = 0f,
    val defeatScore: Float = 0f,
    val detailText: String = "-"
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
    fun updateSnapshot(transform: (RecognitionSnapshot) -> RecognitionSnapshot) = _state.update(transform)
    fun clearHistory() = _state.update { it.copy(recentTransitions = emptyList()) }
}
