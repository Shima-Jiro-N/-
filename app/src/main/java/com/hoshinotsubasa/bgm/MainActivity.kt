package com.hoshinotsubasa.bgm

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.hoshinotsubasa.bgm.capture.ScreenCaptureService
import com.hoshinotsubasa.bgm.data.AppPreferences
import com.hoshinotsubasa.bgm.ui.AppRootScreen
import com.hoshinotsubasa.bgm.ui.theme.HoshinoBgmTheme
import com.hoshinotsubasa.bgm.util.GameLauncher

class MainActivity : ComponentActivity() {

    private var autoLaunchGame by mutableStateOf(true)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            launchScreenCapturePrompt()
        }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ScreenCaptureService.start(this, result.resultCode, data)
                if (autoLaunchGame) {
                    GameLauncher.launchGame(this)
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        autoLaunchGame = AppPreferences.isAutoLaunchGameEnabled(this)

        setContent {
            HoshinoBgmTheme {
                AppRootScreen(
                    autoLaunchGame = autoLaunchGame,
                    onToggleAutoLaunchGame = { enabled ->
                        autoLaunchGame = enabled
                        AppPreferences.setAutoLaunchGameEnabled(this, enabled)
                    },
                    onStartCapture = { requestStartCapture() },
                    onStopCapture = { ScreenCaptureService.stop(this) },
                    onLaunchGame = { GameLauncher.launchGame(this) }
                )
            }
        }
    }

    private fun requestStartCapture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        launchScreenCapturePrompt()
    }

    private fun launchScreenCapturePrompt() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
    }
}
