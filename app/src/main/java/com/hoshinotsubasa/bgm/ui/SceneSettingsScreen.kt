package com.hoshinotsubasa.bgm.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoshinotsubasa.bgm.data.*
import com.hoshinotsubasa.bgm.ui.theme.HoshinoColors

@Composable
fun SceneSettingsScreen(
    settings: BgmAppSettings,
    onUpdateSettings: (BgmAppSettings) -> Unit,
    onTestPlayScene: (GameScene) -> Unit,
    onStopPlayback: () -> Unit
) {
    var editingScene by remember { mutableStateOf<GameScene?>(null) }
    var expandedScene by remember { mutableStateOf<GameScene?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 全体音量・同時再生モードカード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("全体音量", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                    Text("${(settings.masterVolume * 100).toInt()}%", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.Cyan)
                }
                Slider(
                    value = settings.masterVolume,
                    onValueChange = { onUpdateSettings(settings.copy(masterVolume = it)) },
                    valueRange = 0f..1f,
                    colors = starwardSliderColors()
                )
                HorizontalDivider(color = HoshinoColors.CardBorder)
                Text("同時再生モード（ゲーム音声との重ね方）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = HoshinoColors.TextMuted)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioFocusMode.entries.forEach { mode ->
                        val selected = settings.audioFocusMode == mode
                        StarwardChip(
                            text = if (mode == AudioFocusMode.MIX_WITH_GAME) "同時再生優先" else "標準(割り込み)",
                            selected = selected,
                            accent = HoshinoColors.Cyan,
                            modifier = Modifier.weight(1f),
                            onClick = { onUpdateSettings(settings.copy(audioFocusMode = mode)) }
                        )
                    }
                }
                Text(settings.audioFocusMode.description, fontSize = 11.sp, color = HoshinoColors.TextMuted)
            }
        }

        // 各場面のアコーディオンカード
        GameScene.entries.forEach { scene ->
            val cfg = settings.configFor(scene)
            val mirrored = scene == GameScene.VS && cfg.useBattleBgm
            val effectiveBehavior = if (mirrored) settings.configFor(GameScene.BATTLE).behavior else cfg.behavior
            val names = cfg.trackIds.mapNotNull { id -> settings.tracks.firstOrNull { it.id == id }?.title }
            val expanded = expandedScene == scene

            val stripeColor = when {
                expanded -> HoshinoColors.Gold
                effectiveBehavior == SceneBehavior.PLAY -> HoshinoColors.Cyan
                effectiveBehavior == SceneBehavior.STOP -> HoshinoColors.StopRed
                else -> HoshinoColors.KeepGray
            }

            val badgeBg = when (effectiveBehavior) {
                SceneBehavior.PLAY -> HoshinoColors.Cyan
                SceneBehavior.STOP -> HoshinoColors.StopRedSoft
                SceneBehavior.KEEP -> HoshinoColors.KeepGraySoft
            }
            val badgeBorder = when (effectiveBehavior) {
                SceneBehavior.PLAY -> HoshinoColors.Cyan
                SceneBehavior.STOP -> HoshinoColors.StopRed.copy(alpha = 0.65f)
                SceneBehavior.KEEP -> HoshinoColors.KeepGray.copy(alpha = 0.45f)
            }
            val badgeTextColor = when (effectiveBehavior) {
                SceneBehavior.PLAY -> Color(0xFF07131D)
                SceneBehavior.STOP -> HoshinoColors.StopRed
                SceneBehavior.KEEP -> HoshinoColors.KeepGray
            }

            val summaryText = when {
                mirrored -> "対戦中と同じBGMを継続"
                cfg.behavior == SceneBehavior.PLAY -> if (names.isEmpty()) "曲未設定（タップして選択）" else names.joinToString(", ")
                cfg.behavior == SceneBehavior.STOP -> "無音にします"
                else -> "前の場面の曲を継続"
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
                border = BorderStroke(if (expanded) 1.5.dp else 1.dp, if (expanded) HoshinoColors.Gold else HoshinoColors.CardBorder)
            ) {
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(stripeColor)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        // ヘッダ行（タップで展開/折りたたみ）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expandedScene = if (expanded) null else scene }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    scene.displayName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (expanded) HoshinoColors.Gold else HoshinoColors.TextPrimary
                                )
                                Text(
                                    summaryText,
                                    fontSize = 11.sp,
                                    color = if (cfg.behavior == SceneBehavior.PLAY && names.isNotEmpty() && !mirrored) HoshinoColors.TextMuted else HoshinoColors.TextMuted.copy(alpha = 0.8f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(badgeBg)
                                        .border(1.dp, badgeBorder, RoundedCornerShape(50))
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                ) {
                                    Text(effectiveBehavior.label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = badgeTextColor)
                                }
                                Text(if (expanded) "▴" else "▾", fontSize = 13.sp, color = HoshinoColors.TextMuted)
                            }
                        }

                        // 展開コンテンツ
                        AnimatedVisibility(visible = expanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                HorizontalDivider(color = HoshinoColors.CardBorder)
                                Text(scene.description, fontSize = 12.sp, color = HoshinoColors.TextMuted)

                                if (scene == GameScene.VS) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("対戦中と同じBGMを使う", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = HoshinoColors.TextPrimary)
                                        Switch(
                                            checked = cfg.useBattleBgm,
                                            onCheckedChange = { putScene(settings, scene, cfg.copy(useBattleBgm = it), onUpdateSettings) },
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = Color.White,
                                                checkedTrackColor = HoshinoColors.Cyan,
                                                uncheckedThumbColor = HoshinoColors.TextMuted,
                                                uncheckedTrackColor = HoshinoColors.CardBgElevated,
                                                uncheckedBorderColor = HoshinoColors.CardBorder
                                            )
                                        )
                                    }
                                }

                                if (scene == GameScene.CUSTOM_ROOM) {
                                    OutlinedButton(
                                        onClick = {
                                            val lobby = settings.configFor(GameScene.LOBBY)
                                            putScene(settings, GameScene.CUSTOM_ROOM, lobby.copy(scene = GameScene.CUSTOM_ROOM), onUpdateSettings)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                                    ) { Text("ロビーと同じ設定をコピーする", fontSize = 12.sp, color = HoshinoColors.Cyan) }
                                }

                                if (!mirrored) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SceneBehavior.entries.forEach { b ->
                                            val chipAccent = when (b) {
                                                SceneBehavior.PLAY -> HoshinoColors.Cyan
                                                SceneBehavior.STOP -> HoshinoColors.StopRed
                                                SceneBehavior.KEEP -> HoshinoColors.KeepGray
                                            }
                                            StarwardChip(
                                                text = b.label,
                                                selected = cfg.behavior == b,
                                                accent = chipAccent,
                                                modifier = Modifier.weight(1f),
                                                onClick = { putScene(settings, scene, cfg.copy(behavior = b), onUpdateSettings) }
                                            )
                                        }
                                    }

                                    if (cfg.behavior == SceneBehavior.PLAY) {
                                        OutlinedButton(
                                            onClick = { editingScene = scene },
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(50),
                                            border = BorderStroke(1.dp, HoshinoColors.CardBorder),
                                            colors = ButtonDefaults.outlinedButtonColors(containerColor = HoshinoColors.CardBgElevated)
                                        ) { Text("この場面の曲を選ぶ", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = HoshinoColors.TextPrimary) }

                                        Text(
                                            if (names.isEmpty()) "設定: なし" else "設定: ${names.joinToString(", ")}",
                                            fontSize = 12.sp,
                                            color = if (names.isEmpty()) HoshinoColors.TextMuted else HoshinoColors.Gold
                                        )

                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            PlaybackMode.entries.forEach { m ->
                                                StarwardChip(
                                                    text = m.label,
                                                    selected = cfg.playbackMode == m,
                                                    accent = HoshinoColors.Gold,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { putScene(settings, scene, cfg.copy(playbackMode = m), onUpdateSettings) }
                                                )
                                            }
                                        }

                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            RepeatMode.entries.forEach { r ->
                                                StarwardChip(
                                                    text = r.label,
                                                    selected = cfg.repeatMode == r,
                                                    accent = HoshinoColors.Cyan,
                                                    modifier = Modifier.weight(1f),
                                                    onClick = { putScene(settings, scene, cfg.copy(repeatMode = r), onUpdateSettings) }
                                                )
                                            }
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Text("音量", fontSize = 12.sp, color = HoshinoColors.TextMuted)
                                            Slider(
                                                value = cfg.volume,
                                                onValueChange = { putScene(settings, scene, cfg.copy(volume = it), onUpdateSettings) },
                                                valueRange = 0f..1f,
                                                modifier = Modifier.weight(1f),
                                                colors = starwardSliderColors()
                                            )
                                            Text("${(cfg.volume * 100).toInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.Cyan)
                                        }
                                    }
                                } else {
                                    Text("「対戦中」の設定を使い、VSから対戦中へ移っても曲を継続します。", fontSize = 12.sp, color = HoshinoColors.TextMuted)
                                }

                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onTestPlayScene(scene) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(50),
                                        colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.CyanSoft, contentColor = HoshinoColors.Cyan),
                                        border = BorderStroke(1.dp, HoshinoColors.Cyan.copy(alpha = 0.5f))
                                    ) { Text("▶ テスト再生", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                                    OutlinedButton(
                                        onClick = onStopPlayback,
                                        shape = RoundedCornerShape(50),
                                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                                    ) { Text("■ 停止", fontSize = 12.sp, color = HoshinoColors.TextPrimary) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingScene?.let { target ->
        var picked by remember(target) { mutableStateOf(settings.configFor(target).trackIds.toSet()) }
        AlertDialog(
            onDismissRequest = { editingScene = null },
            containerColor = HoshinoColors.CardBg,
            titleContentColor = HoshinoColors.TextPrimary,
            textContentColor = HoshinoColors.TextPrimary,
            title = { Text("${target.displayName} の曲を選択", fontWeight = FontWeight.Bold) },
            text = {
                if (settings.tracks.isEmpty()) {
                    Text("先に「BGM」タブから曲を追加してください。", color = HoshinoColors.TextMuted)
                } else {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        settings.tracks.forEach { tr ->
                            val checked = tr.id in picked
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { picked = if (checked) picked - tr.id else picked + tr.id }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { on -> picked = if (on) picked + tr.id else picked - tr.id },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = HoshinoColors.Cyan,
                                        checkmarkColor = Color(0xFF07131D),
                                        uncheckedColor = HoshinoColors.TextMuted
                                    )
                                )
                                Text(tr.title, style = MaterialTheme.typography.bodyMedium, color = HoshinoColors.TextPrimary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val ordered = settings.tracks.map { it.id }.filter { it in picked }
                    putScene(settings, target, settings.configFor(target).copy(trackIds = ordered), onUpdateSettings)
                    editingScene = null
                }) { Text("決定", fontWeight = FontWeight.Bold, color = HoshinoColors.Gold) }
            },
            dismissButton = {
                TextButton(onClick = { editingScene = null }) { Text("閉じる", color = HoshinoColors.TextMuted) }
            }
        )
    }
}

@Composable
private fun StarwardChip(
    text: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) accent.copy(alpha = 0.18f) else HoshinoColors.CardBgElevated)
            .border(1.dp, if (selected) accent else HoshinoColors.CardBorder, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) accent else HoshinoColors.TextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun starwardSliderColors() = SliderDefaults.colors(
    thumbColor = HoshinoColors.Cyan,
    activeTrackColor = HoshinoColors.Cyan,
    inactiveTrackColor = HoshinoColors.CardBgElevated
)

private fun putScene(s: BgmAppSettings, sc: GameScene, cfg: SceneBgmConfig, cb: (BgmAppSettings) -> Unit) {
    val map = s.scenes.toMutableMap(); map[sc] = cfg; cb(s.copy(scenes = map))
}
// === END_OF_FILE ===
