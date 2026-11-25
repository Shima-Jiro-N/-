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

    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp).padding(top = 24.dp)) {
                    Text("星の翼 BGM自動切替", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text("第2段階：BGM管理・同時再生検証版(診断付)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("♪") }, label = { Text("ホーム") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("♫") }, label = { Text("BGM") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("≡") }, label = { Text("場面") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Text("⚙") }, label = { Text("診断") })
            }
        }
    ) { pad ->
        Column(modifier = Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> HomeScreen(captureState, bgmState, settings, autoLaunchGame, onToggleAutoLaunchGame, onStartCapture, onStopCapture, onLaunchGame, onPausePlayback, onResumePlayback, onStopPlayback)
                1 -> BgmManageScreen(settings, bgmState, importStatusMessage, onPickAudioFiles, onMoveTrack, onDeleteTrack, onPreviewTrack, onStopPlayback)
                2 -> SceneSettingsScreen(settings, onUpdateSettings, onTestPlayScene, onStopPlayback)
                else -> DiagnosticsScreen(diagnostics, captureState, bgmState, settings)
            }
        }
    }
}

@Composable
private fun HomeScreen(
    captureState: CaptureUiState, bgmState: BgmUiState, settings: BgmAppSettings,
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
                StatusRow("内部状態", "${bgmState.playerStateText} / 再生中=${bgmState.isActuallyPlaying}")
                StatusRow("経過 / 長さ", "${bgmState.positionMs / 1000}秒 / ${bgmState.durationMs / 1000}秒")
                StatusRow("端末メディア音量", "${bgmState.deviceVolumeText} (出力:${(bgmState.effectiveVolume * 100).toInt()}%)")
                StatusRow("サイズ", "${bgmState.fileSizeBytes / 1024} KB")
                if (bgmState.lastError != null) Text("エラー: ${bgmState.lastError}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("標準MediaPlayerを使う（無音時切替）", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = useLegacy, onCheckedChange = {
                        useLegacy = it
                        AppPreferences.setUseLegacyMediaPlayer(context, it)
                        onStopPlayback()
                    })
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
                        else -> Text("「BGM」タブの試聴、または「場面」のテスト再生で上の数値をご確認ください。", style = MaterialTheme.typography.bodySmall)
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
                    Text("画面取得（第1段階）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(captureState.status.label, style = MaterialTheme.typography.labelLarge)
                }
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
    var copied by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("端末・動作診断情報", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                StatusRow("バージョン", diagnostics.versionName)
                StatusRow("機種名", "${diagnostics.manufacturer} ${diagnostics.model}")
                StatusRow("Android OS", "${diagnostics.androidVersion} (API ${diagnostics.apiLevel})")
                StatusRow("BGM状態", "${bgmState.status.label} (${bgmState.playerStateText})")
                StatusRow("再生位置", "${bgmState.positionMs / 1000}s / ${bgmState.durationMs / 1000}s")
                StatusRow("端末メディア音量", bgmState.deviceVolumeText)
                StatusRow("音声モード", settings.audioFocusMode.label)
                StatusRow("画面取得", captureState.status.label)
            }
        }
        Button(onClick = {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("診断情報", diagnostics.toCopyableReport(captureState, bgmState, settings) + "\n内部=${bgmState.playerStateText} playing=${bgmState.isActuallyPlaying} pos=${bgmState.positionMs}/${bgmState.durationMs} vol=${bgmState.deviceVolumeText} size=${bgmState.fileSizeBytes} engine=${bgmState.engineName}"))
            copied = true
        }, modifier = Modifier.fillMaxWidth()) { Text("診断情報をコピーする") }
        if (copied) Text("コピーしました！", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
