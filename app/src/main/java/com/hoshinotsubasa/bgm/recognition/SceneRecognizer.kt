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
        private const val REQ_FAST = 2
        private const val REQ_VS = 3
        private const val REQ_UNCERTAIN = 6
        private const val REQ_PORTRAIT_STOP = 4
        private const val MAX_HISTORY = 40
    }

    private var pixelBuf = IntArray(0)
    private var candScene = DebugScene.UNCERTAIN
    private var candCnt = 0
    private var confScene = DebugScene.UNCERTAIN
    private var portraitCnt = 0
    private var waitLobbyAfterResult = false
    private var lastResultMs = 0L
    private var pendingRes: DebugScene? = null
    private var resHoldStartMs = 0L
    private var logoGoneCnt = 0
    private var lastBlkKey = ""

    fun reset() {
        candScene = DebugScene.UNCERTAIN; candCnt = 0; confScene = DebugScene.UNCERTAIN; portraitCnt = 0
        waitLobbyAfterResult = false; lastResultMs = 0L; pendingRes = null; resHoldStartMs = 0L; logoGoneCnt = 0; lastBlkKey = ""
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) {
            portraitCnt++
            if (portraitCnt >= REQ_PORTRAIT_STOP && confScene != DebugScene.OUT_OF_GAME) {
                confScene = DebugScene.OUT_OF_GAME; candScene = DebugScene.OUT_OF_GAME; candCnt = REQ_FAST
                pendingRes = null; waitLobbyAfterResult = false
                recordAndNotify("ゲーム外(縦画面)→停止", 1f, "ゲーム外のため停止", "-", avgLuma, FeatureBreakdown(), context)
            } else {
                updateSnapshotOnly(DebugScene.UNCERTAIN, 0f, "縦画面 (${portraitCnt}/$REQ_PORTRAIT_STOP)", "-", avgLuma, FeatureBreakdown())
            }
            return
        }
        portraitCnt = 0
        if (avgLuma < 14f) {
            if (pendingRes != null) checkPendingResult(0f, 0f, avgLuma, "${w}x$h", FeatureBreakdown(), context)
            else updateState(DebugScene.UNCERTAIN, 0f, "暗転保留 (luma=${"%.1f".format(avgLuma)})", "${w}x$h", avgLuma, FeatureBreakdown(), context)
            return
        }

        val needed = w * h; if (pixelBuf.size != needed) pixelBuf = IntArray(needed)
        bitmap.getPixels(pixelBuf, 0, w, 0, 0, w, h)
        val a = detectActive(pixelBuf, w, h)
        val bStr = "frame=${w}x$h active=[${a.left}..${a.right}]"

        val tipBlack = darkRatio(pixelBuf, w, a, 0.08f, 0.92f, 0.942f, 0.995f, 65)
        val radar = evalRadar(pixelBuf, w, a); val gauge = evalGauge(pixelBuf, w, a)
        val timer = evalTimer(pixelBuf, w, a); val boost = evalBoost(pixelBuf, w, a)
        val bStrong = listOf(radar, gauge, timer, boost).count { it >= 0.40f }
        val hasCoreHud = (radar >= 0.35f && gauge >= 0.30f) || bStrong >= 3
        val hudRaw = (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f)
        val hudScore = if (!hasCoreHud && tipBlack >= 0.56f) (hudRaw * 0.4f) else hudRaw
        val stbyScore = if (hasCoreHud || tipBlack >= 0.56f) 0f else evalStandby(pixelBuf, w, a)
        val battleScore = maxOf(hudScore, stbyScore); val isStby = stbyScore > hudScore && stbyScore >= 0.48f

        val customScore = if (hasCoreHud) 0f else evalCustom(pixelBuf, w, a, avgLuma)

        val topY = evalLemon(pixelBuf, w, a, 0.13f, 0.33f, 0.015f, 0.10f)
        val brY = evalLemon(pixelBuf, w, a, 0.70f, 0.98f, 0.72f, 0.87f)
        val homeSoftY = evalSoftYellow(pixelBuf, w, a, 0.70f, 0.92f, 0.70f, 0.84f)
        val botMenu = evalBotMenu(pixelBuf, w, a)
        val topMenu = brightRatio(pixelBuf, w, a, 0.70f, 0.97f, 0.02f, 0.11f, 175)
        val svcOrange = evalOrangePill(pixelBuf, w, a, 0.04f, 0.19f, 0.08f, 0.16f)
        val homeScore = if (botMenu >= 0.25f && (homeSoftY >= 0.25f || svcOrange >= 0.25f)) {
            (homeSoftY * 0.40f + botMenu * 0.30f + maxOf(topMenu, svcOrange) * 0.30f).coerceIn(0f, 1f)
        } else 0f
        val stdLobby = maxOf(topY * 0.55f + brY * 0.45f, homeScore, topY * 0.65f + botMenu * 0.35f)
        val matchS = if (hasCoreHud) 0f else evalMatching(pixelBuf, w, a, topY, brY)
        val succS = if (hasCoreHud) 0f else evalMatchSuccess(pixelBuf, w, a)
        val lobbyHudPenalty = if (hasCoreHud) 0.65f else if (radar >= 0.30f && gauge >= 0.25f) hudScore * 0.40f else 0f
        val customPenalty = if (customScore >= 0.48f) 0.55f else 0f
        val lobbyScore = (maxOf(stdLobby, matchS, succS) - lobbyHudPenalty - customPenalty).coerceIn(0f, 1f)

        val bpScore = if (hasCoreHud) 0f else evalBanPick(pixelBuf, w, a, avgLuma)
        val vsScore = if (hasCoreHud) 0f else evalVsAndId(pixelBuf, w, a, tipBlack)
        val (vicS, defS, warmD, bandL) = if (hasCoreHud || hudScore >= 0.45f || stbyScore >= 0.46f || tipBlack >= 0.58f) listOf(0f, 0f, 0f, 0f) else evalResult(pixelBuf, w, a)

        val detail = "R=${pct(radar)} G=${pct(gauge)} tip=${pct(tipBlack)} hm=${pct(homeSoftY)} bm=${pct(botMenu)} cust=${pct(customScore)} w=${"%.1f".format(warmD)}"
        val bd = FeatureBreakdown(lobbyScore, customScore, bpScore, vsScore, 0f, battleScore, vicS, defS, detail)

        if (pendingRes != null) {
            checkPendingResult(vicS, defS, avgLuma, bStr, bd, context)
            return
        }

        val scores = listOf(DebugScene.BATTLE to battleScore, DebugScene.VICTORY to vicS, DebugScene.DEFEAT to defS, DebugScene.BAN_PICK to bpScore, DebugScene.VS to vsScore, DebugScene.CUSTOM_ROOM to customScore, DebugScene.LOBBY to lobbyScore).sortedByDescending { it.second }
        val top = scores[0]; val sec = scores[1]
        val minThr = when (top.first) {
            DebugScene.BATTLE -> if (isStby) 0.48f else 0.50f
            DebugScene.VICTORY, DebugScene.DEFEAT -> 0.74f
            DebugScene.BAN_PICK -> 0.52f
            DebugScene.VS -> 0.54f
            DebugScene.CUSTOM_ROOM -> 0.50f
            else -> 0.46f
        }
        val (raw, conf, reason) = when {
            top.first == DebugScene.BATTLE && (isStby || bStrong >= 2) && top.second >= minThr && top.second - sec.second >= 0.10f ->
                Triple(DebugScene.BATTLE, top.second, if (isStby) "対戦開始(STANDBY)" else "対戦HUD($bStrong/4)")
            top.first != DebugScene.BATTLE && top.second >= minThr && top.second - sec.second >= 0.10f ->
                Triple(top.first, top.second, "${top.first.label}一致")
            else -> Triple(DebugScene.UNCERTAIN, top.second, "保留 (1:${top.first.label}${pct(top.second)}% 2:${sec.first.label}${pct(sec.second)}%)")
        }
        updateState(raw, conf, reason, bStr, avgLuma, bd, context)
    }

    private fun checkPendingResult(vicS: Float, defS: Float, avgLuma: Float, bStr: String, bd: FeatureBreakdown, context: Context) {
        if (vicS < 0.38f && defS < 0.38f) logoGoneCnt++ else logoGoneCnt = 0
        val elapsed = System.currentTimeMillis() - resHoldStartMs
        if (logoGoneCnt >= 2 || elapsed >= 2300L) {
            val target = pendingRes!!; pendingRes = null; logoGoneCnt = 0
            confScene = target; candScene = target; candCnt = REQ_FAST
            waitLobbyAfterResult = true; lastResultMs = System.currentTimeMillis()
            recordAndNotify("${target.label} (ロゴ消去後再生)", 0.95f, "勝敗ロゴ消去で再生開始", bStr, avgLuma, bd, context)
        } else {
            updateSnapshotOnly(DebugScene.RESULT_HOLD, 0.9f, "勝敗ロゴ消去待ち (${elapsed}ms)", bStr, avgLuma, bd)
        }
    }

    private fun updateState(raw: DebugScene, conf: Float, reason: String, bStr: String, avgLuma: Float, bd: FeatureBreakdown, context: Context) {
        if (raw == candScene) candCnt++ else { candScene = raw; candCnt = 1 }
        val req = when (candScene) { DebugScene.UNCERTAIN -> REQ_UNCERTAIN; DebugScene.VS -> REQ_VS; else -> REQ_FAST }
        if (candCnt >= req && confScene != candScene) {
            val now = System.currentTimeMillis()
            val isRes = candScene == DebugScene.VICTORY || candScene == DebugScene.DEFEAT
            val blocked = (waitLobbyAfterResult && now - lastResultMs < 35_000L && (candScene == DebugScene.BATTLE || isRes))
            if (!blocked) {
                lastBlkKey = ""
                if (isRes) {
                    pendingRes = candScene; resHoldStartMs = now; logoGoneCnt = 0; confScene = DebugScene.RESULT_HOLD
                    recordAndNotify("勝敗ロゴ検知(${candScene.label})→停止", conf, "ロゴ検知でBGM停止(消去待ち)", bStr, avgLuma, bd, context)
                    return
                }
                if (candScene in setOf(DebugScene.LOBBY, DebugScene.CUSTOM_ROOM, DebugScene.BAN_PICK, DebugScene.VS)) waitLobbyAfterResult = false
                confScene = candScene
                recordAndNotify("${confScene.label} (${pct(conf)}% / $reason)", conf, reason, bStr, avgLuma, bd, context)
                return
            } else {
                val k = "${confScene.name}->${candScene.name}"
                if (lastBlkKey != k) { lastBlkKey = k; DiagLogger.logEvent(context, "RECOG", "遷移抑制:$k") }
            }
        }
        updateSnapshotOnly(raw, conf, reason, bStr, avgLuma, bd)
    }

    private fun recordAndNotify(msg: String, conf: Float, reason: String, bStr: String, luma: Float, bd: FeatureBreakdown, ctx: Context) {
        val line = "${SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())} $msg"
        DiagLogger.logEvent(ctx, "RECOG", line)
        onSceneConfirmed?.invoke(confScene)
        val req = if (confScene == DebugScene.VS) REQ_VS else REQ_FAST
        RecognitionStateHolder.updateSnapshot { cur ->
            cur.copy(stabilizedScene = confScene, rawScene = confScene, confidence = conf, consecutiveCount = req, requiredCount = req, reason = reason, activeBoundsText = bStr, avgLuma = luma, breakdown = bd, recentTransitions = (cur.recentTransitions + line).takeLast(MAX_HISTORY))
        }
    }

    private fun updateSnapshotOnly(raw: DebugScene, conf: Float, reason: String, bStr: String, luma: Float, bd: FeatureBreakdown) {
        val req = when (candScene) { DebugScene.UNCERTAIN -> REQ_UNCERTAIN; DebugScene.VS -> REQ_VS; else -> REQ_FAST }
        RecognitionStateHolder.updateSnapshot { cur -> cur.copy(stabilizedScene = confScene, rawScene = raw, confidence = conf, consecutiveCount = candCnt.coerceAtMost(req), requiredCount = req, reason = reason, activeBoundsText = bStr, avgLuma = luma, breakdown = bd) }
    }

    private fun detectActive(px: IntArray, w: Int, h: Int): Rect {
        val m = (w * 0.14f).toInt(); var l = 0; var r = w - 1
        for (x in 0 until m) { if (colL(px, w, h, x) >= 16f) { l = x; break }; l = x }
        for (x in w - 1 downTo (w - m)) { if (colL(px, w, h, x) >= 16f) { r = x; break }; r = x }
        return if (r - l < w / 2) Rect(0, 0, w, h) else Rect(l, 0, r + 1, h)
    }
    private fun colL(px: IntArray, w: Int, h: Int, x: Int): Float { var s = 0f; var c = 0; var y = h / 5; while (y < h * 4 / 5) { val p = px[y * w + x]; s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f; c++; y += 4 }; return if (c > 0) s / c else 0f }
    private fun evalRadar(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var gr = 0; var dk = 0; var ed = 0
        forEachS(a, 0.80f, 0.96f, 0.04f, 0.34f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3; if (g - r >= 16 && g - b >= 14 && g >= 60) gr++; if (l < 95) dk++; if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 24) ed++ }; t++ }
        return if (t == 0) 0f else (((gr.toFloat() / t - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.50f + ((dk.toFloat() / t - 0.12f) / 0.35f).coerceIn(0f, 1f) * 0.25f + ((ed.toFloat() / t - 0.06f) / 0.16f).coerceIn(0f, 1f) * 0.25f)
    }
    private fun evalGauge(px: IntArray, w: Int, a: Rect): Float {
        var tc = 0; var tg = 0; var td = 0; forEachS(a, 0.03f, 0.22f, 0.015f, 0.052f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (g - r >= 20 && g - b >= 10 && g >= 80) tg++; if ((r + g + b) / 3 < 75) td++; tc++ }
        var ec = 0; var er = 0; var ed = 0; forEachS(a, 0.03f, 0.22f, 0.055f, 0.095f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r - g >= 28 && r - b >= 18 && r >= 100) er++; if ((r + g + b) / 3 < 75) ed++; ec++ }
        var hc = 0; var hw = 0; forEachS(a, 0.06f, 0.22f, 0.11f, 0.17f) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= 205) hw++; hc++ }
        if (tc == 0 || ec == 0) return 0f
        val gp = ((tg.toFloat() / tc) / 0.12f).coerceIn(0f, 1f); val rp = ((er.toFloat() / ec) / 0.11f).coerceIn(0f, 1f)
        val fp = (((td + ed).toFloat() / (tc + ec) - 0.18f) / 0.35f).coerceIn(0f, 1f); val hp = if (hc > 0) ((hw.toFloat() / hc) / 0.18f).coerceIn(0f, 1f) else 0f
        return ((if (gp > 0.20f && rp > 0.20f) (gp + rp) / 2f else maxOf(gp, rp) * 0.65f) * 0.72f + fp * 0.15f + hp * 0.13f).coerceIn(0f, 1f)
    }
    private fun evalTimer(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var br = 0; var ed = 0
        forEachS(a, 0.45f, 0.55f, 0.01f, 0.09f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) br++; if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 35) ed++ }; t++ }
        return if (t == 0) 0f else (((br.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.45f + ((ed.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.55f)
    }
    private fun evalBoost(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var cw = 0; var dk = 0
        forEachS(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3; if ((b >= 170 && g >= 160) || l >= 200) cw++; if (l < 80) dk++; t++ }
        return if (t == 0) 0f else (((cw.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.6f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.4f)
    }
    private fun evalCustom(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        if (avgLuma < 85f) return 0f
        val ts = ((darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.092f, 80) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val bs = ((darkRatio(px, w, a, 0.05f, 0.65f, 0.87f, 0.985f, 85) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val btn = evalLemon(px, w, a, 0.71f, 0.97f, 0.87f, 0.985f)
        return if (ts > 0.35f && bs > 0.35f && btn > 0.28f) (ts * 0.30f + bs * 0.30f + btn * 0.40f) else 0f
    }
    private fun evalMatching(px: IntArray, w: Int, a: Rect, topY: Float, brY: Float): Float {
        val brD = darkRatio(px, w, a, 0.74f, 0.96f, 0.74f, 0.89f, 65); val tmD = darkRatio(px, w, a, 0.42f, 0.58f, 0.01f, 0.08f, 60)
        val mA = if (topY >= 0.45f && brY < 0.15f && brD >= 0.45f) (topY * 0.45f + ((brD - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.55f) else 0f
        val mB = if (tmD >= 0.55f && brY < 0.15f && evalLemon(px, w, a, 0.14f, 0.30f, 0.01f, 0.08f) >= 0.35f) 0.65f else 0f
        return maxOf(mA, mB)
    }
    private fun evalMatchSuccess(px: IntArray, w: Int, a: Rect): Float {
        val bs = minOf(((darkRatio(px, w, a, 0.05f, 0.22f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f), ((darkRatio(px, w, a, 0.78f, 0.95f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f))
        val btn = evalLemon(px, w, a, 0.33f, 0.76f, 0.69f, 0.79f)
        return if (bs >= 0.35f && btn >= 0.35f && darkRatio(px, w, a, 0.72f, 0.96f, 0.86f, 0.98f, 95) >= 0.25f) (bs * 0.45f + btn * 0.55f) else 0f
    }
    private fun evalBanPick(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        val gapL = 0.5f * (meanLuma(px, w, a, 0.24f, 0.35f, 0.005f, 0.07f) + meanLuma(px, w, a, 0.65f, 0.76f, 0.005f, 0.07f))
        if (gapL < 145f || avgLuma < 120f) return 0f
        val botD = darkRatio(px, w, a, 0.25f, 0.70f, 0.89f, 0.99f, 75)
        val midS = ((brightRatio(px, w, a, 0.34f, 0.66f, 0.24f, 0.82f, 195) - 0.14f) / 0.24f).coerceIn(0f, 1f)
        val chatS = ((brightRatio(px, w, a, 0.02f, 0.24f, 0.89f, 0.97f, 185) - 0.20f) / 0.35f).coerceIn(0f, 1f)
        val btnB = evalLemon(px, w, a, 0.73f, 0.97f, 0.89f, 0.98f) * 0.15f
        return if (botD >= 0.50f && midS >= 0.30f) (((gapL - 140f) / 45f).coerceIn(0f, 1f) * 0.30f + ((botD - 0.40f) / 0.45f).coerceIn(0f, 1f) * 0.25f + midS * 0.25f + chatS * 0.15f + btnB).coerceIn(0f, 1f) else 0f
    }
    private fun evalVsAndId(px: IntArray, w: Int, a: Rect, tipBlack: Float): Float {
        if (tipBlack < 0.50f) return 0f
        val tipOrange = evalOrangePill(px, w, a, 0.08f, 0.24f, 0.942f, 0.992f)
        val tipWhite = brightRatio(px, w, a, 0.20f, 0.82f, 0.945f, 0.992f, 155)
        if (tipOrange < 0.08f && tipWhite < 0.02f) return 0f
        val tipS = ((tipBlack - 0.35f) / 0.45f).coerceIn(0f, 1f)
        val lw = maxOf(meanRB(px, w, a, 0.35f, 0.47f, 0.14f, 0.82f), meanRB(px, w, a, 0.12f, 0.44f, 0.15f, 0.82f))
        val rc = maxOf(-meanRB(px, w, a, 0.53f, 0.65f, 0.14f, 0.82f), -meanRB(px, w, a, 0.56f, 0.88f, 0.15f, 0.82f))
        val sp = minOf(((lw - 12f) / 30f).coerceIn(0f, 1f), ((rc - 12f) / 30f).coerceIn(0f, 1f))
        val vsW = ((brightRatio(px, w, a, 0.44f, 0.56f, 0.36f, 0.58f, 200) - 0.10f) / 0.25f).coerceIn(0f, 1f)
        val vsMode = if (sp >= 0.25f || (sp >= 0.15f && vsW >= 0.40f)) (sp * 0.55f + tipS * 0.30f + vsW * 0.15f) else 0f
        val midGapD = darkRatio(px, w, a, 0.47f, 0.53f, 0.15f, 0.85f, 95)
        val cardHdr = darkRatio(px, w, a, 0.28f, 0.44f, 0.26f, 0.50f, 75)
        val idS = if (tipBlack >= 0.58f && (tipOrange >= 0.12f || tipWhite >= 0.04f) && midGapD >= 0.35f && cardHdr >= 0.25f) {
            (tipS * 0.45f + ((midGapD - 0.25f) / 0.45f).coerceIn(0f, 1f) * 0.30f + cardHdr * 0.25f).coerceIn(0f, 1f)
        } else 0f
        return maxOf(vsMode, idS)
    }
    private fun evalStandby(px: IntArray, w: Int, a: Rect): Float {
        val bd = minOf(darkRatio(px, w, a, 0.08f, 0.38f, 0.46f, 0.54f, 75), darkRatio(px, w, a, 0.62f, 0.92f, 0.46f, 0.54f, 75)); if (bd < 0.42f) return 0f
        val er = ((minOf(meanRB(px, w, a, 0.10f, 0.90f, 0.43f, 0.455f), meanRB(px, w, a, 0.10f, 0.90f, 0.545f, 0.57f)) - 10f) / 30f).coerceIn(0f, 1f)
        val cs = ((brightRatio(px, w, a, 0.44f, 0.56f, 0.40f, 0.60f, 190) - 0.04f) / 0.20f).coerceIn(0f, 1f)
        return if (er >= 0.18f && cs >= 0.20f) (((bd - 0.38f) / 0.40f).coerceIn(0f, 1f) * 0.45f + er * 0.30f + cs * 0.25f) else 0f
    }
    private fun evalResult(px: IntArray, w: Int, a: Rect): List<Float> {
        val wd = meanRB(px, w, a, 0.15f, 0.85f, 0.41f, 0.59f) - 0.5f * (meanRB(px, w, a, 0.15f, 0.85f, 0.15f, 0.28f) + meanRB(px, w, a, 0.15f, 0.85f, 0.72f, 0.85f))
        val sl = 0.5f * (meanLuma(px, w, a, 0.15f, 0.37f, 0.43f, 0.57f) + meanLuma(px, w, a, 0.63f, 0.85f, 0.43f, 0.57f))
        val sd = 0.5f * (darkRatio(px, w, a, 0.15f, 0.37f, 0.44f, 0.56f, 65) + darkRatio(px, w, a, 0.63f, 0.85f, 0.44f, 0.56f, 65))
        if (sl < 85f || sd >= 0.50f) return listOf(0f, 0f, wd, sl)
        var ct = 0; var wt = 0; var ce = 0; forEachS(a, 0.39f, 0.61f, 0.44f, 0.56f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 205) wt++; if (x + 1 < w) { val c2 = px[y * w + x + 1]; if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 45) ce++ }; ct++ }
        val csh = (if (ct > 0) ((wt.toFloat() / ct) / 0.22f).coerceIn(0f, 1f) else 0f) * 0.55f + (if (ct > 0) ((ce.toFloat() / ct) / 0.14f).coerceIn(0f, 1f) else 0f) * 0.45f
        var dt = 0; var gc = 0; var bc = 0; forEachS(a, 0.44f, 0.56f, 0.24f, 0.39f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 170 && g >= 120 && b <= 110 && (r - b) >= 65) gc++; if (b >= 145 && (b - r) >= 15) bc++; dt++ }
        val gs = if (dt > 0) ((gc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f) else 0f; val bs = if (dt > 0) ((bc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f) else 0f
        val vic = if (csh >= 0.40f && (wd >= 14f || (wd >= 8f && gs >= 0.55f))) (csh * 0.35f + ((wd - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + gs * 0.25f).coerceIn(0f, 1f) else 0f
        val def = if (csh >= 0.40f && (wd <= -14f || (wd <= -8f && bs >= 0.55f))) (csh * 0.35f + ((-wd - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + bs * 0.25f).coerceIn(0f, 1f) else 0f
        return listOf(vic, def, wd, sl)
    }
    private fun evalLemon(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float { var t = 0; var yc = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 175 && g >= 165 && b <= 95 && (r - b) >= 80 && abs(r - g) <= 45) yc++; t++ }; return if (t == 0) 0f else ((yc.toFloat() / t) / 0.22f).coerceIn(0f, 1f) }
    private fun evalSoftYellow(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float { var t = 0; var yc = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 150 && g >= 140 && b <= 135 && (r - b) >= 32 && abs(r - g) <= 45) yc++; t++ }; return if (t == 0) 0f else ((yc.toFloat() / t) / 0.12f).coerceIn(0f, 1f) }
    private fun evalOrangePill(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float { var t = 0; var oc = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 160 && (r - b) >= 60 && (r - g) >= 18) oc++; t++ }; return if (t == 0) 0f else ((oc.toFloat() / t) / 0.08f).coerceIn(0f, 1f) }
    private fun evalBotMenu(px: IntArray, w: Int, a: Rect): Float { var t = 0; var br = 0; var dk = 0; forEachS(a, 0.52f, 0.96f, 0.89f, 0.985f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) br++ else if (l < 85) dk++; t++ }; return if (t == 0) 0f else (((br.toFloat() / t) / 0.16f).coerceIn(0f, 1f) * 0.5f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.5f) }
    private fun meanRB(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float { var s = 0f; var c = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; s += ((p shr 16) and 0xFF) - (p and 0xFF); c++ }; return if (c > 0) s / c else 0f }
    private fun meanLuma(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float { var s = 0f; var c = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f; c++ }; return if (c > 0) s / c else 0f }
    private fun darkRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float, thr: Int): Float { var t = 0; var d = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 < thr) d++; t++ }; return if (t > 0) d.toFloat() / t else 0f }
    private fun brightRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float, thr: Int): Float { var t = 0; var b = 0; forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 >= thr) b++; t++ }; return if (t > 0) b.toFloat() / t else 0f }
    private inline fun forEachS(a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, block: (Int, Int) -> Unit) {
        val x0 = (a.left + (a.width() * rx0).toInt()).coerceIn(a.left, a.right - 1); val x1 = (a.left + (a.width() * rx1).toInt()).coerceIn(x0 + 1, a.right)
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1); val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        var y = y0; while (y < y1) { var x = x0; while (x < x1) { block(x, y); x += 2 }; y += 2 }
    }
    private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
}
// === END_OF_FILE ===
