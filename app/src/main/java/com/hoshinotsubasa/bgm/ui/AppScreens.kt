package com.hoshinotsubasa.bgm.ui

import android.content.*
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoshinotsubasa.bgm.audio.*
import com.hoshinotsubasa.bgm.capture.*
import com.hoshinotsubasa.bgm.data.*
import com.hoshinotsubasa.bgm.diagnostics.*
import com.hoshinotsubasa.bgm.recognition.RecognitionStateHolder
import com.hoshinotsubasa.bgm.ui.theme.HoshinoColors

private enum class NavTab(val label: String) {
    HOME("ホーム"),
    RECOG("認識"),
    BGM("BGM"),
    SCENES("場面"),
    DIAG("診断")
}

@Composable
fun AppRootScreen(
    autoLaunchGame: Boolean, importStatusMessage: String?, onToggleAutoLaunchGame: (Boolean) -> Unit,
    onStartCapture: () -> Unit, onStopCapture: () -> Unit, onLaunchGame: () -> Unit, onPickAudioFiles: () -> Unit,
    onUpdateSettings: (BgmAppSettings) -> Unit, onMoveTrack: (Int, Int) -> Unit, onDeleteTrack: (BgmTrack) -> Unit,
    onPreviewTrack: (BgmTrack) -> Unit, onTestPlayScene: (GameScene) -> Unit,
    onPausePlayback: () -> Unit, onResumePlayback: () -> Unit, onStopPlayback: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val diagnostics = remember { DeviceInfoCollector.collect(context) }
    val captureState by CaptureStateHolder.state.collectAsState()
    val bgmState by BgmStateHolder.state.collectAsState()
    val settings by BgmSettingsStore.settings.collectAsState()
    val recogSnapshot by RecognitionStateHolder.state.collectAsState()

    Scaffold(
        containerColor = HoshinoColors.BgDeep,
        topBar = { AppTopBar(captureState.status) },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth().background(HoshinoColors.BgNav)) {
                HorizontalDivider(color = HoshinoColors.CardBorder, thickness = 1.dp)
                NavigationBar(
                    containerColor = HoshinoColors.BgNav,
                    tonalElevation = 0.dp
                ) {
                    NavTab.entries.forEachIndexed { idx, item ->
                        val selected = tab == idx
                        NavigationBarItem(
                            selected = selected,
                            onClick = { tab = idx },
                            icon = { NavTabIcon(item, selected) },
                            label = {
                                Text(
                                    item.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = HoshinoColors.Gold,
                                selectedTextColor = HoshinoColors.Gold,
                                indicatorColor = HoshinoColors.GoldSoft,
                                unselectedIconColor = HoshinoColors.TextMuted,
                                unselectedTextColor = HoshinoColors.TextMuted
                            )
                        )
                    }
                }
            }
        }
    ) { pad ->
        Box(modifier = Modifier.fillMaxSize().padding(pad)) {
            StarryBackground()
            when (tab) {
                0 -> HomeScreen(
                    captureState, bgmState, settings, recogSnapshot.stabilizedScene.label,
                    autoLaunchGame, onToggleAutoLaunchGame, onUpdateSettings,
                    onStartCapture, onStopCapture, onLaunchGame,
                    onPausePlayback, onResumePlayback, onStopPlayback
                )
                1 -> DebugRecognitionScreen(recogSnapshot, captureState)
                2 -> BgmManageScreen(settings, bgmState, importStatusMessage, onPickAudioFiles, onMoveTrack, onDeleteTrack, onPreviewTrack, onStopPlayback)
                3 -> SceneSettingsScreen(settings, onUpdateSettings, onTestPlayScene, onStopPlayback)
                else -> DiagnosticsScreen(diagnostics, captureState, bgmState, settings, onStopPlayback)
            }
        }
    }
}

