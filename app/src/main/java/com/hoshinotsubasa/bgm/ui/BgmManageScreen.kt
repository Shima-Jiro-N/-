package com.hoshinotsubasa.bgm.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hoshinotsubasa.bgm.audio.BgmPlaybackService
import com.hoshinotsubasa.bgm.audio.BgmPlaybackStatus
import com.hoshinotsubasa.bgm.audio.BgmUiState
import com.hoshinotsubasa.bgm.data.BgmAppSettings
import com.hoshinotsubasa.bgm.data.BgmSettingsStore
import com.hoshinotsubasa.bgm.data.BgmTrack

@Composable
fun BgmManageScreen(
    settings: BgmAppSettings,
    bgmState: BgmUiState,
    importStatusMessage: String?,
    onPickAudioFiles: () -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onDeleteTrack: (BgmTrack) -> Unit,
    onPreviewTrack: (BgmTrack) -> Unit,
    onStopPlayback: () -> Unit
) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<BgmTrack?>(null) }
    var lastSyncMs by remember { mutableLongStateOf(0L) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("BGM音源の取り込み", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("MP3・WAVをアプリ内にコピー保存します（最終音量 = 全体音量 × 場面音量 × 曲ごとの音量）。", style = MaterialTheme.typography.bodySmall)
                Button(onClick = onPickAudioFiles, modifier = Modifier.fillMaxWidth()) { Text("MP3 / WAVファイルを追加") }
                if (!importStatusMessage.isNullOrBlank()) {
                    Text(importStatusMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("登録済み曲一覧（${settings.tracks.size} 曲）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                if (settings.tracks.isEmpty()) {
                    Text("まだ曲が登録されていません。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    settings.tracks.forEachIndexed { idx, track ->
                        val playing = bgmState.status == BgmPlaybackStatus.PLAYING && bgmState.currentTrackId == track.id
                        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${idx + 1}. ${track.title}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${track.format} / ${track.fileName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("曲の個別音量: ${(track.volume * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = track.volume,
                                onValueChange = { v ->
                                    val nextTracks = settings.tracks.map { if (it.id == track.id) it.copy(volume = v) else it }
                                    BgmSettingsStore.save(context, settings.copy(tracks = nextTracks))
                                    val now = System.currentTimeMillis()
                                    if (now - lastSyncMs >= 150L) {
                                        lastSyncMs = now
                                        BgmPlaybackService.applySettingsIfActive(context)
                                    }
                                },
                                onValueChangeFinished = { BgmPlaybackService.applySettingsIfActive(context) },
                                valueRange = 0f..1f
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { if (playing) onStopPlayback() else onPreviewTrack(track) }, modifier = Modifier.weight(1f)) {
                                    Text(if (playing) "■ 停止" else "▶ 試聴")
                                }
                                OutlinedButton(onClick = { onMoveTrack(idx, -1) }, enabled = idx > 0) { Text("↑") }
                                OutlinedButton(onClick = { onMoveTrack(idx, 1) }, enabled = idx < settings.tracks.lastIndex) { Text("↓") }
                                TextButton(onClick = { pendingDelete = track }) { Text("削除") }
                            }
                            if (idx < settings.tracks.lastIndex) HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { del ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("曲を削除しますか？") },
            text = { Text("「${del.title}」を削除します。") },
            confirmButton = { TextButton(onClick = { onDeleteTrack(del); pendingDelete = null }) { Text("削除する") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("キャンセル") } }
        )
    }
}
// === END_OF_FILE ===
