package com.hoshinotsubasa.bgm.audio

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import com.hoshinotsubasa.bgm.MainActivity
import com.hoshinotsubasa.bgm.data.*
import java.io.File

class BgmPlaybackService : Service() {
    companion object {
        private const val CHANNEL_ID = "bgm_playback_channel"
        private const val NOTIFICATION_ID = 1002
        private const val ACTION_PLAY_PREVIEW = "com.hoshinotsubasa.bgm.audio.PLAY_PREVIEW"
        private const val ACTION_PLAY_SCENE = "com.hoshinotsubasa.bgm.audio.PLAY_SCENE"
        private const val ACTION_PAUSE = "com.hoshinotsubasa.bgm.audio.PAUSE"
        private const val ACTION_RESUME = "com.hoshinotsubasa.bgm.audio.RESUME"
        private const val ACTION_STOP = "com.hoshinotsubasa.bgm.audio.STOP"
        private const val ACTION_APPLY_SETTINGS = "com.hoshinotsubasa.bgm.audio.APPLY_SETTINGS"
        private const val EXTRA_TRACK_ID = "extra_track_id"
        private const val EXTRA_SCENE_NAME = "extra_scene_name"

        fun playPreview(context: Context, trackId: String) = startWith(context, ACTION_PLAY_PREVIEW) { putExtra(EXTRA_TRACK_ID, trackId) }
        fun playScene(context: Context, scene: GameScene) = startWith(context, ACTION_PLAY_SCENE) { putExtra(EXTRA_SCENE_NAME, scene.name) }
        fun pause(context: Context) = startWith(context, ACTION_PAUSE)
        fun resume(context: Context) = startWith(context, ACTION_RESUME)
        fun stop(context: Context) { context.stopService(Intent(context, BgmPlaybackService::class.java)) }
        fun applySettingsIfActive(context: Context) {
            val st = BgmStateHolder.state.value.status
            if (st == BgmPlaybackStatus.PLAYING || st == BgmPlaybackStatus.PAUSED) startWith(context, ACTION_APPLY_SETTINGS)
        }
        private fun startWith(context: Context, action: String, extras: Intent.() -> Unit = {}) {
            ContextCompat.startForegroundService(context, Intent(context, BgmPlaybackService::class.java).apply { this.action = action; extras() })
        }
    }