@Composable
private fun AppTopBar(status: CaptureStatus) {
    val isRunning = status == CaptureStatus.RUNNING
    val isError = status == CaptureStatus.ERROR || status == CaptureStatus.STOPPED_BY_SYSTEM
    val badgeBg = when {
        isRunning -> HoshinoColors.CyanSoft
        isError -> HoshinoColors.StopRedSoft
        else -> HoshinoColors.OkGreenSoft
    }
    val dotColor = when {
        isRunning -> HoshinoColors.Cyan
        isError -> HoshinoColors.StopRed
        else -> HoshinoColors.OkGreen
    }
    val badgeLabel = when (status) {
        CaptureStatus.RUNNING -> "認識中"
        CaptureStatus.STOPPED -> "待機中"
        CaptureStatus.STOPPED_BY_SYSTEM -> "停止"
        CaptureStatus.ERROR -> "エラー"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HoshinoColors.BgNav)
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WingCrestIcon()
                Text(
                    "星の翼 BGM自動切替",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = HoshinoColors.TextPrimary
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .border(1.dp, dotColor.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                Text(badgeLabel, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = dotColor)
            }
        }
        HorizontalDivider(color = HoshinoColors.CardBorder, thickness = 1.dp)
    }
}

@Composable
private fun HomeScreen(
    captureState: CaptureUiState, bgmState: BgmUiState, settings: BgmAppSettings, recognizedLabel: String,
    autoLaunchGame: Boolean, onToggleAutoLaunchGame: (Boolean) -> Unit, onUpdateSettings: (BgmAppSettings) -> Unit,
    onStartCapture: () -> Unit, onStopCapture: () -> Unit, onLaunchGame: () -> Unit,
    onPausePlayback: () -> Unit, onResumePlayback: () -> Unit, onStopPlayback: () -> Unit
) {
    val context = LocalContext.current
    val winInfo = LocalWindowInfo.current
    var batOk by remember { mutableStateOf(isBatOk(context)) }
    LaunchedEffect(winInfo.isWindowFocused) { if (winInfo.isWindowFocused) batOk = isBatOk(context) }
    var showPreview by remember { mutableStateOf(false) }

    val capRun = captureState.status == CaptureStatus.RUNNING
    val preview = captureState.landscapeBitmap ?: captureState.latestBitmap
    val sceneText = if (capRun) "現在の場面：$recognizedLabel" else "現在の場面：待機中（未取得）"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!batOk) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF2B141A)),
                border = BorderStroke(1.dp, HoshinoColors.StopRed.copy(alpha = 0.6f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("【重要】バッテリーを「制限なし」に設定してください", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                    Text("初期設定では約3〜5分でOSにより終了されます。アプリ設定→「バッテリー」→「制限なし」に変更してください。", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { openBatSettings(context) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.StopRed, contentColor = Color.White)
                        ) { Text("バッテリー設定を開く", fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = { batOk = isBatOk(context) },
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
                        ) { Text("再確認", color = HoshinoColors.TextPrimary) }
                    }
                }
            }
        }

        // メインの認識＆自動切替カード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(50))
                        .background(if (capRun) HoshinoColors.Cyan else HoshinoColors.CardBgElevated)
                        .border(1.dp, if (capRun) HoshinoColors.Cyan else HoshinoColors.CardBorder, RoundedCornerShape(50))
                        .padding(vertical = 10.dp, horizontal = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        sceneText,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (capRun) Color(0xFF07131D) else HoshinoColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("BGM自動切替", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                        Text(
                            if (settings.autoSwitchEnabled) "ON：場面に合わせて自動で切り替わります" else "OFF：自動切替しません",
                            style = MaterialTheme.typography.bodySmall,
                            color = HoshinoColors.TextMuted
                        )
                    }
                    Switch(
                        checked = settings.autoSwitchEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(autoSwitchEnabled = it)) },
                        colors = starwardSwitchColors()
                    )
                }

                if (capRun) {
                    OutlinedButton(
                        onClick = onStopCapture,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.5.dp, HoshinoColors.StopRed),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HoshinoColors.StopRedSoft,
                            contentColor = HoshinoColors.StopRed
                        )
                    ) {
                        Text("画面認識・自動切替を停止", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                } else {
                    Button(
                        onClick = onStartCapture,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HoshinoColors.Gold,
                            contentColor = Color(0xFF101520)
                        )
                    ) {
                        Text("画面認識・自動切替を開始", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }

        // ミニプレイヤー風 BGM 再生状態カード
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
                    Text(
                        "BGM再生状態 (${bgmState.engineName})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = HoshinoColors.TextMuted
                    )
                    val stColor = when (bgmState.status) {
                        BgmPlaybackStatus.PLAYING -> HoshinoColors.Cyan
                        BgmPlaybackStatus.PAUSED -> HoshinoColors.Gold
                        BgmPlaybackStatus.ERROR -> HoshinoColors.StopRed
                        BgmPlaybackStatus.STOPPED -> HoshinoColors.TextMuted
                    }
                    Text(bgmState.status.label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = stColor)
                }

                Text(
                    bgmState.currentTrackTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = HoshinoColors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                val posStr = formatSec(bgmState.positionMs)
                val durStr = if (bgmState.durationMs > 0L) formatSec(bgmState.durationMs) else "--:--"
                val progress = if (bgmState.durationMs > 0L) {
                    (bgmState.positionMs.toFloat() / bgmState.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "現在 $posStr / $durStr  ・  端末音量 ${bgmState.deviceVolumeText}",
                            fontSize = 12.sp,
                            color = HoshinoColors.TextMuted
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(HoshinoColors.CardBgElevated)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(progress)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(50))
                                    .background(HoshinoColors.Cyan)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val canToggle = bgmState.status == BgmPlaybackStatus.PLAYING || bgmState.status == BgmPlaybackStatus.PAUSED
                        val isPaused = bgmState.status == BgmPlaybackStatus.PAUSED
                        CircleControlButton(
                            enabled = canToggle,
                            onClick = { if (isPaused) onResumePlayback() else onPausePlayback() }
                        ) {
                            PlayerGlyph(isPlay = isPaused, isStop = false, enabled = canToggle)
                        }
                        CircleControlButton(
                            enabled = canToggle,
                            onClick = onStopPlayback
                        ) {
                            PlayerGlyph(isPlay = false, isStop = true, enabled = canToggle)
                        }
                    }
                }

                if (bgmState.lastError != null) {
                    Text("エラー: ${bgmState.lastError}", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.StopRed)
                }
            }
        }

        // ゲーム起動カード
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("開始時に自動で星の翼を開く", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                        Text("画面取得を開始すると自動で起動します", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
                    }
                    Switch(
                        checked = autoLaunchGame,
                        onCheckedChange = onToggleAutoLaunchGame,
                        colors = starwardSwitchColors()
                    )
                }

                OutlinedButton(
                    onClick = onLaunchGame,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, HoshinoColors.CardBorder),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HoshinoColors.CardBgElevated,
                        contentColor = HoshinoColors.TextPrimary
                    )
                ) {
                    Text("星の翼を開く", fontWeight = FontWeight.SemiBold)
                }

                if (batOk) {
                    Text("● バッテリー制限：なし（正常稼働可能）", fontSize = 12.sp, color = HoshinoColors.OkGreen)
                }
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
                        Text("取得画面プレビュー", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = HoshinoColors.TextMuted)
                        Text(if (showPreview) "閉じる ▲" else "表示 ▼", fontSize = 12.sp, color = HoshinoColors.Cyan)
                    }
                    if (showPreview) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = "プレビュー",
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
    }
}

