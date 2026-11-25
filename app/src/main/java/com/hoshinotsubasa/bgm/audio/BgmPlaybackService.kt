package com.hoshinotsubasa.bgm.audio

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import com.hoshinotsubasa.bgm.MainActivity
import com.hoshinotsubasa.bgm.data.*
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private var exoPlayer: ExoPlayer? = null
    private var legacyPlayer: MediaPlayer? = null
    private var useLegacy = false
    private var currentTrackPath: String? = null
    private var currentScene: GameScene? = null
    private var currentSceneVolume = 1.0f
    private var tickCount = 0
    private val seqIdx = mutableMapOf<GameScene, Int>()
    private val fixedRnd = mutableMapOf<GameScene, String>()

    private val ticker = object : Runnable {
        override fun run() {
            publishLiveMetrics(logTick = (tickCount++ % 4 == 0))
            if (exoPlayer != null || legacyPlayer != null) mainHandler.postDelayed(this, 500L)
        }
    }

    private val exoListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            DiagLogger.logEvent(applicationContext, "BGM", "state=${exoStateName(playbackState)} pos=${exoPlayer?.currentPosition ?: -1}")
            publishLiveMetrics(false)
            if (playbackState == Player.STATE_ENDED) {
                BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, lastError = null) }
                currentTrackPath = null; stopFgAndSelf()
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            DiagLogger.logEvent(applicationContext, "BGM", "isPlaying=$isPlaying pos=${exoPlayer?.currentPosition ?: -1}")
            publishLiveMetrics(false)
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            DiagLogger.logEvent(applicationContext, "BGM", "playWhenReady=$playWhenReady reason=$reason")
            publishLiveMetrics(false)
        }
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            DiagLogger.logEvent(applicationContext, "BGM", "suppression=${suppressionName(playbackSuppressionReason)}")
            publishLiveMetrics(false)
        }
        override fun onPlayerError(error: PlaybackException) {
            DiagLogger.saveException(applicationContext, "EXO_ERROR", error)
            BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "${error.errorCodeName}: ${error.message ?: "再生失敗"}") }
            currentTrackPath = null; stopFgAndSelf()
        }
    }

    override fun onCreate() { super.onCreate(); createChannel(); BgmSettingsStore.ensureLoaded(applicationContext) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        DiagLogger.logEvent(applicationContext, "BGM", "cmd=$action")
        if (action == ACTION_STOP) { resetState(); stopFgAndSelf(); return START_NOT_STICKY }
        startAsFg("BGM準備中")
        val settings = BgmSettingsStore.ensureLoaded(applicationContext)
        useLegacy = AppPreferences.isUseLegacyMediaPlayer(applicationContext)
        when (action) {
            ACTION_PLAY_PREVIEW -> {
                val track = settings.tracks.firstOrNull { it.id == intent.getStringExtra(EXTRA_TRACK_ID) }
                if (track == null) { resetState(); stopFgAndSelf() } else playTrack(track, true, 1.0f, settings, null, true)
            }
            ACTION_PLAY_SCENE -> {
                val scene = GameScene.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_SCENE_NAME) }
                if (scene == null) { resetState(); stopFgAndSelf() } else handleScene(scene, settings)
            }
            ACTION_PAUSE -> {
                if (useLegacy) legacyPlayer?.takeIf { it.isPlaying }?.pause() else exoPlayer?.takeIf { it.isPlaying }?.pause()
                if (exoPlayer == null && legacyPlayer == null) stopFgAndSelf() else { BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PAUSED) }; publishLiveMetrics(false); refreshNotif() }
            }
            ACTION_RESUME -> {
                val active = if (useLegacy) legacyPlayer != null else exoPlayer != null
                if (!active) stopFgAndSelf() else { applyVolumeAndAttrs(settings); if (useLegacy) legacyPlayer?.start() else exoPlayer?.play(); BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PLAYING) }; publishLiveMetrics(false); refreshNotif() }
            }
            ACTION_APPLY_SETTINGS -> {
                if (exoPlayer == null && legacyPlayer == null) stopFgAndSelf() else { applyVolumeAndAttrs(settings); publishLiveMetrics(false); refreshNotif() }
            }
            else -> stopFgAndSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { DiagLogger.logEvent(applicationContext, "BGM", "onDestroy"); releasePlayers(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleScene(scene: GameScene, settings: BgmAppSettings) {
        val prev = currentScene; if (prev != null && prev != scene) fixedRnd.remove(prev)
        currentScene = scene
        val cfg = settings.effectiveConfigFor(scene)
        if (cfg.behavior == SceneBehavior.KEEP) { if (exoPlayer == null && legacyPlayer == null) stopFgAndSelf() else refreshNotif(); return }
        if (cfg.behavior == SceneBehavior.STOP) { resetState(); stopFgAndSelf(); return }
        val tracks = cfg.trackIds.mapNotNull { id -> settings.tracks.firstOrNull { it.id == id && File(it.filePath).exists() } }
        if (tracks.isEmpty()) { resetState(); stopFgAndSelf(); return }
        val loop = cfg.repeatMode == RepeatMode.LOOP
        val active = currentTrackPath
        val hasPlayer = if (useLegacy) legacyPlayer != null else exoPlayer != null
        val sameIdx = if (active != null) tracks.indexOfFirst { it.filePath == active } else -1
        if (loop && hasPlayer && sameIdx >= 0) {
            currentSceneVolume = cfg.volume; seqIdx[scene] = sameIdx + 1
            if (cfg.playbackMode == PlaybackMode.RANDOM_FIXED) fixedRnd[scene] = tracks[sameIdx].id
            if (useLegacy) legacyPlayer?.isLooping = true else exoPlayer?.repeatMode = Player.REPEAT_MODE_ONE
            applyVolumeAndAttrs(settings)
            val tr = tracks[sameIdx]
            BgmStateHolder.update { it.copy(currentTrackId = tr.id, currentTrackTitle = tr.title, currentScene = scene, isPreview = false, isLooping = true, lastError = null) }
            publishLiveMetrics(false); refreshNotif(); return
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
        if (!file.exists() || file.length() <= 0L) {
            BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "ファイル不正(size=${file.length()}): ${track.fileName}") }
            stopFgAndSelf(); return
        }
        currentTrackPath = track.filePath; currentSceneVolume = sceneVol
        val vol = (settings.masterVolume * sceneVol).coerceIn(0f, 1f)
        if (useLegacy) {
            releaseExo(); releaseLegacy()
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                mp.setDataSource(file.absolutePath); mp.isLooping = loop; mp.setVolume(vol, vol)
                mp.setOnPreparedListener { if (legacyPlayer === it) { it.start(); publishLiveMetrics(true) } }
                mp.setOnCompletionListener { if (legacyPlayer === it && !loop) { BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.STOPPED) }; currentTrackPath = null; stopFgAndSelf() } }
                mp.setOnErrorListener { m, w, e -> if (legacyPlayer === m) { BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.ERROR, lastError = "MediaPlayer($w,$e)") }; stopFgAndSelf() }; true }
                mp.prepareAsync(); legacyPlayer = mp
            } catch (e: Exception) {
                mp.release(); DiagLogger.saveException(applicationContext, "MP_ERROR", e)
                BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "${e.javaClass.simpleName}: ${e.message}") }
                stopFgAndSelf(); return
            }
        } else {
            releaseLegacy()
            val p = exoPlayer ?: ExoPlayer.Builder(applicationContext).build().also { it.setWakeMode(C.WAKE_MODE_LOCAL); it.addListener(exoListener); exoPlayer = it }
            applyVolumeAndAttrs(settings)
            p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file))); p.prepare(); p.play()
        }
        BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PLAYING, currentTrackId = track.id, currentTrackTitle = track.title, currentScene = scene, isPreview = preview, isLooping = loop, fileSizeBytes = file.length(), engineName = if (useLegacy) "MediaPlayer" else "Media3", lastError = null) }
        mainHandler.removeCallbacks(ticker); mainHandler.post(ticker); refreshNotif()
    }

    private fun applyVolumeAndAttrs(settings: BgmAppSettings) {
        val vol = (settings.masterVolume * currentSceneVolume).coerceIn(0f, 1f)
        if (useLegacy) legacyPlayer?.setVolume(vol, vol)
        else exoPlayer?.let { p ->
            val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
            p.setAudioAttributes(attrs, settings.audioFocusMode == AudioFocusMode.STANDARD)
            p.volume = vol
        }
        BgmStateHolder.update { it.copy(effectiveVolume = vol, audioFocusMode = settings.audioFocusMode) }
    }

    private fun publishLiveMetrics(logTick: Boolean) {
        val am = getSystemService(AudioManager::class.java)
        val volText = "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
        if (useLegacy) {
            val mp = legacyPlayer
            val playing = try { mp?.isPlaying == true } catch (_: Exception) { false }
            val pos = try { mp?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }
            val dur = try { mp?.duration?.toLong() ?: 0L } catch (_: Exception) { 0L }
            BgmStateHolder.update { it.copy(playerStateText = if (mp != null) "LEGACY" else "NONE", isActuallyPlaying = playing, positionMs = pos, durationMs = dur, deviceVolumeText = volText, engineName = "MediaPlayer", playWhenReady = playing, suppressionReasonText = "N/A") }
            if (logTick && mp != null) DiagLogger.logEvent(applicationContext, "BGM_TICK", "MP playing=$playing pos=${pos}ms")
        } else {
            val p = exoPlayer
            val st = if (p != null) exoStateName(p.playbackState) else "NONE"
            val sup = if (p != null) suppressionName(p.playbackSuppressionReason) else "NONE"
            val playing = p?.isPlaying == true
            val pos = p?.currentPosition ?: 0L
            val pwr = p?.playWhenReady == true
            BgmStateHolder.update { it.copy(playerStateText = st, isActuallyPlaying = playing, positionMs = pos, durationMs = (p?.duration ?: 0L).coerceAtLeast(0L), deviceVolumeText = volText, engineName = "Media3", playWhenReady = pwr, suppressionReasonText = sup) }
            if (logTick && p != null) DiagLogger.logEvent(applicationContext, "BGM_TICK", "$st play=$playing sup=$sup pos=${pos}ms")
        }
    }

    private fun exoStateName(s: Int): String = when (s) {
        Player.STATE_IDLE -> "IDLE"; Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"; Player.STATE_ENDED -> "ENDED"; else -> "S_$s"
    }
    private fun suppressionName(r: Int): String = when (r) {
        Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "NONE"
        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
        else -> "CODE_$r"
    }
    private fun resetState() {
        releasePlayers(); currentTrackPath = null; currentScene = null
        BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, currentTrackId = null, currentTrackTitle = "なし", currentScene = null, isPreview = false, isActuallyPlaying = false, playerStateText = "STOPPED", positionMs = 0L, durationMs = 0L) }
    }
    private fun releasePlayers() { mainHandler.removeCallbacks(ticker); releaseExo(); releaseLegacy() }
    private fun releaseExo() { exoPlayer?.let { try { it.removeListener(exoListener); it.stop(); it.release() } catch (_: Exception) {} }; exoPlayer = null }
    private fun releaseLegacy() { legacyPlayer?.let { try { if (it.isPlaying) it.stop(); it.release() } catch (_: Exception) {} }; legacyPlayer = null }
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
    private fun createChannel() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "BGM再生", NotificationManager.IMPORTANCE_LOW)) }
    private fun buildNotif(text: String): Notification {
        val openPi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val paused = BgmStateHolder.state.value.status == BgmPlaybackStatus.PAUSED
        val togPi = PendingIntent.getService(this, 1, Intent(this, BgmPlaybackService::class.java).apply { action = if (paused) ACTION_RESUME else ACTION_PAUSE }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stopPi = PendingIntent.getService(this, 2, Intent(this, BgmPlaybackService::class.java).apply { action = ACTION_STOP }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL_ID).setContentTitle("星の翼 BGM再生").setContentText(text).setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(openPi).setOngoing(true).addAction(0, if (paused) "再開" else "一時停止", togPi).addAction(0, "停止", stopPi).build()
    }
}
