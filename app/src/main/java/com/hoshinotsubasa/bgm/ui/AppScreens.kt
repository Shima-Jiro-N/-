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
import com.hoshinotsubasa.bgm.audio.*
import com.hoshinotsubasa.bgm.capture.*
import com.hoshinotsubasa.bgm.data.*
import com.hoshinotsubasa.bgm.diagnostics.*
import com.hoshinotsubasa.bgm.recognition.RecognitionStateHolder

@Composable
fun AppRootScreen(
    autoLaunchGame: Boolean,
    importStatusMessage: String?,
    onToggleAutoLaunchGame: (Boolean) -> Unit,
    onStartCapture: () -> Unit,
    onStopCapture: () -> Unit,
    onLaunchGame: () -> Unit,
    onPickAudioFiles: () -> Unit,
    onUpdateSettings: (BgmAppSettings) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onDeleteTrack: (BgmTrack) -> Unit,
    onPreviewTrack: (BgmTrack) -> Unit,
    onTestPlayScene: (GameScene) -> Unit,
    onPausePlayback: () -> Unit,
    onResumePlayback: () -> Unit,
    onStopPlayback: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val diagnostics = remember { DeviceInfoCollector.collect(context) }
    val captureState by CaptureStateHolder.state.collectAsState()
    val bgmState by BgmStateHolder.state.collectAsState()
    val settings by BgmSettingsStore.settings.collectAsState()
    val recogSnapshot by RecognitionStateHolder.state.collectAsState()

    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp).padding(top = 24.dp)) {
                    Text("星の翼 BGM自動切替", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("Stage B：2場面認識テスト版（ロビー／対戦中）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("♪") }, label = { Text("ホーム") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("◎") }, label = { Text("認識") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("♫") }, label = { Text("BGM") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Text("≡") }, label = { Text("場面") })
                NavigationBarItem(selected = tab == 4, onClick = { tab = 4 }, icon = { Text("⚙") }, label = { Text("診断") })
            }
        }
    ) { pad ->
        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> HomeScreen(captureState, bgmState, settings, recogSnapshot.stabilizedScene.label, autoLaunchGame, onToggleAutoLaunchGame, onStartCapture, onStopCapture, onLaunchGame, onPausePlayback, onResumePlayback, onStopPlayback)
                1 -> DebugRecognitionScreen(recogSnapshot, captureState)
                2 -> BgmManageScreen(settings, bgmState, importStatusMessage, onPickAudioFiles, onMoveTrack, onDeleteTrack, onPreviewTrack, onStopPlayback)
                3 -> SceneSettingsScreen(settings, onUpdateSettings, onTestPlayScene, onStopPlayback)
                else -> DiagnosticsScreen(diagnostics, captureState, bgmState, settings)
            }
        }
    }
}