@Composable
private fun DiagnosticsScreen(
    diagnostics: DeviceDiagnostics,
    captureState: CaptureUiState,
    bgmState: BgmUiState,
    settings: BgmAppSettings,
    onStopPlayback: () -> Unit
) {
    val context = LocalContext.current
    var rk by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    var useLegacy by remember { mutableStateOf(AppPreferences.isUseLegacyMediaPlayer(context)) }
    val exitReasons = remember(rk) { DiagLogger.getExitReasonsSummary(context) }
    val lastEx = remember(rk) { DiagLogger.readLastException(context) }
    val events = remember(rk) { DiagLogger.readRecentEvents(context, 60) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
            border = BorderStroke(1.dp, HoshinoColors.CardBorder)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("詳細設定", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.TextPrimary)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("標準MediaPlayerを使う", style = MaterialTheme.typography.bodyMedium, color = HoshinoColors.TextPrimary)
                        Text("通常はOFF（Media3）推奨。再生不具合時のみONにしてください", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
                    }
                    Switch(
                        checked = useLegacy,
                        onCheckedChange = {
                            useLegacy = it
                            AppPreferences.setUseLegacyMediaPlayer(context, it)
                            onStopPlayback()
                        },
                        colors = starwardSwitchColors()
                    )
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { rk++ },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.Cyan, contentColor = Color(0xFF07131D))
            ) { Text("ログ更新", fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = { DiagLogger.clearLogs(context); rk++ },
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, HoshinoColors.CardBorder)
            ) { Text("消去", color = HoshinoColors.TextPrimary) }
        }

        Button(
            onClick = {
                val full = buildString {
                    appendLine(diagnostics.toCopyableReport(captureState, bgmState, settings))
                    appendLine("自動切替=${settings.autoSwitchEnabled} バッテリー制限なし=${isBatOk(context)}")
                    appendLine("--- OS終了理由 ---"); appendLine(exitReasons)
                    appendLine("--- 例外記録 ---"); appendLine(lastEx)
                    appendLine("--- 直近イベント ---"); appendLine(events)
                }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("診断ログ", full))
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = HoshinoColors.Gold, contentColor = Color(0xFF101520))
        ) { Text("診断情報＋ログをすべてコピー", fontWeight = FontWeight.Bold) }

        if (copied) Text("コピーしました！", style = MaterialTheme.typography.bodySmall, color = HoshinoColors.Cyan)

        DiagSectionCard("OS終了理由", exitReasons)
        DiagSectionCard("例外記録", lastEx)
        DiagSectionCard("イベントログ", events)
    }
}

