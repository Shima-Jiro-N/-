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
        private const val CH = "bgm_playback_channel"
        private const val NID = 1002
        private const val A_PREV = "com.hoshinotsubasa.bgm.audio.PLAY_PREVIEW"
        private const val A_SCENE = "com.hoshinotsubasa.bgm.audio.PLAY_SCENE"
        private const val A_PREP_AUTO = "com.hoshinotsubasa.bgm.audio.PREPARE_AUTO"
        private const val A_AUTO_SCENE = "com.hoshinotsubasa.bgm.audio.AUTO_SCENE"
        private const val A_AUTO_SIL = "com.hoshinotsubasa.bgm.audio.AUTO_SILENCE"
        private const val A_STOP_AUTO = "com.hoshinotsubasa.bgm.audio.STOP_IF_AUTO"
        private const val A_PAUSE = "com.hoshinotsubasa.bgm.audio.PAUSE"
        private const val A_RESUME = "com.hoshinotsubasa.bgm.audio.RESUME"
        private const val A_STOP = "com.hoshinotsubasa.bgm.audio.STOP"
        private const val A_APPLY = "com.hoshinotsubasa.bgm.audio.APPLY_SETTINGS"
        private const val EX_TID = "extra_track_id"
        private const val EX_SCN = "extra_scene_name"
        @Volatile private var alive = false

        fun playPreview(c: Context, id: String) = fg(c, A_PREV) { putExtra(EX_TID, id) }
        fun playScene(c: Context, s: GameScene) = fg(c, A_SCENE) { putExtra(EX_SCN, s.name) }
        fun prepareAutoSwitch(c: Context) = fg(c, A_PREP_AUTO)
        fun autoSwitchToScene(c: Context, s: GameScene) = autoCmd(c, A_AUTO_SCENE) { putExtra(EX_SCN, s.name) }
        fun autoSilence(c: Context) = autoCmd(c, A_AUTO_SIL)
        fun stopIfAuto(c: Context) { if (alive) try { c.startService(Intent(c, BgmPlaybackService::class.java).apply { action = A_STOP_AUTO }) } catch (_: Exception) {} }
        fun pause(c: Context) = fg(c, A_PAUSE)
        fun resume(c: Context) = fg(c, A_RESUME)
        fun stop(c: Context) { c.stopService(Intent(c, BgmPlaybackService::class.java)) }
        fun applySettingsIfActive(c: Context) {
            val st = BgmStateHolder.state.value.status
            if (alive || st == BgmPlaybackStatus.PLAYING || st == BgmPlaybackStatus.PAUSED) autoCmd(c, A_APPLY)
        }
        private fun fg(c: Context, a: String, ex: Intent.() -> Unit = {}) {
            try { ContextCompat.startForegroundService(c, Intent(c, BgmPlaybackService::class.java).apply { action = a; ex() }) } catch (_: Exception) {}
        }
        private fun autoCmd(c: Context, a: String, ex: Intent.() -> Unit = {}) {
            val i = Intent(c, BgmPlaybackService::class.java).apply { action = a; ex() }
            if (alive) { try { c.startService(i); return } catch (_: Exception) {} }
            try { ContextCompat.startForegroundService(c, i) } catch (e: Exception) { DiagLogger.logEvent(c, "BGM", "起動失敗:${e.javaClass.simpleName}") }
        }
    }

    private val mh = Handler(Looper.getMainLooper())
    private var exo: ExoPlayer? = null
    private var mp: MediaPlayer? = null
    private var legacy = false
    private var autoMode = false
    private var curPath: String? = null
    private var curTrackId: String? = null
    private var curScene: GameScene? = null
    private var curScVol = 1f
    private var fadeRun: Runnable? = null
    private val seqIdx = mutableMapOf<GameScene, Int>()
    private val fixRnd = mutableMapOf<GameScene, String>()

    private val ticker = object : Runnable {
        override fun run() { publishMetrics(); if (exo != null || mp != null) mh.postDelayed(this, 500L) }
    }
    private val exoListener = object : Player.Listener {
        override fun onPlaybackStateChanged(st: Int) {
            publishMetrics()
            if (st == Player.STATE_ENDED) {
                DiagLogger.logEvent(applicationContext, "BGM", "再生完了(1回再生)"); curPath = null; curTrackId = null; releaseAll()
                BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, isActuallyPlaying = false, playerStateText = "ENDED", lastError = null) }
                if (autoMode) notif("自動切替待機中（再生完了）") else stopFgSelf()
            }
        }
        override fun onIsPlayingChanged(p: Boolean) = publishMetrics()
        override fun onPlaybackSuppressionReasonChanged(r: Int) { DiagLogger.logEvent(applicationContext, "BGM", "suppression=$r"); publishMetrics() }
        override fun onPlayerError(e: PlaybackException) {
            DiagLogger.saveException(applicationContext, "EXO_ERROR", e)
            BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "${e.errorCodeName}:${e.message}") }
            curPath = null; curTrackId = null; releaseAll(); if (autoMode) notif("待機中(エラー)") else stopFgSelf()
        }
    }

    override fun onCreate() { super.onCreate(); alive = true; mkChannel(); BgmSettingsStore.ensureLoaded(applicationContext) }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val act = intent?.action
        if (act == A_STOP || (act == A_STOP_AUTO && autoMode)) { resetAll(); stopFgSelf(); return START_NOT_STICKY }
        if (act == A_STOP_AUTO) return START_NOT_STICKY
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NID, buildNotif(if (autoMode) "自動切替待機中" else "BGM準備中"), fgType)
        val cfg = BgmSettingsStore.ensureLoaded(applicationContext)
        legacy = AppPreferences.isUseLegacyMediaPlayer(applicationContext)
        when (act) {
            A_PREP_AUTO -> { autoMode = true; DiagLogger.logEvent(applicationContext, "BGM", "自動切替待機開始"); notif("自動切替待機中") }
            A_PREV -> { autoMode = false; val t = cfg.tracks.firstOrNull { it.id == intent.getStringExtra(EX_TID) }; if (t == null) { resetAll(); stopFgSelf() } else startFade(t, true, 1f, cfg, null, true) }
            A_SCENE -> { autoMode = false; val s = GameScene.entries.firstOrNull { it.name == intent.getStringExtra(EX_SCN) }; if (s == null) { resetAll(); stopFgSelf() } else handleScene(s, cfg, false) }
            A_AUTO_SCENE -> { autoMode = true; GameScene.entries.firstOrNull { it.name == intent.getStringExtra(EX_SCN) }?.let { handleScene(it, cfg, true) } }
            A_AUTO_SIL -> { autoMode = true; DiagLogger.logEvent(applicationContext, "BGM", "無音待機へ移行"); curScene = null; fadeOut { keepAliveSilence("自動切替待機中（無音）") } }
            A_PAUSE -> { cancelFade(); if (legacy) mp?.takeIf { it.isPlaying }?.pause() else exo?.takeIf { it.isPlaying }?.pause(); if (exo == null && mp == null) { if (!autoMode) stopFgSelf() } else { BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PAUSED) }; publishMetrics(); notif() } }
            A_RESUME -> { if ((if (legacy) mp != null else exo != null)) { applyVol(cfg); if (legacy) mp?.start() else exo?.play(); BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PLAYING) }; publishMetrics(); notif() } else if (!autoMode) stopFgSelf() }
            A_APPLY -> { if (exo != null || mp != null) { applyVol(cfg); publishMetrics(); notif() } else if (!autoMode) stopFgSelf() }
            else -> if (!autoMode) stopFgSelf()
        }
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagLogger.logEvent(applicationContext, "BGM", "タスクキル検知で終了")
        resetAll(); stopFgSelf(); super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() { alive = false; releaseAll(); super.onDestroy() }
    override fun onBind(i: Intent?): IBinder? = null

    private fun handleScene(s: GameScene, cfg: BgmAppSettings, auto: Boolean) {
        val prev = curScene; if (prev != null && prev != s) fixRnd.remove(prev); curScene = s
        val sc = cfg.effectiveConfigFor(s)
        if (sc.behavior == SceneBehavior.KEEP) { DiagLogger.logEvent(applicationContext, "BGM", "${s.displayName}:維持"); if (exo == null && mp == null) { if (!auto) stopFgSelf() else notif("待機中(${s.displayName}維持)") } else { applyVol(cfg); notif() }; return }
        if (sc.behavior == SceneBehavior.STOP) { DiagLogger.logEvent(applicationContext, "BGM", "${s.displayName}:停止"); fadeOut { if (auto) keepAliveSilence("待機中(${s.displayName}停止)") else { resetAll(); stopFgSelf() } }; return }
        val trs = sc.trackIds.mapNotNull { id -> cfg.tracks.firstOrNull { it.id == id && File(it.filePath).exists() } }
        if (trs.isEmpty()) { fadeOut { if (auto) keepAliveSilence("待機中(${s.displayName}未設定)") else { resetAll(); stopFgSelf() } }; return }
        val loop = sc.repeatMode == RepeatMode.LOOP
        val playing = if (legacy) mp?.isPlaying == true else exo?.isPlaying == true
        val idx = if (curPath != null) trs.indexOfFirst { it.filePath == curPath } else -1
        if (loop && playing && idx >= 0) {
            cancelFade(); curScVol = sc.volume; val tr = trs[idx]; curTrackId = tr.id; seqIdx[s] = idx + 1; if (sc.playbackMode == PlaybackMode.RANDOM_FIXED) fixRnd[s] = tr.id
            if (legacy) mp?.isLooping = true else exo?.repeatMode = Player.REPEAT_MODE_ONE; applyVol(cfg)
            BgmStateHolder.update { it.copy(currentTrackId = tr.id, currentTrackTitle = tr.title, currentScene = s, isPreview = false, isLooping = true, lastError = null) }
            DiagLogger.logEvent(applicationContext, "BGM", "${s.displayName}:継続(${tr.title})"); publishMetrics(); notif(); return
        }
        if (auto && !loop && prev == s && BgmStateHolder.state.value.status == BgmPlaybackStatus.PLAYING) return
        val ch = when (sc.playbackMode) {
            PlaybackMode.SEQUENTIAL -> { val i = (seqIdx[s] ?: 0) % trs.size; seqIdx[s] = i + 1; trs[i] }
            PlaybackMode.RANDOM -> trs.random()
            PlaybackMode.RANDOM_FIXED -> trs.firstOrNull { it.id == fixRnd[s] } ?: trs.random().also { fixRnd[s] = it.id }
        }
        DiagLogger.logEvent(applicationContext, "BGM", "${s.displayName}:切替->${ch.title}")
        startFade(ch, loop, sc.volume, cfg, s, false)
    }

    private fun startFade(tr: BgmTrack, loop: Boolean, sv: Float, cfg: BgmAppSettings, sc: GameScene?, pv: Boolean) {
        if (if (legacy) mp?.isPlaying == true else exo?.isPlaying == true) fadeOut { playNow(tr, loop, sv, cfg, sc, pv) }
        else { cancelFade(); playNow(tr, loop, sv, cfg, sc, pv) }
    }
    private fun playNow(tr: BgmTrack, loop: Boolean, sv: Float, cfg: BgmAppSettings, sc: GameScene?, pv: Boolean) {
        val f = File(tr.filePath); if (!f.exists() || f.length() <= 0L) { BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.ERROR, lastError = "ファイル不正") }; if (!autoMode) stopFgSelf(); return }
        curPath = tr.filePath; curTrackId = tr.id; curScVol = sv; val vol = (cfg.masterVolume * sv * tr.volume).coerceIn(0f, 1f)
        if (legacy) {
            releaseAll(); val m = MediaPlayer()
            try {
                m.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                m.setDataSource(f.absolutePath); m.isLooping = loop; m.setVolume(vol, vol)
                m.setOnPreparedListener { if (mp === it) { it.start(); publishMetrics() } }
                m.setOnCompletionListener { if (mp === it && !loop) { curPath = null; curTrackId = null; releaseAll(); BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.STOPPED, isActuallyPlaying = false) }; if (autoMode) notif("待機中(完了)") else stopFgSelf() } }
                m.setOnErrorListener { x, w, e -> if (mp === x) { BgmStateHolder.update { s -> s.copy(status = BgmPlaybackStatus.ERROR, lastError = "MP($w,$e)") }; if (!autoMode) stopFgSelf() }; true }
                m.prepareAsync(); mp = m
            } catch (e: Exception) { m.release(); if (!autoMode) stopFgSelf(); return }
        } else {
            mp?.let { try { it.release() } catch (_: Exception) {} }; mp = null
            val p = exo ?: ExoPlayer.Builder(applicationContext).build().also { it.setWakeMode(C.WAKE_MODE_LOCAL); it.addListener(exoListener); exo = it }
            applyVol(cfg); p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF; p.setMediaItem(MediaItem.fromUri(Uri.fromFile(f))); p.prepare(); p.play()
        }
        BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.PLAYING, currentTrackId = tr.id, currentTrackTitle = tr.title, currentScene = sc, isPreview = pv, isLooping = loop, fileSizeBytes = f.length(), engineName = if (legacy) "MediaPlayer" else "Media3", lastError = null) }
        mh.removeCallbacks(ticker); mh.post(ticker); notif()
    }
    private fun fadeOut(done: () -> Unit) {
        cancelFade(); if (!(if (legacy) mp?.isPlaying == true else exo?.isPlaying == true)) { done(); return }
        val sv = computeCurVol(BgmSettingsStore.ensureLoaded(applicationContext)); if (sv <= 0.02f) { done(); return }
        var step = 1; val r = object : Runnable { override fun run() { if (fadeRun !== this) return; val v = sv * ((3 - step).toFloat() / 3).coerceAtLeast(0f); try { if (legacy) mp?.setVolume(v, v) else exo?.volume = v } catch (_: Exception) {}; if (step < 3) { step++; mh.postDelayed(this, 50L) } else { fadeRun = null; done() } } }
        fadeRun = r; mh.postDelayed(r, 50L)
    }
    private fun cancelFade() { fadeRun?.let { mh.removeCallbacks(it) }; fadeRun = null }
    private fun computeCurVol(cfg: BgmAppSettings): Float {
        curScene?.let { curScVol = cfg.effectiveConfigFor(it).volume }
        val trVol = curTrackId?.let { id -> cfg.tracks.firstOrNull { it.id == id }?.volume } ?: 1.0f
        return (cfg.masterVolume * curScVol * trVol).coerceIn(0f, 1f)
    }
    private fun applyVol(cfg: BgmAppSettings) {
        val v = computeCurVol(cfg)
        if (legacy) mp?.setVolume(v, v) else exo?.let { p -> p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), cfg.audioFocusMode == AudioFocusMode.STANDARD); p.volume = v }
        BgmStateHolder.update { it.copy(effectiveVolume = v, audioFocusMode = cfg.audioFocusMode) }
    }
    private fun publishMetrics() {
        val am = getSystemService(AudioManager::class.java); val vt = "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
        if (legacy) { val m = mp; BgmStateHolder.update { it.copy(playerStateText = if (m != null) "LEGACY" else "NONE", isActuallyPlaying = try { m?.isPlaying == true } catch (_: Exception) { false }, positionMs = try { m?.currentPosition?.toLong() ?: 0L } catch (_: Exception) { 0L }, durationMs = try { m?.duration?.toLong() ?: 0L } catch (_: Exception) { 0L }, deviceVolumeText = vt, engineName = "MediaPlayer") } }
        else { val p = exo; val st = when (p?.playbackState) { Player.STATE_IDLE -> "IDLE"; Player.STATE_BUFFERING -> "BUFFERING"; Player.STATE_READY -> "READY"; Player.STATE_ENDED -> "ENDED"; else -> "NONE" }; BgmStateHolder.update { it.copy(playerStateText = st, isActuallyPlaying = p?.isPlaying == true, positionMs = p?.currentPosition ?: 0L, durationMs = (p?.duration ?: 0L).coerceAtLeast(0L), deviceVolumeText = vt, engineName = "Media3", playWhenReady = p?.playWhenReady == true, suppressionReasonText = if (p?.playbackSuppressionReason == 1) "AUDIO_FOCUS_LOSS" else "NONE") } }
    }
    private fun keepAliveSilence(t: String) { releaseAll(); curPath = null; curTrackId = null; BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, currentTrackId = null, currentTrackTitle = "なし", currentScene = null, isPreview = false, isActuallyPlaying = false, playerStateText = "STANDBY", positionMs = 0L, durationMs = 0L) }; notif(t) }
    private fun resetAll() { releaseAll(); curPath = null; curTrackId = null; curScene = null; autoMode = false; BgmStateHolder.update { it.copy(status = BgmPlaybackStatus.STOPPED, currentTrackId = null, currentTrackTitle = "なし", currentScene = null, isPreview = false, isActuallyPlaying = false, playerStateText = "STOPPED", positionMs = 0L, durationMs = 0L) } }
    private fun releaseAll() { cancelFade(); mh.removeCallbacks(ticker); exo?.let { try { it.removeListener(exoListener); it.stop(); it.release() } catch (_: Exception) {} }; exo = null; mp?.let { try { if (it.isPlaying) it.stop(); it.release() } catch (_: Exception) {} }; mp = null }
    private fun stopFgSelf() { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf() }
    private fun notif(ov: String? = null) { val st = BgmStateHolder.state.value; val t = ov ?: "${if (st.status == BgmPlaybackStatus.PAUSED) "一時停止" else if (st.isPreview) "試聴中" else st.currentScene?.displayName ?: "再生中"}: ${st.currentTrackTitle}"; getSystemService(NotificationManager::class.java).notify(NID, buildNotif(t)) }
    private fun mkChannel() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH, "BGM再生", NotificationManager.IMPORTANCE_LOW)) }
    private fun buildNotif(t: String): Notification {
        val op = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val ps = BgmStateHolder.state.value.status == BgmPlaybackStatus.PAUSED
        val tg = PendingIntent.getService(this, 1, Intent(this, BgmPlaybackService::class.java).apply { action = if (ps) A_RESUME else A_PAUSE }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val sp = PendingIntent.getService(this, 2, Intent(this, BgmPlaybackService::class.java).apply { action = A_STOP }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CH).setContentTitle("星の翼 BGM再生").setContentText(t).setSmallIcon(android.R.drawable.ic_media_play).setContentIntent(op).setOngoing(true).addAction(0, if (ps) "再開" else "一時停止", tg).addAction(0, "停止", sp).build()
    }
}
// === END_OF_FILE ===
