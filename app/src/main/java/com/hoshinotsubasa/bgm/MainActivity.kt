package com.hoshinotsubasa.bgm

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import com.hoshinotsubasa.bgm.audio.BgmPlaybackService
import com.hoshinotsubasa.bgm.capture.CaptureStateHolder
import com.hoshinotsubasa.bgm.capture.CaptureStatus
import com.hoshinotsubasa.bgm.capture.ScreenCaptureService
import com.hoshinotsubasa.bgm.data.*
import com.hoshinotsubasa.bgm.ui.AppRootScreen
import com.hoshinotsubasa.bgm.ui.theme.HoshinoBgmTheme
import com.hoshinotsubasa.bgm.util.GameLauncher

class MainActivity : ComponentActivity() {
    private var autoLaunchGame by mutableStateOf(true)
    private var importStatusMessage by mutableStateOf<String?>(null)
    private var pendingAfterNotif: (() -> Unit)? = null

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        pendingAfterNotif?.invoke(); pendingAfterNotif = null
    }

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val data = res.data
        if (res.resultCode == Activity.RESULT_OK && data != null) {
            if (BgmSettingsStore.ensureLoaded(this).autoSwitchEnabled) BgmPlaybackService.prepareAutoSwitch(this)
            ScreenCaptureService.start(this, res.resultCode, data)
            if (autoLaunchGame) GameLauncher.launchGame(this)
        }
    }

    private val pickAudioLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@registerForActivityResult
        val cur = BgmSettingsStore.ensureLoaded(this)
        val res = BgmRepository.importAudioFiles(this, uris, cur.tracks)
        if (res.importedTracks.isNotEmpty()) BgmSettingsStore.save(this, cur.copy(tracks = cur.tracks + res.importedTracks))
        importStatusMessage = buildString {
            append("${res.importedTracks.size} 曲を追加しました。")
            if (res.skippedCount > 0) append("（MP3/WAV以外は ${res.skippedCount} 件スキップ）")
            if (res.errorMessage != null) append(" エラー: ${res.errorMessage}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        autoLaunchGame = AppPreferences.isAutoLaunchGameEnabled(this)
        BgmSettingsStore.ensureLoaded(this)

        setContent {
            HoshinoBgmTheme {
                AppRootScreen(
                    autoLaunchGame = autoLaunchGame,
                    importStatusMessage = importStatusMessage,
                    onToggleAutoLaunchGame = { autoLaunchGame = it; AppPreferences.setAutoLaunchGameEnabled(this, it) },
                    onStartCapture = { withNotif { captureLauncher.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()) } },
                    onStopCapture = { ScreenCaptureService.stop(this) },
                    onLaunchGame = { GameLauncher.launchGame(this) },
                    onPickAudioFiles = { importStatusMessage = null; pickAudioLauncher.launch(arrayOf("audio/*")) },
                    onUpdateSettings = { next ->
                        BgmSettingsStore.save(this, next)
                        if (!next.autoSwitchEnabled) BgmPlaybackService.stopIfAuto(this)
                        else if (CaptureStateHolder.state.value.status == CaptureStatus.RUNNING) BgmPlaybackService.prepareAutoSwitch(this)
                        BgmPlaybackService.applySettingsIfActive(this)
                    },
                    onMoveTrack = { idx, delta ->
                        val cur = BgmSettingsStore.ensureLoaded(this)
                        val list = cur.tracks.toMutableList(); val dst = idx + delta
                        if (idx in list.indices && dst in list.indices) {
                            val item = list.removeAt(idx); list.add(dst, item)
                            BgmSettingsStore.save(this, cur.copy(tracks = list))
                        }
                    },
                    onDeleteTrack = { tr ->
                        val cur = BgmSettingsStore.ensureLoaded(this)
                        val nextScenes = cur.scenes.mapValues { (_, c) -> c.copy(trackIds = c.trackIds.filterNot { it == tr.id }) }
                        BgmSettingsStore.save(this, cur.copy(tracks = cur.tracks.filterNot { it.id == tr.id }, scenes = nextScenes))
                        BgmRepository.deleteTrackFile(this, tr)
                    },
                    onPreviewTrack = { tr -> withNotif { BgmPlaybackService.playPreview(this, tr.id) } },
                    onTestPlayScene = { sc -> withNotif { BgmPlaybackService.playScene(this, sc) } },
                    onPausePlayback = { BgmPlaybackService.pause(this) },
                    onResumePlayback = { BgmPlaybackService.resume(this) },
                    onStopPlayback = { BgmPlaybackService.stop(this) }
                )
            }
        }
    }

    private fun withNotif(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingAfterNotif = action
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        action()
    }
}
// === END_OF_FILE ===