    private var player: ExoPlayer? = null
    private var currentTrackPath: String? = null
    private var currentScene: GameScene? = null
    private var currentSceneVolume = 1.0f
    private val seqIdx = mutableMapOf<GameScene, Int>()
    private val fixedRnd = mutableMapOf<GameScene, String>()

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, lastError = null) }
                currentTrackPath = null; stopFgAndSelf()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "${error.errorCodeName}: ${error.message ?: "再生失敗"}") }
            currentTrackPath = null; stopFgAndSelf()
        }
    }

    override fun onCreate() { super.onCreate(); createChannel(); BgmSettingsStore.ensureLoaded(applicationContext) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) { resetState(); stopFgAndSelf(); return START_NOT_STICKY }
        startAsFg("BGM準備中")
        val settings = BgmSettingsStore.ensureLoaded(applicationContext)
        when (action) {
            ACTION_PLAY_PREVIEW -> {
                val track = settings.tracks.firstOrNull { it.id == intent.getStringExtra(EXTRA_TRACK_ID) }
                if (track == null) { resetState(); stopFgAndSelf() } else playTrack(track, true, 1.0f, settings, null, true)
            }
            ACTION_PLAY_SCENE -> {
                val scene = GameScene.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_SCENE_NAME) }
                if (scene == null) { resetState(); stopFgAndSelf() } else handleScene(scene, settings)
            }
            ACTION_PAUSE -> player?.takeIf { it.isPlaying }?.let { it.pause(); BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.PAUSED) }; refreshNotif() } ?: if (player == null) stopFgAndSelf() else Unit
            ACTION_RESUME -> player?.let { applyAudio(it, settings); it.play(); BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.PLAYING) }; refreshNotif() } ?: stopFgAndSelf()
            ACTION_APPLY_SETTINGS -> player?.let { applyAudio(it, settings); refreshNotif() } ?: stopFgAndSelf()
            else -> stopFgAndSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { releasePlayer(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleScene(scene: GameScene, settings: BgmAppSettings) {
        val prev = currentScene; if (prev != null && prev != scene) fixedRnd.remove(prev)
        currentScene = scene
        val cfg = settings.effectiveConfigFor(scene)
        if (cfg.behavior == SceneBehavior.KEEP) { if (player == null) stopFgAndSelf() else refreshNotif(); return }
        if (cfg.behavior == SceneBehavior.STOP) { resetState(); stopFgAndSelf(); return }
        val tracks = cfg.trackIds.mapNotNull { id -> settings.tracks.firstOrNull { it.id == id && File(it.filePath).exists() } }
        if (tracks.isEmpty()) { resetState(); stopFgAndSelf(); return }
        val loop = cfg.repeatMode == RepeatMode.LOOP
        val p = player; val active = currentTrackPath
        val sameIdx = if (active != null) tracks.indexOfFirst { it.filePath == active } else -1
        if (loop && p != null && sameIdx >= 0 && (p.isPlaying || BgmStateHolder.state.value.status == BgmPlaybackStatus.PAUSED)) {
            currentSceneVolume = cfg.volume; seqIdx[scene] = sameIdx + 1
            if (cfg.playbackMode == PlaybackMode.RANDOM_FIXED) fixedRnd[scene] = tracks[sameIdx].id
            p.repeatMode = Player.REPEAT_MODE_ONE; applyAudio(p, settings)
            val tr = tracks[sameIdx]
            BgmStateHolder.update { it.copy(currentTrackId = tr.id, currentTrackTitle = tr.title, currentScene = scene, isPreview = false, isLooping = true, lastError = null) }
            refreshNotif(); return
        }
        val chosen = when (cfg.playbackMode) {
            PlaybackMode.SEQUENTIAL -> { val i = (seqIdx[scene] ?: 0) % tracks.size; seqIdx[scene] = i + 1; tracks[i] }
            PlaybackMode.RANDOM -> tracks.random()
            PlaybackMode.RANDOM_FIXED -> tracks.firstOrNull { it.id == fixedRnd[scene] } ?: tracks.random().also { fixedRnd[scene] = it.id }
        }
        playTrack(chosen, loop, cfg.volume, settings, scene, false)
    }

    private fun playTrack(track: BgmTrack, loop: Boolean, sceneVol: Float, settings: BgmAppSettings, scene: GameScene?, preview: Boolean) {
        val file = File(track.filePath)
        if (!file.exists()) { BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "ファイルなし: ${track.fileName}") }; stopFgAndSelf(); return }
        val p = player ?: ExoPlayer.Builder(applicationContext).build().also { it.addListener(listener); player = it }
        currentTrackPath = track.filePath; currentSceneVolume = sceneVol
        applyAudio(p, settings)
        p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file))); p.prepare(); p.play()
        BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PLAYING, currentTrackId = track.id, currentTrackTitle = track.title, currentScene = scene, isPreview = preview, isLooping = loop, lastError = null) }
        refreshNotif()
    }

    private fun applyAudio(p: ExoPlayer, settings: BgmAppSettings) {
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        p.setAudioAttributes(attrs, settings.audioFocusMode == AudioFocusMode.STANDARD)
        val vol = (settings.masterVolume * currentSceneVolume).coerceIn(0f, 1f)
        p.volume = vol
        BgmStateHolder.update { it.copy(effectiveVolume = vol, audioFocusMode = settings.audioFocusMode) }
    }

    private fun resetState() {
        releasePlayer(); currentTrackPath = null; currentScene = null
        BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, currentTrackId = null, currentTrackTitle = "なし", currentScene = null, isPreview = false) }
    }

    private fun releasePlayer() {
        player?.let { try { it.removeListener(listener); it.stop(); it.release() } catch (_: Exception) {} }
        player = null
    }

    private fun stopFgAndSelf() { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
    private fun startAsFg(text: String) {
        val t = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotif(text), t)
    }
    private fun refreshNotif() {
        val st = BgmStateHolder.state.value
        val pre = when { st.status == BgmPlaybackStatus.PAUSED -> "一時停止"; st.isPreview -> "試聴中"; st.currentScene != null -> st.currentScene.displayName; else -> "再生中" }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotif("$pre: ${st.currentTrackTitle}"))
    }
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "BGM再生", NotificationManager.IMPORTANCE_LOW))
    }
    private fun buildNotif(text: String): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val paused = BgmStateHolder.state.value.status == BgmPlaybackStatus.PAUSED
        val togPi = PendingIntent.getService(this, 1, Intent(this, BgmPlaybackService::class.java).apply { action = if (paused) ACTION_RESUME else ACTION_PAUSE }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopPi = PendingIntent.getService(this, 2, Intent(this, BgmPlaybackService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID).setContentTitle("星の翼 BGM再生").setContentText(text).setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(openPi).setOngoing(true).addAction(0, if (paused) "再開" else "一時停止", togPi).addAction(0, "停止", stopPi).build()
    }
}
