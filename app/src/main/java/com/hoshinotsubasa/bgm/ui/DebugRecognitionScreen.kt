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
fun DebugRecognitionScreen(
    snapshot: RecognitionSnapshot,
    captureState: CaptureUiState
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val bd = snapshot.breakdown
    val preview = captureState.landscapeBitmap ?: captureState.latestBitmap

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("現在の認識結果（自動切替はまだOFF）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    text = snapshot.stabilizedScene.label,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                RecogRow("生判定 / 連続", "${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                RecogRow("確信度", "${(snapshot.confidence * 100).toInt()}%")
                Text("判定理由: ${snapshot.reason}", style = MaterialTheme.typography.bodySmall)
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("UIパーツ別スコア内訳", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                RecogRow("対戦中 総合スコア", "${pct(bd.battleScore)}%")
                Text(
                    "レーダー=${pct(bd.radarScore)}% / 左上ゲージ=${pct(bd.teamGaugeScore)}% / タイマー=${pct(bd.timerScore)}% / Boost=${pct(bd.boostScore)}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                RecogRow("ロビー 総合スコア", "${pct(bd.lobbyScore)}%")
                Text(
                    "上部黄=${pct(bd.lobbyTopYellowScore)}% / 右下黄=${pct(bd.lobbyBottomRightYellowScore)}% / メニュー=${pct(bd.lobbyBottomMenuScore)}% / 別画面抑止=${pct(bd.otherScreenPenalty)}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Text("描画範囲: ${snapshot.activeBoundsText} (明るさ=${"%.1f".format(snapshot.avgLuma)})", style = MaterialTheme.typography.bodySmall)
            }
        }

        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = "最新取得画像",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().height(130.dp).background(Color.Black)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val text = buildString {
                        appendLine("=== 2場面認識テスト結果 ===")
                        appendLine("確定=${snapshot.stabilizedScene.label} 生=${snapshot.rawScene.label} (${snapshot.consecutiveCount}/${snapshot.requiredCount})")
                        appendLine("確信度=${(snapshot.confidence * 100).toInt()}% 理由=${snapshot.reason}")
                        appendLine("対戦=${pct(bd.battleScore)}% [radar=${pct(bd.radarScore)} gauge=${pct(bd.teamGaugeScore)} timer=${pct(bd.timerScore)} boost=${pct(bd.boostScore)}]")
                        appendLine("ロビー=${pct(bd.lobbyScore)}% [top=${pct(bd.lobbyTopYellowScore)} br=${pct(bd.lobbyBottomRightYellowScore)} menu=${pct(bd.lobbyBottomMenuScore)} other=${pct(bd.otherScreenPenalty)}]")
                        appendLine("領域=${snapshot.activeBoundsText} luma=${"%.1f".format(snapshot.avgLuma)}")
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
        if (copied) Text("コピーしました！このままチャットに貼り付けられます。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("切り替わり履歴（直近30件）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                if (snapshot.recentTransitions.isEmpty()) {
                    Text("まだ切り替わりはありません（ゲーム中にロビーと対戦中を行き来すると記録されます）", style = MaterialTheme.typography.bodySmall)
                } else {
                    snapshot.recentTransitions.reversed().forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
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
