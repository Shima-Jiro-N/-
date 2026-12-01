package com.hoshinotsubasa.bgm.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoshinotsubasa.bgm.capture.CaptureStatus
import com.hoshinotsubasa.bgm.capture.CaptureUiState
import com.hoshinotsubasa.bgm.capture.ScreenCaptureService
import com.hoshinotsubasa.bgm.recognition.DebugScene
import com.hoshinotsubasa.bgm.recognition.RecognitionSnapshot
import com.hoshinotsubasa.bgm.recognition.RecognitionStateHolder
import com.hoshinotsubasa.bgm.recognition.SceneTemplates
import com.hoshinotsubasa.bgm.ui.theme.HoshinoColors

@Composable
fun DebugRecognitionScreen(snapshot: RecognitionSnapshot, captureState: CaptureUiState) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    val bd = snapshot.breakdown
    val preview = captureState.landscapeBitmap ?: captureState.latestBitmap
    var tplSummary by remember { mutableStateOf(SceneTemplates.summary(context)) }
    LaunchedEffect(snapshot, captureState.totalFrames) { tplSummary = SceneTemplates.summary(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 現在の認識結果カード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("現在の認識結果", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.TextMuted)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(HoshinoColors.GoldSoft)
                            .border(1.dp, HoshinoColors.Gold.copy(alpha = 0.5f), RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text("確信度 ${(snapshot.confidence * 100).toInt()}%", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = HoshinoColors.Gold)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(50))
                        .background(HoshinoColors.CyanSoft)
                        .border(1.dp, HoshinoColors.Cyan.copy(alpha = 0.65f), RoundedCornerShape(50))
                        .padding(vertical = 10.dp, horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        snapshot.stabilizedScene.label,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = HoshinoColors.Cyan
                    )
                }

                RecogRow("生判定 / 連続", "${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                Text("判定理由: ${snapshot.reason}", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
            }
        }

        // スコア内訳ゲージカード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("認識スコア内訳", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                HorizontalDivider(color = HoshinoColors.CardBorder)

                ScoreBarRow("ロビー", bd.lobbyScore)
                ScoreBarRow("カスタムルーム", bd.customRoomScore)
                ScoreBarRow("BAN / PICK", bd.banPickScore)
                ScoreBarRow("VS（ID含む）", bd.vsScore)
                ScoreBarRow("対戦中", bd.battleScore)
                ScoreBarRow("訓練所", bd.trainingScore)
                ScoreBarRow("ローディング(無音)", bd.loadingSilentScore, accent = HoshinoColors.Gold)
                ScoreBarRow("攻略コーナー(無音)", bd.guideScore, accent = HoshinoColors.Gold)
                ScoreBarRow("勝利・リザルト", bd.victoryScore)
                ScoreBarRow("敗北・リザルト", bd.defeatScore)

                HorizontalDivider(color = HoshinoColors.CardBorder)
                Text("詳細: ${bd.detailText}", fontSize = 11.sp, color = HoshinoColors.TextMuted)
                Text("領域: ${snapshot.activeBoundsText} (明るさ=${"%.1f".format(snapshot.avgLuma)})", fontSize = 11.sp, color = HoshinoColors.TextMuted)
            }
        }

        // 保険用：画面登録カード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("登録した画面（保険用）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                Text(tplSummary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = HoshinoColors.Cyan)
                Text(
                    "自動認識が合わない場合のみ、ボタンを押してゲームへ切り替え10秒待つと登録できます（通知バーからも登録可）。",
                    fontSize = 11.sp,
                    color = HoshinoColors.TextMuted
                )
                val running = captureState.status == CaptureStatus.RUNNING
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = running,
                        onClick = { ScreenCaptureService.requestRegister(context, DebugScene.LOBBY, 10_000L) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                    ) { Text("ロビーを登録", fontSize = 12.sp, color = if (running) HoshinoColors.TextPrimary else HoshinoColors.TextMuted) }
                    OutlinedButton(
                        enabled = running,
                        onClick = { ScreenCaptureService.requestRegister(context, DebugScene.CUSTOM_ROOM, 10_000L) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                    ) { Text("カスタムを登録", fontSize = 12.sp, color = if (running) HoshinoColors.TextPrimary else HoshinoColors.TextMuted) }
                }
                OutlinedButton(
                    onClick = { SceneTemplates.clear(context); tplSummary = SceneTemplates.summary(context) },
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, HoshinoColors.StopRed.copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = HoshinoColors.StopRed)
                ) { Text("登録を全て削除", fontSize = 12.sp) }
            }
        }

        if (preview != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
                border = BorderStroke(1.dp, HoshinoColors.CardBorder)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { showPreview = !showPreview },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("最新取得画像", fontSize = 12.sp, color = HoshinoColors.TextMuted)
                        Text(if (showPreview) "閉じる ▲" else "表示 ▼", fontSize = 12.sp, color = HoshinoColors.Cyan)
                    }
                    if (showPreview) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "最新取得画像",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(110.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.Black)
                        )
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val text = buildString {
                        appendLine("=== 認識テスト結果 (Stage E) ===")
                        appendLine("確定=${snapshot.stabilizedScene.label} 生=${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                        appendLine("確信度=${(snapshot.confidence * 100).toInt()}% 理由=${snapshot.reason}")
                        appendLine("ロビー=${pct(bd.lobbyScore)} カスタム=${pct(bd.customRoomScore)} BP=${pct(bd.banPickScore)} VS=${pct(bd.vsScore)} 対戦=${pct(bd.battleScore)} 訓練=${pct(bd.trainingScore)} 読込=${pct(bd.loadingSilentScore)} 攻略=${pct(bd.guideScore)} 勝=${pct(bd.victoryScore)} 敗=${pct(bd.defeatScore)}")
                        appendLine("詳細=${bd.detailText}")
                        appendLine("--- 切り替わり履歴 ---")
                        if (snapshot.recentTransitions.isEmpty()) appendLine("なし") else snapshot.recentTransitions.forEach { appendLine(it) }
                    }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("認識ログ", text))
                    copied = true
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.Gold, contentColor = Color(0xFF101520))
            ) { Text("認識結果をコピー", fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = { RecognitionStateHolder.clearHistory() },
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, HoshinoColors.CardBorder)
            ) { Text("履歴消去", color = HoshinoColors.TextPrimary) }
        }
        if (copied) Text("コピーしました！", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.Cyan)

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("切り替わり履歴（直近40件）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                HorizontalDivider(color = HoshinoColors.CardBorder)
                if (snapshot.recentTransitions.isEmpty()) {
                    Text("まだ切り替わりはありません", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
                } else {
                    snapshot.recentTransitions.reversed().forEach {
                        Text(it, fontSize = 11.sp, color = HoshinoColors.TextMuted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScoreBarRow(label: String, score: Float, accent: Color = HoshinoColors.Cyan) {
    val p = score.coerceIn(0f, 1f)
    val pctInt = pct(p)
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 12.sp, color = if (pctInt >= 50) HoshinoColors.TextPrimary else HoshinoColors.TextMuted)
            Text("$pctInt%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (pctInt >= 50) accent else HoshinoColors.TextMuted)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(50))
                .background(HoshinoColors.CardBgElevated)
        ) {
            if (p > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(p)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(accent)
                )
            }
        }
    }
}

@Composable
private fun RecogRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = HoshinoColors.TextMuted)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
    }
}

private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
// === END_OF_FILE ===
