package com.hoshinotsubasa.bgm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoshinotsubasa.bgm.audio.BgmPlaybackService
import com.hoshinotsubasa.bgm.audio.BgmPlaybackStatus
import com.hoshinotsubasa.bgm.audio.BgmUiState
import com.hoshinotsubasa.bgm.data.BgmAppSettings
import com.hoshinotsubasa.bgm.data.BgmSettingsStore
import com.hoshinotsubasa.bgm.data.BgmTrack
import com.hoshinotsubasa.bgm.ui.theme.HoshinoColors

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
    var expandedId by remember { mutableStateOf<String?>(null) }
    var lastSyncMs by remember { mutableLongStateOf(0L) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("BGM音源の取り込み", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                Text(
                    "MP3・WAVをアプリ内にコピー保存します（音量 = 全体 × 場面 × 曲個別）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = HoshinoColors.TextMuted
                )
                Button(
                    onClick = onPickAudioFiles,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.Gold, contentColor = Color(0xFF101520))
                ) {
                    Text("MP3 / WAVファイルを追加", fontWeight = FontWeight.Bold)
                }
                if (!importStatusMessage.isNullOrBlank()) {
                    Text(importStatusMessage, style = MaterialTheme.typography.bodySmall, color = HoshinoColors.Cyan)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "登録済み曲一覧（${settings.tracks.size} 曲）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = HoshinoColors.TextPrimary
            )
            if (settings.tracks.isNotEmpty()) {
                Text("タップで音量・並び替え", fontSize = 11.sp, color = HoshinoColors.TextMuted)
            }
        }

        if (settings.tracks.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
                border = BorderStroke(1.dp, HoshinoColors.CardBorder)
            ) {
                Text(
                    "まだ曲が登録されていません。上のボタンから追加してください。",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = HoshinoColors.TextMuted
                )
            }
        } else {
            settings.tracks.forEachIndexed { idx, track ->
                val playing = bgmState.status == BgmPlaybackStatus.PLAYING && bgmState.currentTrackId == track.id
                val expanded = expandedId == track.id
                val borderColor = when {
                    playing -> HoshinoColors.Cyan
                    expanded -> HoshinoColors.Gold
                    else -> HoshinoColors.CardBorder
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
                    border = BorderStroke(if (playing || expanded) 1.5.dp else 1.dp, borderColor)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expandedId = if (expanded) null else track.id }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(if (playing) HoshinoColors.Cyan else HoshinoColors.CardBgElevated)
                                    .border(1.dp, if (playing) HoshinoColors.Cyan else HoshinoColors.CardBorder, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "${idx + 1}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (playing) Color(0xFF07131D) else HoshinoColors.TextMuted
                                )
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    track.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (playing) HoshinoColors.Cyan else HoshinoColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(HoshinoColors.CardBgElevated)
                                            .border(1.dp, HoshinoColors.CardBorder, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 1.dp)
                                    ) {
                                        Text(track.format, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.Gold)
                                    }
                                    Text(
                                        "音量 ${(track.volume * 100).toInt()}%  •  ${track.fileName}",
                                        fontSize = 11.sp,
                                        color = HoshinoColors.TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (playing) HoshinoColors.StopRedSoft else HoshinoColors.CyanSoft)
                                    .border(1.dp, if (playing) HoshinoColors.StopRed else HoshinoColors.Cyan.copy(alpha = 0.6f), RoundedCornerShape(50))
                                    .clickable { if (playing) onStopPlayback() else onPreviewTrack(track) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    if (playing) "■ 停止" else "▶ 試聴",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (playing) HoshinoColors.StopRed else HoshinoColors.Cyan
                                )
                            }
                        }

                        AnimatedVisibility(visible = expanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HorizontalDivider(color = HoshinoColors.CardBorder)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text("曲音量", fontSize = 12.sp, color = HoshinoColors.TextMuted)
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
                                        valueRange = 0f..1f,
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = HoshinoColors.Cyan,
                                            activeTrackColor = HoshinoColors.Cyan,
                                            inactiveTrackColor = HoshinoColors.CardBgElevated
                                        )
                                    )
                                    Text("${(track.volume * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.Cyan)
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = { onMoveTrack(idx, -1) },
                                        enabled = idx > 0,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                                    ) { Text("↑ 上へ", fontSize = 12.sp, color = HoshinoColors.TextPrimary) }
                                    OutlinedButton(
                                        onClick = { onMoveTrack(idx, 1) },
                                        enabled = idx < settings.tracks.lastIndex,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                                    ) { Text("↓ 下へ", fontSize = 12.sp, color = HoshinoColors.TextPrimary) }
                                    OutlinedButton(
                                        onClick = { pendingDelete = track },
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, HoshinoColors.StopRed.copy(alpha = 0.5f)),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HoshinoColors.StopRed)
                                    ) { Text("削除", fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { del ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = HoshinoColors.CardBg,
            titleContentColor = HoshinoColors.TextPrimary,
            textContentColor = HoshinoColors.TextMuted,
            title = { Text("曲を削除しますか？", fontWeight = FontWeight.Bold) },
            text = { Text("「${del.title}」を削除します。") },
            confirmButton = {
                TextButton(onClick = { onDeleteTrack(del); pendingDelete = null }) {
                    Text("削除する", fontWeight = FontWeight.Bold, color = HoshinoColors.StopRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("キャンセル", color = HoshinoColors.TextMuted)
                }
            }
        )
    }
}
// === END_OF_FILE ===
