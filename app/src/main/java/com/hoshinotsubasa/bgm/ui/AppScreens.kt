package com.hoshinotsubasa.bgm.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hoshinotsubasa.bgm.capture.CaptureStateHolder
import com.hoshinotsubasa.bgm.capture.CaptureStatus
import com.hoshinotsubasa.bgm.capture.CaptureUiState
import com.hoshinotsubasa.bgm.diagnostics.DeviceDiagnostics
import com.hoshinotsubasa.bgm.diagnostics.DeviceInfoCollector

@Composable
fun AppRootScreen(
    autoLaunchGame: Boolean,
    onToggleAutoLaunchGame: (Boolean) -> Unit,
    onStartCapture: () -> Unit,
    onStopCapture: () -> Unit,
    onLaunchGame: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val diagnostics = remember { DeviceInfoCollector.collect(context) }
    val captureState by CaptureStateHolder.state.collectAsState()

    Scaffold(
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .padding(top = 24.dp)
                ) {
                    Text(
                        text = "星の翼 BGM自動切替",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "第1段階：画面取得（MediaProjection）検証版",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("♪", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("ホーム") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("⚙", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("診断") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                0 -> HomeScreen(
                    captureState = captureState,
                    autoLaunchGame = autoLaunchGame,
                    onToggleAutoLaunchGame = onToggleAutoLaunchGame,
                    onStartCapture = onStartCapture,
                    onStopCapture = onStopCapture,
                    onLaunchGame = onLaunchGame
                )
                else -> DiagnosticsScreen(
                    diagnostics = diagnostics,
                    captureState = captureState
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    captureState: CaptureUiState,
    autoLaunchGame: Boolean,
    onToggleAutoLaunchGame: (Boolean) -> Unit,
    onStartCapture: () -> Unit,
    onStopCapture: () -> Unit,
    onLaunchGame: () -> Unit
) {
    val isRunning = captureState.status == CaptureStatus.RUNNING
    val previewBitmap = captureState.landscapeBitmap ?: captureState.latestBitmap

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "画面取得テスト",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = captureState.status.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = captureState.statusMessage,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (captureState.lastError != null) {
                    Text(
                        text = "詳細: ${captureState.lastError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Button(
                    onClick = { if (isRunning) onStopCapture() else onStartCapture() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isRunning) "画面取得を停止" else "画面取得を開始")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "開始時に自動で星の翼を開く",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "オンにすると許可直後に星の翼を起動します",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = autoLaunchGame,
                        onCheckedChange = onToggleAutoLaunchGame
                    )
                }
                OutlinedButton(
                    onClick = onLaunchGame,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("星の翼を開く")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "取得画像の確認（横画面を優先表示）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                HorizontalDivider()
                StatusRow(label = "総取得回数", value = "${captureState.totalFrames} 回")
                StatusRow(
                    label = "横画面取得",
                    value = "${captureState.landscapeFrames} 回（映像あり: ${captureState.landscapeNonBlackFrames} 回）"
                )
                StatusRow(
                    label = "横画面の明るさ",
                    value = "${"%.1f".format(captureState.landscapeAvgLuma)} / 255"
                )
                Spacer(modifier = Modifier.height(4.dp))
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = "取得プレビュー",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp)
                            .background(Color.Black)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "まだ画像は取得されていません",
                            style = MaterialTheme.typography.bodySmall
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
    captureState: CaptureUiState
) {
    val context = LocalContext.current
    var copiedNotice by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "端末・画面取得診断情報",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                HorizontalDivider()
                StatusRow(label = "バージョン", value = diagnostics.versionName)
                StatusRow(label = "機種名", value = "${diagnostics.manufacturer} ${diagnostics.model}")
                StatusRow(label = "Android OS", value = "${diagnostics.androidVersion} (API ${diagnostics.apiLevel})")
                StatusRow(label = "画面取得状態", value = captureState.status.label)
                StatusRow(label = "取得サイズ", value = "${captureState.latestCaptureWidth} × ${captureState.latestCaptureHeight}")
                StatusRow(label = "横画面の映像あり", value = "${captureState.landscapeNonBlackFrames} 回")
            }
        }

        Button(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText("診断情報", diagnostics.toCopyableReport(captureState))
                )
                copiedNotice = true
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("診断情報をコピーする")
        }

        if (copiedNotice) {
            Text(
                text = "コピーしました！結果をチャットに貼り付けて共有できます。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}
