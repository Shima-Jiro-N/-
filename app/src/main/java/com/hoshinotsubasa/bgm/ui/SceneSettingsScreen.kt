package com.hoshinotsubasa.bgm.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoshinotsubasa.bgm.data.*

@Composable
fun SceneSettingsScreen(
    settings: BgmAppSettings,
    onUpdateSettings: (BgmAppSettings) -> Unit,
    onTestPlayScene: (GameScene) -> Unit,
    onStopPlayback: () -> Unit
) {
    var editingScene by remember { mutableStateOf<GameScene?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("全体設定・同時再生モード", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                Text("全体音量: ${(settings.masterVolume * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Slider(value = settings.masterVolume, onValueChange = { onUpdateSettings(settings.copy(masterVolume = it)) }, valueRange = 0f..1f)
                Text("ゲーム音声との同時再生方式", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                AudioFocusMode.entries.forEach { mode ->
                    FilterChip(selected = settings.audioFocusMode == mode, onClick = { onUpdateSettings(settings.copy(audioFocusMode = mode)) }, label = { Text(mode.label) })
                }
                Text(settings.audioFocusMode.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                Text("動作設定（再生／停止／維持）について", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text("・再生：この場面になったら選んだBGMを流します\n・停止：この場面になったらBGMを止めて無音にします\n・維持：曲を変えず、前の場面のBGMをそのまま流し続けます", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("自動切替（次のStage Eで有効化）", style = MaterialTheme.typography.bodyMedium)
                        Text("今は下の「テスト再生」で音出しをお試しください", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = settings.autoSwitchEnabled, onCheckedChange = { onUpdateSettings(settings.copy(autoSwitchEnabled = it)) })
                }
            }
        }

        GameScene.entries.forEach { scene ->
            val cfg = settings.configFor(scene)
            val mirrored = scene == GameScene.VS && cfg.useBattleBgm
            val names = cfg.trackIds.mapNotNull { id -> settings.tracks.firstOrNull { it.id == id }?.title }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(scene.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(scene.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider()
                    if (scene == GameScene.VS) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("対戦中と同じBGMを使う", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Switch(checked = cfg.useBattleBgm, onCheckedChange = { putScene(settings, scene, cfg.copy(useBattleBgm = it), onUpdateSettings) })
                        }
                    }
                    if (scene == GameScene.CUSTOM_ROOM) {
                        OutlinedButton(
                            onClick = {
                                val lobby = settings.configFor(GameScene.LOBBY)
                                putScene(settings, GameScene.CUSTOM_ROOM, lobby.copy(scene = GameScene.CUSTOM_ROOM), onUpdateSettings)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("ロビーと同じ設定をコピーする") }
                    }
                    if (!mirrored) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SceneBehavior.entries.forEach { b ->
                                FilterChip(selected = cfg.behavior == b, onClick = { putScene(settings, scene, cfg.copy(behavior = b), onUpdateSettings) }, label = { Text(b.label) })
                            }
                        }
                        Text(cfg.behavior.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        if (cfg.behavior == SceneBehavior.PLAY) {
                            Text(if (names.isEmpty()) "割り当て曲: なし" else "曲 (${names.size}): " + names.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = { editingScene = scene }, modifier = Modifier.fillMaxWidth()) { Text("この場面の曲を選ぶ") }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                PlaybackMode.entries.forEach { m ->
                                    FilterChip(selected = cfg.playbackMode == m, onClick = { putScene(settings, scene, cfg.copy(playbackMode = m), onUpdateSettings) }, label = { Text(m.label) })
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                RepeatMode.entries.forEach { r ->
                                    FilterChip(selected = cfg.repeatMode == r, onClick = { putScene(settings, scene, cfg.copy(repeatMode = r), onUpdateSettings) }, label = { Text(r.label) })
                                }
                            }
                            Text("場面音量: ${(cfg.volume * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(value = cfg.volume, onValueChange = { putScene(settings, scene, cfg.copy(volume = it), onUpdateSettings) }, valueRange = 0f..1f)
                        }
                    } else {
                        Text("「対戦中」の設定を使い、VSから対戦中へ移っても曲を継続します。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onTestPlayScene(scene) }, modifier = Modifier.weight(1f)) { Text("テスト再生") }
                        OutlinedButton(onClick = onStopPlayback) { Text("停止") }
                    }
                }
            }
        }
    }

    editingScene?.let { target ->
        var picked by remember(target) { mutableStateOf(settings.configFor(target).trackIds.toSet()) }
        AlertDialog(
            onDismissRequest = { editingScene = null },
            title = { Text("${target.displayName} の曲を選択") },
            text = {
                if (settings.tracks.isEmpty()) Text("先に「BGM」タブから曲を追加してください。")
                else Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    settings.tracks.forEach { tr ->
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = tr.id in picked, onCheckedChange = { on -> picked = if (on) picked + tr.id else picked - tr.id })
                            Text(tr.title, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val ordered = settings.tracks.map { it.id }.filter { it in picked }
                    putScene(settings, target, settings.configFor(target).copy(trackIds = ordered), onUpdateSettings)
                    editingScene = null
                }) { Text("決定") }
            },
            dismissButton = { TextButton(onClick = { editingScene = null }) { Text("閉じる") } }
        )
    }
}

private fun putScene(s: BgmAppSettings, sc: GameScene, cfg: SceneBgmConfig, cb: (BgmAppSettings) -> Unit) {
    val map = s.scenes.toMutableMap(); map[sc] = cfg; cb(s.copy(scenes = map))
}