@Composable
private fun DiagSectionCard(title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = HoshinoColors.CardBg),
        border = BorderStroke(1.dp, HoshinoColors.CardBorder)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = HoshinoColors.Cyan)
            Text(body, style = MaterialTheme.typography.bodySmall, color = HoshinoColors.TextMuted)
        }
    }
}

@Composable
private fun CircleControlButton(enabled: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (enabled) HoshinoColors.CardBgElevated else HoshinoColors.BgDeep)
            .border(1.dp, if (enabled) HoshinoColors.CardBorder else HoshinoColors.CardBorder.copy(alpha = 0.5f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun PlayerGlyph(isPlay: Boolean, isStop: Boolean, enabled: Boolean) {
    val color = if (enabled) HoshinoColors.TextPrimary else HoshinoColors.TextMuted.copy(alpha = 0.4f)
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width; val h = size.height
        if (isStop) {
            drawRoundRect(color = color, topLeft = Offset(w * 0.22f, h * 0.22f), size = Size(w * 0.56f, h * 0.56f), cornerRadius = CornerRadius(2.dp.toPx()))
        } else if (isPlay) {
            val p = Path().apply {
                moveTo(w * 0.28f, h * 0.18f)
                lineTo(w * 0.82f, h * 0.50f)
                lineTo(w * 0.28f, h * 0.82f)
                close()
            }
            drawPath(p, color = color)
        } else {
            drawRoundRect(color = color, topLeft = Offset(w * 0.24f, h * 0.20f), size = Size(w * 0.18f, h * 0.60f), cornerRadius = CornerRadius(1.5.dp.toPx()))
            drawRoundRect(color = color, topLeft = Offset(w * 0.58f, h * 0.20f), size = Size(w * 0.18f, h * 0.60f), cornerRadius = CornerRadius(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun WingCrestIcon() {
    Canvas(modifier = Modifier.size(22.dp)) {
        val w = size.width; val h = size.height
        val leftWing = Path().apply {
            moveTo(w * 0.46f, h * 0.48f)
            lineTo(w * 0.08f, h * 0.18f)
            lineTo(w * 0.22f, h * 0.56f)
            lineTo(w * 0.44f, h * 0.68f)
            close()
        }
        val rightWing = Path().apply {
            moveTo(w * 0.54f, h * 0.48f)
            lineTo(w * 0.92f, h * 0.18f)
            lineTo(w * 0.78f, h * 0.56f)
            lineTo(w * 0.56f, h * 0.68f)
            close()
        }
        val core = Path().apply {
            moveTo(w * 0.50f, h * 0.16f)
            lineTo(w * 0.60f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.86f)
            lineTo(w * 0.40f, h * 0.50f)
            close()
        }
        drawPath(leftWing, color = HoshinoColors.Cyan)
        drawPath(rightWing, color = HoshinoColors.Cyan)
        drawPath(core, color = HoshinoColors.Gold)
    }
}

@Composable
private fun NavTabIcon(tab: NavTab, selected: Boolean) {
    val color = if (selected) HoshinoColors.Gold else HoshinoColors.TextMuted
    Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width; val h = size.height
        val st = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (tab) {
            NavTab.HOME -> {
                val p = Path().apply {
                    moveTo(w * 0.12f, h * 0.48f)
                    lineTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.88f, h * 0.48f)
                    lineTo(w * 0.80f, h * 0.48f)
                    lineTo(w * 0.80f, h * 0.86f)
                    lineTo(w * 0.20f, h * 0.86f)
                    lineTo(w * 0.20f, h * 0.48f)
                    close()
                }
                if (selected) drawPath(p, color = color) else drawPath(p, color = color, style = st)
            }
            NavTab.RECOG -> {
                drawCircle(color = color, radius = w * 0.38f, style = st)
                drawCircle(color = color, radius = w * 0.16f, style = if (selected) androidx.compose.ui.graphics.drawscope.Fill else st)
            }
            NavTab.BGM -> {
                drawCircle(color = color, radius = w * 0.12f, center = Offset(w * 0.28f, h * 0.74f))
                drawCircle(color = color, radius = w * 0.12f, center = Offset(w * 0.72f, h * 0.68f))
                val p = Path().apply {
                    moveTo(w * 0.38f, h * 0.72f)
                    lineTo(w * 0.38f, h * 0.22f)
                    lineTo(w * 0.82f, h * 0.16f)
                    lineTo(w * 0.82f, h * 0.66f)
                }
                drawPath(p, color = color, style = st)
            }
            NavTab.SCENES -> {
                drawLine(color = color, start = Offset(w * 0.16f, h * 0.26f), end = Offset(w * 0.84f, h * 0.26f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color = color, start = Offset(w * 0.16f, h * 0.50f), end = Offset(w * 0.84f, h * 0.50f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawLine(color = color, start = Offset(w * 0.16f, h * 0.74f), end = Offset(w * 0.84f, h * 0.74f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            NavTab.DIAG -> {
                drawCircle(color = color, radius = w * 0.14f, style = st)
                drawCircle(color = color, radius = w * 0.32f, style = st)
                for (i in 0 until 4) {
                    val angle = Math.toRadians(i * 45.0)
                    val dx = (kotlin.math.cos(angle) * w * 0.42f).toFloat()
                    val dy = (kotlin.math.sin(angle) * h * 0.42f).toFloat()
                    drawLine(color = color, start = Offset(w * 0.5f - dx, h * 0.5f - dy), end = Offset(w * 0.5f + dx, h * 0.5f + dy), strokeWidth = 1.6.dp.toPx(), cap = StrokeCap.Round)
                }
                drawCircle(color = HoshinoColors.BgNav, radius = w * 0.24f)
                drawCircle(color = color, radius = w * 0.14f, style = st)
            }
        }
    }
}

@Composable
private fun StarryBackground() {
    val stars = remember {
        listOf(
            0.12f to 0.08f, 0.28f to 0.15f, 0.74f to 0.06f, 0.88f to 0.19f,
            0.07f to 0.34f, 0.55f to 0.27f, 0.91f to 0.42f, 0.19f to 0.58f,
            0.63f to 0.51f, 0.82f to 0.68f, 0.35f to 0.77f, 0.10f to 0.88f,
            0.70f to 0.90f, 0.46f to 0.11f, 0.93f to 0.84f, 0.48f to 0.64f
        )
    }
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(color = HoshinoColors.BgDeep)
        stars.forEachIndexed { i, (rx, ry) ->
            val r = if (i % 3 == 0) 1.6.dp.toPx() else 1.0.dp.toPx()
            val c = if (i % 4 == 0) HoshinoColors.Cyan.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.16f)
            drawCircle(color = c, radius = r, center = Offset(size.width * rx, size.height * ry))
        }
    }
}

@Composable
private fun starwardSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = HoshinoColors.Cyan,
    uncheckedThumbColor = HoshinoColors.TextMuted,
    uncheckedTrackColor = HoshinoColors.CardBgElevated,
    uncheckedBorderColor = HoshinoColors.CardBorder
)

private fun formatSec(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val m = total / 60L
    val s = total % 60L
    return "%02d:%02d".format(m, s)
}

private fun isBatOk(c: Context) = c.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(c.packageName) == true
private fun openBatSettings(c: Context) {
    val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = Uri.fromParts("package", c.packageName, null); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    try { c.startActivity(i) } catch (_: Exception) { try { c.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) } catch (_: Exception) {} }
}
// === END_OF_FILE ===