@Composable
private fun HomeScreen(
    captureState: CaptureUiState, bgmState: BgmUiState, settings: BgmAppSettings, recognizedLabel: String,
    autoLaunchGame: Boolean, onToggleAutoLaunchGame: (Boolean) -> Unit,
    onStartCapture: () -> Unit, onStopCapture: () -> Unit, onLaunchGame: () -> Unit,
    onPausePlayback: () -> Unit, onResumePlayback: () -> Unit, onStopPlayback: () -> Unit
) {
    val context = LocalContext.current
    var useLegacy by remember { mutableStateOf(AppPreferences.isUseLegacyMediaPlayer(context)) }
    val capRun = captureState.status == CaptureStatus.RUNNING
    val preview = captureState.landscapeBitmap ?: captureState.latestBitmap

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("BGM再生状態 (${bgmState.engineName})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(bgmState.status.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                StatusRow("曲名", bgmState.currentTrackTitle)
                StatusRow("現在の認識場面", recognizedLabel)
                StatusRow("内部 / 再生中", "${bgmState.playerStateText} / ${bgmState.isActuallyPlaying} (抑制=${bgmState.suppressionReasonText})")
                StatusRow("経過 / 音量", "${bgmState.positionMs / 1000}秒 / 端末${bgmState.deviceVolumeText}")
                if (bgmState.lastError != null) Text("エラー: ${bgmState.lastError}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("標準MediaPlayerを使う", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = useLegacy, onCheckedChange = { useLegacy = it; AppPreferences.setUseLegacyMediaPlayer(context, it); onStopPlayback() })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (bgmState.status) {
                        BgmPlaybackStatus.PLAYING -> {
                            OutlinedButton(onClick = onPausePlayback, modifier = Modifier.weight(1f)) { Text("一時停止") }
                            Button(onClick = onStopPlayback, modifier = Modifier.weight(1f)) { Text("停止") }
                        }
                        BgmPlaybackStatus.PAUSED -> {
                            Button(onClick = onResumePlayback, modifier = Modifier.weight(1f)) { Text("再開") }
                            OutlinedButton(onClick = onStopPlayback, modifier = Modifier.weight(1f)) { Text("停止") }
                        }
                        else -> Unit
                    }
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("開始時に自動で星の翼を開く", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("画面取得を開始すると自動で起動します", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = autoLaunchGame, onCheckedChange = onToggleAutoLaunchGame)
                }
                OutlinedButton(onClick = onLaunchGame, modifier = Modifier.fillMaxWidth()) { Text("星の翼を開く") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("画面取得・認識テスト", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(captureState.status.label, style = MaterialTheme.typography.labelLarge)
                }
                if (captureState.lastError != null) Text("エラー: ${captureState.lastError}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Button(onClick = { if (capRun) onStopCapture() else onStartCapture() }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (capRun) "画面取得を停止" else "画面取得を開始")
                }
                if (preview != null) Image(bitmap = preview.asImageBitmap(), contentDescription = "プレビュー", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(130.dp).background(Color.Black))
                else Box(modifier = Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { Text("プレビュー待機中", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen(diagnostics: DeviceDiagnostics, captureState: CaptureUiState, bgmState: BgmUiState, settings: BgmAppSettings) {
    val context = LocalContext.current
    var refreshKey by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    val exitReasons = remember(refreshKey) { DiagLogger.getExitReasonsSummary(context) }
    val lastEx = remember(refreshKey) { DiagLogger.readLastException(context) }
    val events = remember(refreshKey) { DiagLogger.readRecentEvents(context, 60) }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { refreshKey++ }, modifier = Modifier.weight(1f)) { Text("ログ更新") }
            OutlinedButton(onClick = { DiagLogger.clearLogs(context); refreshKey++ }) { Text("消去") }
        }
        Button(onClick = {
            val full = buildString {
                appendLine(diagnostics.toCopyableReport(captureState, bgmState, settings))
                appendLine("内部=${bgmState.playerStateText} play=${bgmState.isActuallyPlaying} sup=${bgmState.suppressionReasonText} pos=${bgmState.positionMs}/${bgmState.durationMs}")
                appendLine("--- OS終了理由 ---"); appendLine(exitReasons)
                appendLine("--- 例外記録 ---"); appendLine(lastEx)
                appendLine("--- 直近イベント ---"); appendLine(events)
            }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("診断ログ", full))
            copied = true
        }, modifier = Modifier.fillMaxWidth()) { Text("診断情報＋ログをすべてコピー") }
        if (copied) Text("コピーしました！", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Card(modifier = Modifier.fillMaxWidth()) { Column(modifier = Modifier.padding(14.dp)) { Text("OS終了理由", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold); Text(exitReasons, style = MaterialTheme.typography.bodySmall) } }
        Card(modifier = Modifier.fillMaxWidth()) { Column(modifier = Modifier.padding(14.dp)) { Text("例外記録", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold); Text(lastEx, style = MaterialTheme.typography.bodySmall) } }
        Card(modifier = Modifier.fillMaxWidth()) { Column(modifier = Modifier.padding(14.dp)) { Text("イベントログ", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold); Text(events, style = MaterialTheme.typography.bodySmall) } }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
