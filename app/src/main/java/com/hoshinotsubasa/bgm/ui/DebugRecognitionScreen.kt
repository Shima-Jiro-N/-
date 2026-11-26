package com.hoshinotsubasa.bgm.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoshinotsubasa.bgm.capture.CaptureUiState
import com.hoshinotsubasa.bgm.recognition.RecognitionSnapshot
import com.hoshinotsubasa.bgm.recognition.RecognitionStateHolder

@Composable
fun DebugRecognitionScreen(snapshot: RecognitionSnapshot, captureState: CaptureUiState) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val bd = snapshot.breakdown
    val preview = captureState.landscapeBitmap ?: captureState.latestBitmap

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("現在の認識結果（全場面テスト／自動切替はまだOFF）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(snapshot.stabilizedScene.label, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                RecogRow("生判定 / 連続", "${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                RecogRow("確信度", "${(snapshot.confidence * 100).toInt()}%")
                Text("判定理由: ${snapshot.reason}", style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("全場面スコア内訳", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                RecogRow("ロビー / カスタム", "${pct(bd.lobbyScore)}% / ${pct(bd.customRoomScore)}%")
                RecogRow("マッチ中 / 成功", "${pct(bd.matchingScore)}% / ${pct(bd.matchSuccessScore)}%")
                RecogRow("BAN・PICK / VS", "${pct(bd.banPickScore)}% / ${pct(bd.vsScore)}%")
                RecogRow("ロードID / 開始", "${pct(bd.loadingIdScore)}% / ${pct(bd.battleStartScore)}%")
                RecogRow("対戦中 / 勝利 / 敗北", "${pct(bd.battleScore)}% / ${pct(bd.victoryScore)}% / ${pct(bd.defeatScore)}%")
                HorizontalDivider()
                Text("詳細: ${bd.detailText}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("領域: ${snapshot.activeBoundsText} (明るさ=${"%.1f".format(snapshot.avgLuma)})", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (preview != null) {
            Image(bitmap = preview.asImageBitmap(), contentDescription = "最新取得画像", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(110.dp).background(Color.Black))
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val text = buildString {
                        appendLine("=== 全場面認識テスト結果 (Stage D2) ===")
                        appendLine("確定=${snapshot.stabilizedScene.label} 生=${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                        appendLine("確信度=${(snapshot.confidence * 100).toInt()}% 理由=${snapshot.reason}")
                        appendLine("ロビー=${pct(bd.lobbyScore)} カスタム=${pct(bd.customRoomScore)} マッチ中=${pct(bd.matchingScore)} 成功=${pct(bd.matchSuccessScore)} BP=${pct(bd.banPickScore)} VS=${pct(bd.vsScore)} ID=${pct(bd.loadingIdScore)} 開始=${pct(bd.battleStartScore)} 対戦=${pct(bd.battleScore)} 勝=${pct(bd.victoryScore)} 敗=${pct(bd.defeatScore)}")
                        appendLine("詳細=${bd.detailText}")
                        appendLine("--- 切り替わり履歴 ---")
                        if (snapshot.recentTransitions.isEmpty()) appendLine("なし") else snapshot.recentTransitions.forEach { appendLine(it) }
                    }
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("認識ログ", text))
                    copied = true
                },
                modifier = Modifier.weight(1f)
            ) { Text("認識結果をコピー") }
            OutlinedButton(onClick = { RecognitionStateHolder.clearHistory() }) { Text("履歴消去") }
        }
        if (copied) Text("コピーしました！", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("切り替わり履歴（直近40件）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (snapshot.recentTransitions.isEmpty()) Text("まだ切り替わりはありません", style = MaterialTheme.typography.bodySmall)
                else snapshot.recentTransitions.reversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun RecogRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}

private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
