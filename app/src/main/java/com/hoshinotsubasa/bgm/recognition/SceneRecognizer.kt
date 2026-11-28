package com.hoshinotsubasa.bgm.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class SceneRecognizer(private val onSceneConfirmed: ((DebugScene) -> Unit)? = null) {
    companion object {
        private const val REQUIRED_NORMAL = 3
        private const val REQUIRED_RESULT = 2
        private const val REQUIRED_UNCERTAIN = 5
        private const val MAX_HISTORY = 40
    }

    private var pixelBuf = IntArray(0)
    private var candidateScene = DebugScene.UNCERTAIN
    private var candidateCount = 0
    private var confirmedScene = DebugScene.UNCERTAIN
    private var awaitingLobbyAfterResult = false
    private var lastResultTimeMs = 0L
    private var lastBlockedKey = ""

    fun reset() {
        candidateScene = DebugScene.UNCERTAIN; candidateCount = 0; confirmedScene = DebugScene.UNCERTAIN
        awaitingLobbyAfterResult = false; lastResultTimeMs = 0L; lastBlockedKey = ""
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) { updateState(DebugScene.UNCERTAIN, 0f, "縦画面のため保留 ($w x $h)", "-", avgLuma, FeatureBreakdown(), context); return }
        if (avgLuma < 14f) { updateState(DebugScene.UNCERTAIN, 0f, "暗転保留 (luma=${"%.1f".format(avgLuma)})", "${w}x$h", avgLuma, FeatureBreakdown(), context); return }
        val needed = w * h
        if (pixelBuf.size != needed) pixelBuf = IntArray(needed)
        bitmap.getPixels(pixelBuf, 0, w, 0, 0, w, h)
        val a = detectActiveArea(pixelBuf, w, h)
        val boundsStr = "frame=${w}x$h active=[${a.left}..${a.right}]"

        val radar = evalRadar(pixelBuf, w, a); val gauge = evalTeamEnemyGauge(pixelBuf, w, a)
        val timer = evalTopTimer(pixelBuf, w, a); val boost = evalBottomBoost(pixelBuf, w, a)
        val battleStrong = listOf(radar, gauge, timer, boost).count { it >= 0.40f }
        val hasCoreHud = (radar >= 0.35f && gauge >= 0.30f) || battleStrong >= 3
        val hudScore = (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f)
        val standbyScore = if (hasCoreHud) 0f else evalBattleStartStandby(pixelBuf, w, a)
        val battleScore = maxOf(hudScore, standbyScore)
        val isBattleStart = standbyScore > hudScore && standbyScore >= 0.54f

        val topY = evalLemonYellow(pixelBuf, w, a, 0.13f, 0.33f, 0.015f, 0.10f)
        val brY = evalLemonYellow(pixelBuf, w, a, 0.70f, 0.98f, 0.72f, 0.94f)
        val botMenu = evalLobbyBottomMenu(pixelBuf, w, a)
        val stdLobby = maxOf(topY * 0.55f + brY * 0.45f, brY * 0.65f + botMenu * 0.35f, topY * 0.65f + botMenu * 0.35f)
        val matchS = if (hasCoreHud) 0f else evalMatching(pixelBuf, w, a, topY, brY)
        val succS = if (hasCoreHud) 0f else evalMatchSuccess(pixelBuf, w, a)
        val lobbyScore = (maxOf(stdLobby, matchS, succS) - if (hasCoreHud) 0.6f else hudScore * 0.45f).coerceIn(0f, 1f)

        val customScore = if (hasCoreHud) 0f else evalCustomRoom(pixelBuf, w, a)
        val bpScore = if (hasCoreHud) 0f else evalBanPick(pixelBuf, w, a, avgLuma)
        val vsScore = if (hasCoreHud) 0f else evalVsScreen(pixelBuf, w, a)
        val loadScore = if (hasCoreHud || vsScore >= 0.48f) 0f else evalLoadingId(pixelBuf, w, a)
        val (vicS, defS, warmD, bandL) = if (hasCoreHud || hudScore >= 0.45f || standbyScore >= 0.48f) listOf(0f, 0f, 0f, 0f) else evalResult(pixelBuf, w, a)

        val detail = "R=${pct(radar)} G=${pct(gauge)} T=${pct(timer)} B=${pct(boost)} stby=${pct(standbyScore)} | bandL=${"%.0f".format(bandL)} w=${"%.1f".format(warmD)}"
        val bd = FeatureBreakdown(lobbyScore, customScore, bpScore, vsScore, loadScore, battleScore, vicS, defS, detail)
        val scores = listOf(DebugScene.BATTLE to battleScore, DebugScene.VICTORY to vicS, DebugScene.DEFEAT to defS, DebugScene.BAN_PICK to bpScore, DebugScene.VS to vsScore, DebugScene.LOADING_SILENT to loadScore, DebugScene.CUSTOM_ROOM to customScore, DebugScene.LOBBY to lobbyScore).sortedByDescending { it.second }
        val top = scores[0]; val sec = scores[1]
        val minThr = when (top.first) {
            DebugScene.BATTLE -> if (isBattleStart) 0.56f else 0.50f
            DebugScene.VICTORY, DebugScene.DEFEAT -> 0.74f
            DebugScene.BAN_PICK, DebugScene.VS -> 0.55f
            DebugScene.LOADING_SILENT -> 0.56f
            DebugScene.CUSTOM_ROOM -> 0.52f
            else -> 0.50f
        }
        val (raw, conf, reason) = when {
            top.first == DebugScene.BATTLE && (isBattleStart || battleStrong >= 2) && top.second >= minThr && top.second - sec.second >= 0.12f ->
                Triple(DebugScene.BATTLE, top.second, if (isBattleStart) "対戦開始(STANDBY)一致" else "対戦HUD一致 ($battleStrong/4)")
            top.first != DebugScene.BATTLE && top.second >= minThr && top.second - sec.second >= 0.12f ->
                Triple(top.first, top.second, if (top.first == DebugScene.LOBBY && succS >= maxOf(stdLobby, matchS)) "ロビー(マッチ成功)" else if (top.first == DebugScene.LOBBY && matchS > stdLobby) "ロビー(マッチ中)" else "${top.first.label}一致")
            else -> Triple(DebugScene.UNCERTAIN, top.second, "保留 (1位:${top.first.label}${pct(top.second)}% 2位:${sec.first.label}${pct(sec.second)}%)")
        }
        updateState(raw, conf, reason, boundsStr, avgLuma, bd, context)
    }

    private fun updateState(raw: DebugScene, conf: Float, reason: String, boundsStr: String, avgLuma: Float, bd: FeatureBreakdown, context: Context) {
        if (raw == candidateScene) candidateCount++ else { candidateScene = raw; candidateCount = 1 }
        val req = when (candidateScene) { DebugScene.VICTORY, DebugScene.DEFEAT -> REQUIRED_RESULT; DebugScene.UNCERTAIN -> REQUIRED_UNCERTAIN; else -> REQUIRED_NORMAL }
        var transitioned: String? = null
        if (candidateCount >= req && confirmedScene != candidateScene) {
            val nowMs = System.currentTimeMillis()
            val blocked = (candidateScene == DebugScene.BATTLE && awaitingLobbyAfterResult && nowMs - lastResultTimeMs < 35_000L) || (confirmedScene == DebugScene.BATTLE && candidateScene == DebugScene.LOADING_SILENT)
            if (!blocked) {
                lastBlockedKey = ""
                val prev = confirmedScene; confirmedScene = candidateScene
                if (confirmedScene == DebugScene.VICTORY || confirmedScene == DebugScene.DEFEAT) { awaitingLobbyAfterResult = true; lastResultTimeMs = nowMs }
                else if (confirmedScene in setOf(DebugScene.LOBBY, DebugScene.CUSTOM_ROOM, DebugScene.BAN_PICK, DebugScene.VS)) awaitingLobbyAfterResult = false
                val ts = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
                transitioned = "$ts ${prev.label} → ${confirmedScene.label} (${pct(conf)}% / $reason)"
                DiagLogger.logEvent(context, "RECOG", transitioned)
                onSceneConfirmed?.invoke(confirmedScene)
            } else {
                val key = "${confirmedScene.name}->${candidateScene.name}"
                if (lastBlockedKey != key) { lastBlockedKey = key; DiagLogger.logEvent(context, "RECOG", "遷移抑制: ${confirmedScene.label} → ${candidateScene.label}") }
            }
        }
        RecognitionStateHolder.updateSnapshot { cur ->
            val hist = if (transitioned != null) (cur.recentTransitions + transitioned).takeLast(MAX_HISTORY) else cur.recentTransitions
            cur.copy(stabilizedScene = confirmedScene, rawScene = raw, confidence = conf, consecutiveCount = candidateCount.coerceAtMost(req), requiredCount = req, reason = reason, activeBoundsText = boundsStr, avgLuma = avgLuma, breakdown = bd, recentTransitions = hist)
        }
    }

    private fun detectActiveArea(px: IntArray, w: Int, h: Int): Rect {
        val m = (w * 0.14f).toInt(); var l = 0; var r = w - 1
        for (x in 0 until m) { if (colLuma(px, w, h, x) >= 16f) { l = x; break }; l = x }
        for (x in w - 1 downTo (w - m)) { if (colLuma(px, w, h, x) >= 16f) { r = x; break }; r = x }
        return if (r - l < w / 2) Rect(0, 0, w, h) else Rect(l, 0, r + 1, h)
    }
    private fun colLuma(px: IntArray, w: Int, h: Int, x: Int): Float {
        var s = 0f; var c = 0; var y = h / 5
        while (y < h * 4 / 5) { val p = px[y * w + x]; s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f; c++; y += 4 }
        return if (c > 0) s / c else 0f
    }
    private fun evalRadar(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var gr = 0; var dk = 0; var ed = 0
        forEachSample(a, 0.80f, 0.96f, 0.04f, 0.34f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3
            if (g - r >= 16 && g - b >= 14 && g >= 60) gr++; if (l < 95) dk++
            if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 24) ed++ }
            t++
        }
        return if (t == 0) 0f else (((gr.toFloat() / t - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.50f + ((dk.toFloat() / t - 0.12f) / 0.35f).coerceIn(0f, 1f) * 0.25f + ((ed.toFloat() / t - 0.06f) / 0.16f).coerceIn(0f, 1f) * 0.25f)
    }
    private fun evalTeamEnemyGauge(px: IntArray, w: Int, a: Rect): Float {
        var tc = 0; var tg = 0; var td = 0
        forEachSample(a, 0.03f, 0.22f, 0.015f, 0.052f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (g - r >= 20 && g - b >= 10 && g >= 80) tg++; if ((r + g + b) / 3 < 75) td++; tc++ }
        var ec = 0; var er = 0; var ed = 0
        forEachSample(a, 0.03f, 0.22f, 0.055f, 0.095f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r - g >= 28 && r - b >= 18 && r >= 100) er++; if ((r + g + b) / 3 < 75) ed++; ec++ }
        var hc = 0; var hw = 0
        forEachSample(a, 0.06f, 0.22f, 0.11f, 0.17f) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= 205) hw++; hc++ }
        if (tc == 0 || ec == 0) return 0f
        val gp = ((tg.toFloat() / tc) / 0.12f).coerceIn(0f, 1f); val rp = ((er.toFloat() / ec) / 0.11f).coerceIn(0f, 1f)
        val fp = (((td + ed).toFloat() / (tc + ec) - 0.18f) / 0.35f).coerceIn(0f, 1f)
        val hp = if (hc > 0) ((hw.toFloat() / hc) / 0.18f).coerceIn(0f, 1f) else 0f
        return ((if (gp > 0.20f && rp > 0.20f) (gp + rp) / 2f else maxOf(gp, rp) * 0.65f) * 0.72f + fp * 0.15f + hp * 0.13f).coerceIn(0f, 1f)
    }
    private fun evalTopTimer(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var br = 0; var ed = 0
        forEachSample(a, 0.45f, 0.55f, 0.01f, 0.09f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) br++; if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 35) ed++ }; t++ }
        return if (t == 0) 0f else (((br.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.45f + ((ed.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.55f)
    }
    private fun evalBottomBoost(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var cw = 0; var dk = 0
        forEachSample(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3; if ((b >= 170 && g >= 160) || l >= 200) cw++; if (l < 80) dk++; t++ }
        return if (t == 0) 0f else (((cw.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.6f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.4f)
    }
    private fun evalCustomRoom(px: IntArray, w: Int, a: Rect): Float {
        val ts = ((darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.092f, 80) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val bs = ((darkRatio(px, w, a, 0.05f, 0.65f, 0.87f, 0.985f, 85) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val btn = evalLemonYellow(px, w, a, 0.71f, 0.97f, 0.87f, 0.98f)
        return if (ts > 0.3f && bs > 0.3f && btn > 0.3f) (ts * 0.30f + bs * 0.30f + btn * 0.40f) else 0f
    }
    private fun evalMatching(px: IntArray, w: Int, a: Rect, topY: Float, brY: Float): Float {
        val brD = darkRatio(px, w, a, 0.74f, 0.96f, 0.74f, 0.89f, 65); val tmD = darkRatio(px, w, a, 0.42f, 0.58f, 0.01f, 0.08f, 60)
        val mA = if (topY >= 0.45f && brY < 0.15f && brD >= 0.45f) (topY * 0.45f + ((brD - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.55f) else 0f
        val mB = if (tmD >= 0.55f && brY < 0.15f && evalLemonYellow(px, w, a, 0.14f, 0.30f, 0.01f, 0.08f) >= 0.35f) 0.65f else 0f
        return maxOf(mA, mB)
    }
    private fun evalMatchSuccess(px: IntArray, w: Int, a: Rect): Float {
        val bs = minOf(((darkRatio(px, w, a, 0.05f, 0.22f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f), ((darkRatio(px, w, a, 0.78f, 0.95f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f))
        val btn = evalLemonYellow(px, w, a, 0.33f, 0.76f, 0.69f, 0.79f)
        return if (bs >= 0.35f && btn >= 0.35f && darkRatio(px, w, a, 0.72f, 0.96f, 0.86f, 0.98f, 95) >= 0.25f) (bs * 0.45f + btn * 0.55f) else 0f
    }
    private fun evalBanPick(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        val gapL = 0.5f * (meanLuma(px, w, a, 0.24f, 0.35f, 0.005f, 0.07f) + meanLuma(px, w, a, 0.65f, 0.76f, 0.005f, 0.07f))
        if (gapL < 145f || avgLuma < 120f) return 0f
        val botD = darkRatio(px, w, a, 0.25f, 0.70f, 0.89f, 0.99f, 75)
        val midS = ((brightRatio(px, w, a, 0.34f, 0.66f, 0.24f, 0.82f, 195) - 0.14f) / 0.24f).coerceIn(0f, 1f)
        val chatS = ((brightRatio(px, w, a, 0.02f, 0.24f, 0.89f, 0.97f, 185) - 0.20f) / 0.35f).coerceIn(0f, 1f)
        val btnBonus = evalLemonYellow(px, w, a, 0.73f, 0.97f, 0.89f, 0.98f) * 0.15f
        return if (botD >= 0.50f && midS >= 0.30f) (((gapL - 140f) / 45f).coerceIn(0f, 1f) * 0.30f + ((botD - 0.40f) / 0.45f).coerceIn(0f, 1f) * 0.25f + midS * 0.25f + chatS * 0.15f + btnBonus).coerceIn(0f, 1f) else 0f
    }
    private fun evalVsScreen(px: IntArray, w: Int, a: Rect): Float {
        val lw = maxOf(meanRB(px, w, a, 0.35f, 0.47f, 0.14f, 0.82f), meanRB(px, w, a, 0.12f, 0.44f, 0.15f, 0.82f))
        val rc = maxOf(-meanRB(px, w, a, 0.53f, 0.65f, 0.14f, 0.82f), -meanRB(px, w, a, 0.56f, 0.88f, 0.15f, 0.82f))
        val sp = minOf(((lw - 14f) / 34f).coerceIn(0f, 1f), ((rc - 14f) / 34f).coerceIn(0f, 1f))
        val tip = ((darkRatio(px, w, a, 0.08f, 0.92f, 0.94f, 0.995f, 65) - 0.35f) / 0.45f).coerceIn(0f, 1f)
        return if (sp > 0.25f && tip > 0.30f) (sp * 0.62f + tip * 0.38f) else 0f
    }
    private fun evalLoadingId(px: IntArray, w: Int, a: Rect): Float {
        val tipB = darkRatio(px, w, a, 0.08f, 0.92f, 0.94f, 0.995f, 65); if (tipB < 0.45f) return 0f
        val cs = minOf(((darkRatio(px, w, a, 0.14f, 0.44f, 0.25f, 0.78f, 95) - 0.30f) / 0.45f).coerceIn(0f, 1f), ((darkRatio(px, w, a, 0.56f, 0.86f, 0.25f, 0.78f, 95) - 0.30f) / 0.45f).coerceIn(0f, 1f))
        return if (cs >= 0.35f) (cs * 0.60f + ((tipB - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.40f) else 0f
    }
    private fun evalBattleStartStandby(px: IntArray, w: Int, a: Rect): Float {
        val bd = minOf(darkRatio(px, w, a, 0.08f, 0.38f, 0.46f, 0.54f, 68), darkRatio(px, w, a, 0.62f, 0.92f, 0.46f, 0.54f, 68)); if (bd < 0.52f) return 0f
        val er = ((minOf(meanRB(px, w, a, 0.10f, 0.90f, 0.43f, 0.455f), meanRB(px, w, a, 0.10f, 0.90f, 0.545f, 0.57f)) - 12f) / 35f).coerceIn(0f, 1f)
        val cs = ((brightRatio(px, w, a, 0.44f, 0.56f, 0.40f, 0.60f, 195) - 0.05f) / 0.22f).coerceIn(0f, 1f)
        return if (er >= 0.20f && cs >= 0.25f) (((bd - 0.45f) / 0.40f).coerceIn(0f, 1f) * 0.45f + er * 0.30f + cs * 0.25f) else 0f
    }
    private fun evalResult(px: IntArray, w: Int, a: Rect): List<Float> {
        val wd = meanRB(px, w, a, 0.15f, 0.85f, 0.41f, 0.59f) - 0.5f * (meanRB(px, w, a, 0.15f, 0.85f, 0.15f, 0.28f) + meanRB(px, w, a, 0.15f, 0.85f, 0.72f, 0.85f))
        val sl = 0.5f * (meanLuma(px, w, a, 0.15f, 0.37f, 0.43f, 0.57f) + meanLuma(px, w, a, 0.63f, 0.85f, 0.43f, 0.57f))
        val sd = 0.5f * (darkRatio(px, w, a, 0.15f, 0.37f, 0.44f, 0.56f, 65) + darkRatio(px, w, a, 0.63f, 0.85f, 0.44f, 0.56f, 65))
        if (sl < 85f || sd >= 0.50f) return listOf(0f, 0f, wd, sl)
        var ct = 0; var wt = 0; var ce = 0
        forEachSample(a, 0.39f, 0.61f, 0.44f, 0.56f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 205) wt++; if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 45) ce++ }; ct++ }
        val csh = (if (ct > 0) ((wt.toFloat() / ct) / 0.22f).coerceIn(0f, 1f) else 0f) * 0.55f + (if (ct > 0) ((ce.toFloat() / ct) / 0.14f).coerceIn(0f, 1f) else 0f) * 0.45f
        var dt = 0; var gc = 0; var bc = 0
        forEachSample(a, 0.44f, 0.56f, 0.24f, 0.39f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 170 && g >= 120 && b <= 110 && (r - b) >= 65) gc++; if (b >= 145 && (b - r) >= 15) bc++; dt++ }
        val gs = if (dt > 0) ((gc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f) else 0f; val bs = if (dt > 0) ((bc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f) else 0f
        val vic = if (csh >= 0.40f && (wd >= 14f || (wd >= 8f && gs >= 0.55f))) (csh * 0.35f + ((wd - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + gs * 0.25f).coerceIn(0f, 1f) else 0f
        val def = if (csh >= 0.40f && (wd <= -14f || (wd <= -8f && bs >= 0.55f))) (csh * 0.35f + ((-wd - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + bs * 0.25f).coerceIn(0f, 1f) else 0f
        return listOf(vic, def, wd, sl)
    }
    private fun evalLemonYellow(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var yc = 0
        forEachSample(a, x0, x1, y0, y1) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 175 && g >= 165 && b <= 95 && (r - b) >= 80 && abs(r - g) <= 45) yc++; t++ }
        return if (t == 0) 0f else ((yc.toFloat() / t) / 0.22f).coerceIn(0f, 1f)
    }
    private fun evalLobbyBottomMenu(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var br = 0; var dk = 0
        forEachSample(a, 0.52f, 0.96f, 0.89f, 0.985f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) br++ else if (l < 85) dk++; t++ }
        return if (t == 0) 0f else (((br.toFloat() / t) / 0.16f).coerceIn(0f, 1f) * 0.5f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.5f)
    }
    private fun meanRB(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float): Float { var s = 0f; var c = 0; forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val p = px[y * w + x]; s += ((p shr 16) and 0xFF) - (p and 0xFF); c++ }; return if (c > 0) s / c else 0f }
    private fun meanLuma(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float): Float { var s = 0f; var c = 0; forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val p = px[y * w + x]; s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f; c++ }; return if (c > 0) s / c else 0f }
    private fun darkRatio(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, thr: Int): Float { var t = 0; var d = 0; forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 < thr) d++; t++ }; return if (t > 0) d.toFloat() / t else 0f }
    private fun brightRatio(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, thr: Int): Float { var t = 0; var b = 0; forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 >= thr) b++; t++ }; return if (t > 0) b.toFloat() / t else 0f }
    private inline fun forEachSample(a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, block: (Int, Int) -> Unit) {
        val x0 = (a.left + (a.width() * rx0).toInt()).coerceIn(a.left, a.right - 1); val x1 = (a.left + (a.width() * rx1).toInt()).coerceIn(x0 + 1, a.right)
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1); val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        var y = y0; while (y < y1) { var x = x0; while (x < x1) { block(x, y); x += 2 }; y += 2 }
    }
    private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
}
// === END_OF_FILE ===
