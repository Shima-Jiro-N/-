package com.hoshinotsubasa.bgm.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object BgmSettingsStore {
    private const val PREFS_NAME = "bgm_settings_v2"
    private const val KEY_JSON = "settings_json"
    private val _settings = MutableStateFlow(BgmAppSettings())
    val settings: StateFlow<BgmAppSettings> = _settings.asStateFlow()
    private var loaded = false

    fun ensureLoaded(context: Context): BgmAppSettings {
        if (!loaded) { _settings.value = loadFromPrefs(context); loaded = true }
        return _settings.value
    }

    fun save(context: Context, newSettings: BgmAppSettings) {
        _settings.value = newSettings; loaded = true
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putString(KEY_JSON, serialize(newSettings)).apply()
    }

    private fun loadFromPrefs(context: Context): BgmAppSettings {
        val json = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_JSON, null) ?: return BgmAppSettings()
        return try { parse(json) } catch (_: Exception) { BgmAppSettings() }
    }

    private fun serialize(s: BgmAppSettings): String {
        val root = JSONObject()
        root.put("masterVolume", s.masterVolume.toDouble())
        root.put("audioFocusMode", s.audioFocusMode.name)
        root.put("autoSwitchEnabled", s.autoSwitchEnabled)
        root.put("tracks", JSONArray().apply {
            s.tracks.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id); put("title", t.title); put("fileName", t.fileName)
                    put("filePath", t.filePath); put("format", t.format)
                    put("addedAtMs", t.addedAtMs); put("volume", t.volume.toDouble())
                })
            }
        })
        root.put("scenes", JSONObject().apply {
            GameScene.entries.forEach { scene ->
                val c = s.configFor(scene)
                put(scene.name, JSONObject().apply {
                    put("behavior", c.behavior.name); put("trackIds", JSONArray(c.trackIds))
                    put("playbackMode", c.playbackMode.name); put("repeatMode", c.repeatMode.name)
                    put("volume", c.volume.toDouble()); put("useBattleBgm", c.useBattleBgm)
                })
            }
        })
        return root.toString()
    }

    private fun parse(json: String): BgmAppSettings {
        val root = JSONObject(json)
        val tracks = mutableListOf<BgmTrack>()
        val tArr = root.optJSONArray("tracks") ?: JSONArray()
        for (i in 0 until tArr.length()) {
            val o = tArr.getJSONObject(i)
            val path = o.optString("filePath")
            if (path.isBlank() || !File(path).exists()) continue
            tracks.add(
                BgmTrack(
                    id = o.optString("id"), title = o.optString("title"), fileName = o.optString("fileName"),
                    filePath = path, format = o.optString("format", "MP3"), addedAtMs = o.optLong("addedAtMs", 0L),
                    volume = o.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)
                )
            )
        }
        val validIds = tracks.map { it.id }.toSet()
        val scenesObj = root.optJSONObject("scenes") ?: JSONObject()
        val scenes = mutableMapOf<GameScene, SceneBgmConfig>()
        for (scene in GameScene.entries) {
            val o = scenesObj.optJSONObject(scene.name) ?: continue
            val ids = mutableListOf<String>()
            val idArr = o.optJSONArray("trackIds") ?: JSONArray()
            for (i in 0 until idArr.length()) { val id = idArr.getString(i); if (id in validIds) ids.add(id) }
            scenes[scene] = SceneBgmConfig(
                scene = scene,
                behavior = enumOr(o.optString("behavior"), SceneBehavior.PLAY),
                trackIds = ids,
                playbackMode = enumOr(o.optString("playbackMode"), PlaybackMode.SEQUENTIAL),
                repeatMode = enumOr(o.optString("repeatMode"), scene.defaultRepeat),
                volume = o.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f),
                useBattleBgm = scene == GameScene.VS && o.optBoolean("useBattleBgm", false)
            )
        }
        return BgmAppSettings(
            masterVolume = root.optDouble("masterVolume", 1.0).toFloat().coerceIn(0f, 1f),
            audioFocusMode = enumOr(root.optString("audioFocusMode"), AudioFocusMode.MIX_WITH_GAME),
            autoSwitchEnabled = root.optBoolean("autoSwitchEnabled", true),
            tracks = tracks,
            scenes = scenes
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, def: T): T =
        if (name.isNullOrBlank()) def else try { enumValueOf<T>(name) } catch (_: Exception) { def }
}
// === END_OF_FILE ===
