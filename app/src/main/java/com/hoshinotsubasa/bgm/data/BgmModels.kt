package com.hoshinotsubasa.bgm.data

enum class GameScene(val displayName: String, val description: String, val defaultRepeat: RepeatMode) {
    LOBBY("ロビー", "メイン・編成・マッチング待機画面", RepeatMode.LOOP),
    CUSTOM_ROOM("カスタムルーム", "カスタム部屋の待機画面", RepeatMode.LOOP),
    MATCHING("マッチング中", "対戦相手を検索中", RepeatMode.LOOP),
    MATCH_SUCCESS("マッチング成功", "参戦確認ポップアップ", RepeatMode.LOOP),
    BAN_PICK("BAN / PICK", "キャラBAN・選択画面", RepeatMode.LOOP),
    VS("VS", "VS画面", RepeatMode.LOOP),
    LOADING_ID("ロード中・ID", "IDカード表示ロード画面", RepeatMode.LOOP),
    BATTLE_START("対戦開始", "STANDBY・カウントダウン", RepeatMode.LOOP),
    BATTLE("対戦中", "戦闘プレイ中", RepeatMode.LOOP),
    VICTORY("勝利・リザルト", "勝利表示〜リザルト", RepeatMode.ONCE),
    DEFEAT("敗北・リザルト", "敗北表示〜リザルト", RepeatMode.ONCE)
}

enum class PlaybackMode(val label: String) { SEQUENTIAL("順番"), RANDOM("ランダム"), RANDOM_FIXED("場面内固定") }
enum class RepeatMode(val label: String) { LOOP("ループ再生"), ONCE("1回再生") }
enum class SceneBehavior(val label: String) { PLAY("再生"), STOP("停止"), KEEP("維持") }

enum class AudioFocusMode(val label: String, val description: String) {
    MIX_WITH_GAME("同時再生優先（推奨）", "Audio Focusに干渉せず、ゲーム音・ボイスと重ねて鳴らします"),
    STANDARD("標準（Audio Focus取得）", "Android標準の音声割り込み制御を使います")
}

data class BgmTrack(val id: String, val title: String, val fileName: String, val filePath: String, val format: String, val addedAtMs: Long)

data class SceneBgmConfig(
    val scene: GameScene,
    val behavior: SceneBehavior = SceneBehavior.PLAY,
    val trackIds: List<String> = emptyList(),
    val playbackMode: PlaybackMode = PlaybackMode.SEQUENTIAL,
    val repeatMode: RepeatMode = scene.defaultRepeat,
    val volume: Float = 1.0f,
    val useBattleBgm: Boolean = false
)

data class BgmAppSettings(
    val masterVolume: Float = 1.0f,
    val audioFocusMode: AudioFocusMode = AudioFocusMode.MIX_WITH_GAME,
    val autoSwitchEnabled: Boolean = false,
    val tracks: List<BgmTrack> = emptyList(),
    val scenes: Map<GameScene, SceneBgmConfig> = emptyMap()
) {
    fun configFor(scene: GameScene): SceneBgmConfig = scenes[scene] ?: SceneBgmConfig(scene = scene)
    fun effectiveConfigFor(scene: GameScene): SceneBgmConfig {
        val raw = configFor(scene)
        if (scene == GameScene.VS && raw.useBattleBgm) {
            return configFor(GameScene.BATTLE).copy(scene = GameScene.VS, useBattleBgm = true)
        }
        return raw
    }
}
