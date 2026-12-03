package com.hoshinotsubasa.bgm.recognition

import android.content.Context
import android.graphics.Rect
import android.util.Base64
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 「この画面は◯◯」と教えてもらった画面を、32x18の明るさの格子として覚えて照合する（保険用）。
 */
object SceneTemplates {
    const val GX = 32
    const val GY = 18
    private const val CELLS = GX * GY
    private const val PREFS = "scene_templates_v1"
    private const val MAX_PER_SCENE = 6
    private const val TRIM = 0.05

    private val lock = Any()
    private var loaded = false
    private val store = HashMap<DebugScene, MutableList<ByteArray>>()
    private val scenes = listOf(DebugScene.LOBBY, DebugScene.CUSTOM_ROOM)

    fun fingerprint(px: IntArray, w: Int, a: Rect): ByteArray {
        val out = ByteArray(CELLS)
        val aw = a.width(); val ah = a.height()
        for (gy in 0 until GY) {
            val y0 = a.top + ah * gy / GY
            val y1 = minOf((a.top + ah * (gy + 1) / GY).coerceAtLeast(y0 + 1), a.bottom)
            for (gx in 0 until GX) {
                val x0 = a.left + aw * gx / GX
                val x1 = minOf((a.left + aw * (gx + 1) / GX).coerceAtLeast(x0 + 1), a.right)
                var s = 0; var n = 0
                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        val p = px[y * w + x]
                        s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3
                        n++; x += 2
                    }
                    y += 2
                }
                out[gy * GX + gx] = (if (n > 0) s / n else 0).toByte()
            }
        }
        return out
    }

    fun similarity(a: ByteArray, b: ByteArray): Float {
        if (a.size != CELLS || b.size != CELLS) return 0f
        val diff = IntArray(CELLS)
        for (i in 0 until CELLS) diff[i] = abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        val sorted = diff.copyOf(); sorted.sort()
        val limit = sorted[(CELLS * (1.0 - TRIM)).toInt().coerceIn(0, CELLS - 1)]
        var n = 0; var sa = 0.0; var sb = 0.0
        for (i in 0 until CELLS) {
            if (diff[i] <= limit) { sa += (a[i].toInt() and 0xFF); sb += (b[i].toInt() and 0xFF); n++ }
        }
        if (n < CELLS / 2) return 0f
        val ma = sa / n; val mb = sb / n
        var cov = 0.0; var va = 0.0; var vb = 0.0; var ad = 0.0
        for (i in 0 until CELLS) {
            if (diff[i] > limit) continue
            val x = (a[i].toInt() and 0xFF).toDouble(); val y = (b[i].toInt() and 0xFF).toDouble()
            cov += (x - ma) * (y - mb); va += (x - ma) * (x - ma); vb += (y - mb) * (y - mb); ad += abs(x - y)
        }
        if (va < n.toDouble() || vb < n.toDouble()) return 0f
        val ncc = cov / sqrt(va * vb)
        val mad = ad / n
        val pen = ((mad - 20.0) / 50.0).coerceIn(0.0, 1.0) * 0.5
        return (ncc - pen).coerceIn(0.0, 1.0).toFloat()
    }

    fun best(context: Context, scene: DebugScene, fp: ByteArray): Float {
        var best = 0f
        for (t in templates(context, scene)) { val s = similarity(t, fp); if (s > best) best = s }
        return best
    }

    fun count(context: Context, scene: DebugScene): Int = templates(context, scene).size

    fun summary(context: Context): String =
        "ロビー ${count(context, DebugScene.LOBBY)}件 / カスタムルーム ${count(context, DebugScene.CUSTOM_ROOM)}件"

    fun add(context: Context, scene: DebugScene, fp: ByteArray): Int = synchronized(lock) {
        ensureLoaded(context)
        val list = store.getOrPut(scene) { ArrayList<ByteArray>() }
        list.add(fp.copyOf())
        while (list.size > MAX_PER_SCENE) list.removeAt(0)
        val joined = list.joinToString("|") { Base64.encodeToString(it, Base64.NO_WRAP) }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tpl_" + scene.name, joined).apply()
        list.size
    }

    fun clear(context: Context) {
        synchronized(lock) {
            ensureLoaded(context)
            store.clear()
            val e = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            for (s in scenes) e.remove("tpl_" + s.name)
            e.apply()
        }
    }

    private fun templates(context: Context, scene: DebugScene): List<ByteArray> = synchronized(lock) {
        ensureLoaded(context)
        ArrayList<ByteArray>(store[scene] ?: emptyList<ByteArray>())
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (s in scenes) {
            val raw = sp.getString("tpl_" + s.name, null) ?: continue
            val list = ArrayList<ByteArray>()
            for (part in raw.split("|")) {
                if (part.isBlank()) continue
                try {
                    val b = Base64.decode(part, Base64.NO_WRAP)
                    if (b.size == CELLS) list.add(b)
                } catch (_: IllegalArgumentException) {
                }
            }
            store[s] = list
        }
        loaded = true
    }
}
// === END_OF_FILE ===
