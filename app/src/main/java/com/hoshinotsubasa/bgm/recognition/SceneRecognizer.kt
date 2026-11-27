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
        candidateScene = DebugScene.UNCERTAIN
        candidateCount = 0
        confirmedScene = DebugScene.UNCERTAIN
        awaitingLobbyAfterResult = false
        lastResultTimeMs = 0L
        lastBlockedKey = ""
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) { updateState(DebugScene.UNCERTAIN, 0f, "縦画面のため保留 ($w x $h)", "-", avgLuma, FeatureBreakdown(), context); return }
        if (avgLuma < 14f) { updateState(DebugScene.UNCERTAIN, 0f, "暗転・黒画面のため保留 (luma=${"%.1f".format(avgLuma)})", "${w}x$h", avgLuma, FeatureBreakdown(), context); return }

        val needed = w * h
        if (pixelBuf.size != needed) pixelBuf = IntArray(needed)
        bitmap.getPixels(pixelBuf, 0, w, 0, 0, w, h)

        val active = detectActiveArea(pixelBuf, w, h)
        val boundsStr = "frame=${w}x$h active=[${active.left}..${active.right}]"

        val radar = evalRadar(pixelBuf, w, active)
        val gauge = evalTeamEnemyGauge(pixelBuf, w, active)
        val timer = evalTopTimer(pixelBuf, w, active)
        val boost = evalBottomBoost(pixelBuf, w, active)
        val battleStrong = listOf(radar, gauge, timer, boost).count { it >= 0.40f }
        val hasCoreHud = (radar >= 0.35f && gauge >= 0.30f) || battleStrong >= 3
        val hudScore = (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f)

        val standbyScore = if (hasCoreHud) 0f else evalBattleStartStandby(pixelBuf, w, active)
        val battleScore = maxOf(hudScore, standbyScore)
        val isBattleStart = standbyScore > hudScore && standbyScore >= 0.54f

        val topYellow = evalLemonYellowRatio(pixelBuf, w, active, 0.13f, 0.33f, 0.015f, 0.10f)
        val brYellow = evalLemonYellowRatio(pixelBuf, w, active, 0.70f, 0.98f, 0.72f, 0.94f)
        val bottomMenu = evalLobbyBottomMenu(pixelBuf, w, active)
        val stdLobby = maxOf(topYellow * 0.55f + brYellow * 0.45f, brYellow * 0.65f + bottomMenu * 0.35f, topYellow * 0.65f + bottomMenu * 0.35f)
        val matchingScore = if (hasCoreHud) 0f else evalMatching(pixelBuf, w, active, topYellow, brYellow)
        val matchSuccessScore = if (hasCoreHud) 0f else evalMatchSuccess(pixelBuf, w, active)
        val lobbyScore = (maxOf(stdLobby, matchingScore, matchSuccessScore) - if (hasCoreHud) 0.6f else hudScore * 0.45f).coerceIn(0f, 1f)

        val customRoomScore = if (hasCoreHud) 0f else evalCustomRoom(pixelBuf, w, active)
        val banPickScore = if (hasCoreHud) 0f else evalBanPick(pixelBuf, w, active, avgLuma)
        val vsScore = if (hasCoreHud) 0f else evalVsScreen(pixelBuf, w, active)
        val loadingSilentScore = if (hasCoreHud || vsScore >= 0.48f) 0f else evalLoadingId(pixelBuf, w, active)

        val (victoryScore, defeatScore, warmDelta, bandLuma) =
            if (hasCoreHud || hudScore >= 0.45f || standbyScore >= 0.48f) listOf(0f, 0f, 0f, 0f)
            else evalResultVictoryDefeat(pixelBuf, w, active)

        val detail = "R=${pct(radar)} G=${pct(gauge)} T=${pct(timer)} B=${pct(boost)} stby=${pct(standbyScore)} | bandL=${"%.0f".format(bandLuma)} w=${"%.1f".format(warmDelta)}"
        val bd = FeatureBreakdown(lobbyScore, customRoomScore, banPickScore, vsScore, loadingSilentScore, battleScore, victoryScore, defeatScore, detail)

        val scores = listOf(
            DebugScene.BATTLE to battleScore, DebugScene.VICTORY to victoryScore, DebugScene.DEFEAT to defeatScore,
            DebugScene.BAN_PICK to banPickScore, DebugScene.VS to vsScore, DebugScene.LOADING_SILENT to loadingSilentScore,
            DebugScene.CUSTOM_ROOM to customRoomScore, DebugScene.LOBBY to lobbyScore
        ).sortedByDescending { it.second }

        val top = scores[0]; val second = scores[1]
        val minThr = when (top.first) {
            DebugScene.BATTLE -> if (isBattleStart) 0.56f else 0.50f
            DebugScene.VICTORY, DebugScene.DEFEAT -> 0.74f
            DebugScene.BAN_PICK, DebugScene.VS -> 0.55f
            DebugScene.LOADING_SILENT -> 0.56f
            DebugScene.CUSTOM_ROOM -> 0.52f
            else -> 0.50f
        }

        val (raw, conf, reason) = when {
            top.first == DebugScene.BATTLE && (isBattleStart || battleStrong >= 2) && top.second >= minThr && top.second - second.second >= 0.12f ->
                Triple(DebugScene.BATTLE, top.second, if (isBattleStart) "対戦開始(STANDBY)一致" else "対戦HUD一致 ($battleStrong/4)")
            top.first != DebugScene.BATTLE && top.second >= minThr && top.second - second.second >= 0.12f -> {
                val tag = if (top.first == DebugScene.LOBBY && matchSuccessScore >= maxOf(stdLobby, matchingScore)) "ロビー(マッチ成功)一致"
                else if (top.first == DebugScene.LOBBY && matchingScore > stdLobby) "ロビー(マッチ中)一致"
                else "${top.first.label}特徴一致"
                Triple(top.first, top.second, tag)
            }
            else -> Triple(DebugScene.UNCERTAIN, top.second, "保留 (1位:${top.first.label}${pct(top.second)}% 2位:${second.first.label}${pct(second.second)}%)")
        }
        updateState(raw, conf, reason, boundsStr, avgLuma, bd, context)
    }

    private fun updateState(raw: DebugScene, conf: Float, reason: String, boundsStr: String, avgLuma: Float, bd: FeatureBreakdown, context: Context) {
        if (raw == candidateScene) candidateCount++ else { candidateScene = raw; candidateCount = 1 }
        val required = when (candidateScene) {
            DebugScene.VICTORY, DebugScene.DEFEAT -> REQUIRED_RESULT
            DebugScene.UNCERTAIN -> REQUIRED_UNCERTAIN
            else -> REQUIRED_NORMAL
        }
        var transitioned: String? = null
        if (candidateCount >= required && confirmedScene != candidateScene) {
            val nowMs = System.currentTimeMillis()
            if (isTransitionAllowed(confirmedScene, candidateScene, nowMs)) {
                lastBlockedKey = ""
                val prev = confirmedScene; confirmedScene = candidateScene
                if (confirmedScene == DebugScene.VICTORY || confirmedScene == DebugScene.DEFEAT) {
                    awaitingLobbyAfterResult = true; lastResultTimeMs = nowMs
                } else if (confirmedScene == DebugScene.LOBBY || confirmedScene == DebugScene.CUSTOM_ROOM || confirmedScene == DebugScene.BAN_PICK || confirmedScene == DebugScene.VS) {
                    awaitingLobbyAfterResult = false
                }
                val ts = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
                val line = "$ts ${prev.label} → ${confirmedScene.label} (${pct(conf)}% / $reason)"
                transitioned = line
                DiagLogger.logEvent(context, "RECOG", line)
                onSceneConfirmed?.invoke(confirmedScene)
            } else {
                val key = "${confirmedScene.name}->${candidateScene.name}"
                if (lastBlockedKey != key) {
                    lastBlockedKey = key
                    DiagLogger.logEvent(context, "RECOG", "遷移ガードで抑制: ${confirmedScene.label} → ${candidateScene.label}")
                }
            }
        }
        RecognitionStateHolder.updateSnapshot { cur ->
            val nextHist = if (transitioned != null) (cur.recentTransitions + transitioned).takeLast(MAX_HISTORY) else cur.recentTransitions
            cur.copy(stabilizedScene = confirmedScene, rawScene = raw, confidence = conf, consecutiveCount = candidateCount.coerceAtMost(required), requiredCount = required, reason = reason, activeBoundsText = boundsStr, avgLuma = avgLuma, breakdown = bd, recentTransitions = nextHist)
        }
    }

    private fun isTransitionAllowed(from: DebugScene, to: DebugScene, nowMs: Long): Boolean {
        if (to == DebugScene.BATTLE && awaitingLobbyAfterResult && (nowMs - lastResultTimeMs < 35_000L)) return false
        if (from == DebugScene.BATTLE && to == DebugScene.LOADING_SILENT) return false
        return true
    }

    private fun detectActiveArea(px: IntArray, w: Int, h: Int): Rect {
        val maxTrimX = (w * 0.14f).toInt(); var left = 0
        for (x in 0 until maxTrimX) { if (colMeanLuma(px, w, h, x) >= 16f) { left = x; break }; left = x }
        var right = w - 1
        for (x in w - 1 downTo (w - maxTrimX)) { if (colMeanLuma(px, w, h, x) >= 16f) { right = x; break }; right = x }
        return if (right - left < w / 2) Rect(0, 0, w, h) else Rect(left, 0, right + 1, h)
    }
    private fun colMeanLuma(px: IntArray, w: Int, h: Int, x: Int): Float {
        var sum = 0f; var cnt = 0; var y = h / 5
        while (y < h * 4 / 5) { val c = px[y * w + x]; sum += (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f; cnt++; y += 4 }
        return if (cnt > 0) sum / cnt else 0f
    }
    private fun evalRadar(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var green = 0; var dark = 0; var edge = 0
        forEachSample(a, 0.80f, 0.96f, 0.04f, 0.34f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3
            if (g - r >= 16 && g - b >= 14 && g >= 60) green++; if (l < 95) dark++
            if (x + 1 < w) { val c2 = px[y * w + x + 1]; val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3; if (abs(l - l2) >= 24) edge++ }
            total++
        }
        return if (total == 0) 0f else (((green.toFloat() / total - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.50f + ((dark.toFloat() / total - 0.12f) / 0.35f).coerceIn(0f, 1f) * 0.25f + ((edge.toFloat() / total - 0.06f) / 0.16f).coerceIn(0f, 1f) * 0.25f)
    }
    private fun evalTeamEnemyGauge(px: IntArray, w: Int, a: Rect): Float {
        var tCnt = 0; var tGreen = 0; var tDark = 0
        forEachSample(a, 0.03f, 0.22f, 0.015f, 0.052f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (g - r >= 20 && g - b >= 10 && g >= 80) tGreen++; if ((r + g + b) / 3 < 75) tDark++; tCnt++ }
        var eCnt = 0; var eRed = 0; var eDark = 0
        forEachSample(a, 0.03f, 0.22f, 0.055f, 0.095f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r - g >= 28 && r - b >= 18 && r >= 100) eRed++; if ((r + g + b) / 3 < 75) eDark++; eCnt++ }
        var hpCnt = 0; var hpWhite = 0
        forEachSample(a, 0.06f, 0.22f, 0.11f, 0.17f) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= 205) hpWhite++; hpCnt++ }
        if (tCnt == 0 || eCnt == 0) return 0f
        val gP = ((tGreen.toFloat() / tCnt) / 0.12f).coerceIn(0f, 1f); val rP = ((eRed.toFloat() / eCnt) / 0.11f).coerceIn(0f, 1f)
        val fP = (((tDark + eDark).toFloat() / (tCnt + eCnt) - 0.18f) / 0.35f).coerceIn(0f, 1f)
        val hP = if (hpCnt > 0) ((hpWhite.toFloat() / hpCnt) / 0.18f).coerceIn(0f, 1f) else 0f
        return ((if (gP > 0.20f && rP > 0.20f) (gP + rP) / 2f else maxOf(gP, rP) * 0.65f) * 0.72f + fP * 0.15f + hP * 0.13f).coerceIn(0f, 1f)
    }
    private fun evalTopTimer(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var bright = 0; var edge = 0
        forEachSample(a, 0.45f, 0.55f, 0.01f, 0.09f) { x, y ->
            val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) bright++
            if (x + 1 < w) { val c2 = px[y * w + x + 1]; val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3; if (abs(l - l2) >= 35) edge++ }
            total++
        }
        return if (total == 0) 0f else (((bright.toFloat() / total) / 0.18f).coerceIn(0f, 1f) * 0.45f + ((edge.toFloat() / total) / 0.18f).coerceIn(0f, 1f) * 0.55f)
    }
    private fun evalBottomBoost(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var cyanOrWhite = 0; var dark = 0
        forEachSample(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3; if ((b >= 170 && g >= 160) || l >= 200) cyanOrWhite++; if (l < 80) dark++; total++ }
        return if (total == 0) 0f else (((cyanOrWhite.toFloat() / total) / 0.18f).coerceIn(0f, 1f) * 0.6f + ((dark.toFloat() / total) / 0.25f).coerceIn(0f, 1f) * 0.4f)
    }
    private fun evalCustomRoom(px: IntArray, w: Int, a: Rect): Float {
        val tS = ((darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.092f, 80) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val bS = ((darkRatio(px, w, a, 0.05f, 0.65f, 0.87f, 0.985f, 85) - 0.35f) / 0.40f).coerceIn(0f, 1f)
        val btn = evalLemonYellowRatio(px, w, a, 0.71f, 0.97f, 0.87f, 0.98f)
        return if (tS > 0.3f && bS > 0.3f && btn > 0.3f) (tS * 0.30f + bS * 0.30f + btn * 0.40f) else 0f
    }
    private fun evalMatching(px: IntArray, w: Int, a: Rect, topYellow: Float, brYellow: Float): Float {
        val brDark = darkRatio(px, w, a, 0.74f, 0.96f, 0.74f, 0.89f, 65)
        val topMidDark = darkRatio(px, w, a, 0.42f, 0.58f, 0.01f, 0.08f, 60)
        val mA = if (topYellow >= 0.45f && brYellow < 0.15f && brDark >= 0.45f) (topYellow * 0.45f + ((brDark - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.55f) else 0f
        val mB = if (topMidDark >= 0.55f && brYellow < 0.15f && evalLemonYellowRatio(px, w, a, 0.14f, 0.30f, 0.01f, 0.08f) >= 0.35f) 0.65f else 0f
        return maxOf(mA, mB)
    }
    private fun evalMatchSuccess(px: IntArray, w: Int, a: Rect): Float {
        val bS = minOf(((darkRatio(px, w, a, 0.05f, 0.22f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f), ((darkRatio(px, w, a, 0.78f, 0.95f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f))
        val btn = evalLemonYellowRatio(px, w, a, 0.33f, 0.76f, 0.69f, 0.79f)
        return if (bS >= 0.35f && btn >= 0.35f && darkRatio(px, w, a, 0.72f, 0.96f, 0.86f, 0.98f, 95) >= 0.25f) (bS * 0.45f + btn * 0.55f) else 0f
    }
    private fun evalBanPick(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        // 相手待ち中に右下黄色ボタンが消えるため、上部すき間白灰 + 中央白枠 + 下部黒帯(左下白チャットボタン)で判定
        val gapLuma = 0.5f * (meanLuma(px, w, a, 0.24f, 0.35f, 0.005f, 0.07f) + meanLuma(px, w, a, 0.65f, 0.76f, 0.005f, 0.07f))
        if (gapLuma < 145f || avgLuma < 120f) return 0f
        val botD = darkRatio(px, w, a, 0.25f, 0.70f, 0.89f, 0.99f, 75)
        val centerWhite = brightRatio(px, w, a, 0.34f, 0.66f, 0.24f, 0.82f, 195)
        val leftWhiteBtn = brightRatio(px, w, a, 0.02f, 0.24f, 0.89f, 0.97f, 185)
        val btnBonus = evalLemonYellowRatio(px, w, a, 0.73f, 0.97f, 0.89f, 0.98f) * 0.15f
        val topS = ((gapLuma - 140f) / 45f).coerceIn(0f, 1f)
        val botS = ((botD - 0.40f) / 0.45f).coerceIn(0f, 1f)
        val midS = ((centerWhite - 0.14f) / 0.24f).coerceIn(0f, 1f)
        val chatS = ((leftWhiteBtn - 0.20f) / 0.35f).coerceIn(0f, 1f)
        return if (botD >= 0.50f && midS >= 0.30f) (topS * 0.30f + botS * 0.25f + midS * 0.25f + chatS * 0.15f + btnBonus).coerceIn(0f, 1f) else 0f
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
        val cS = minOf(((darkRatio(px, w, a, 0.14f, 0.44f, 0.25f, 0.78f, 95) - 0.30f) / 0.45f).coerceIn(0f, 1f), ((darkRatio(px, w, a, 0.56f, 0.86f, 0.25f, 0.78f, 95) - 0.30f) / 0.45f).coerceIn(0f, 1f))
        return if (cS >= 0.35f) (cS * 0.60f + ((tipB - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.40f) else 0f
    }
    private fun evalBattleStartStandby(px: IntArray, w: Int, a: Rect): Float {
        val bandD = minOf(darkRatio(px, w, a, 0.08f, 0.38f, 0.46f, 0.54f, 68), darkRatio(px, w, a, 0.62f, 0.92f, 0.46f, 0.54f, 68)); if (bandD < 0.52f) return 0f
        val edgeR = ((minOf(meanRB(px, w, a, 0.10f, 0.90f, 0.43f, 0.455f), meanRB(px, w, a, 0.10f, 0.90f, 0.545f, 0.57f)) - 12f) / 35f).coerceIn(0f, 1f)
        val cS = ((brightRatio(px, w, a, 0.44f, 0.56f, 0.40f, 0.60f, 195) - 0.05f) / 0.22f).coerceIn(0f, 1f)
        return if (edgeR >= 0.20f && cS >= 0.25f) (((bandD - 0.45f) / 0.40f).coerceIn(0f, 1f) * 0.45f + edgeR * 0.30f + cS * 0.25f) else 0f
    }
    private fun evalResultVictoryDefeat(px: IntArray, w: Int, a: Rect): List<Float> {
        val warmDelta = meanRB(px, w, a, 0.15f, 0.85f, 0.41f, 0.59f) - 0.5f * (meanRB(px, w, a, 0.15f, 0.85f, 0.15f, 0.28f) + meanRB(px, w, a, 0.15f, 0.85f, 0.72f, 0.85f))
        val sideL = 0.5f * (meanLuma(px, w, a, 0.15f, 0.37f, 0.43f, 0.57f) + meanLuma(px, w, a, 0.63f, 0.85f, 0.43f, 0.57f))
        val sideD = 0.5f * (darkRatio(px, w, a, 0.15f, 0.37f, 0.44f, 0.56f, 65) + darkRatio(px, w, a, 0.63f, 0.85f, 0.44f, 0.56f, 65))
        if (sideL < 85f || sideD >= 0.50f) return listOf(0f, 0f, warmDelta, sideL)
        var cTot = 0; var wTxt = 0; var cEd = 0
        forEachSample(a, 0.39f, 0.61f, 0.44f, 0.56f) { x, y ->
            val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 205) wTxt++
            if (x + 1 < w) { val c2 = px[y * w + x + 1]; val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3; if (abs(l - l2) >= 45) cEd++ }
            cTot++
        }
        val cSh = (if (cTot > 0) ((wTxt.toFloat() / cTot) / 0.22f).coerceIn(0f, 1f) else 0f) * 0.55f + (if (cTot > 0) ((cEd.toFloat() / cTot) / 0.14f).coerceIn(0f, 1f) else 0f) * 0.45f
        var dTot = 0; var gC = 0; var bC = 0
        forEachSample(a, 0.44f, 0.56f, 0.24f, 0.39f) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 170 && g >= 120 && b <= 110 && (r - b) >= 65) gC++; if (b >= 145 && (b - r) >= 15) bC++; dTot++ }
        val gS = if (dTot > 0) ((gC.toFloat() / dTot) / 0.16f).coerceIn(0f, 1f) else 0f; val bS = if (dTot > 0) ((bC.toFloat() / dTot) / 0.16f).coerceIn(0f, 1f) else 0f
        val vic = if (cSh >= 0.40f && (warmDelta >= 14f || (warmDelta >= 8f && gS >= 0.55f))) (cSh * 0.35f + ((warmDelta - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + gS * 0.25f).coerceIn(0f, 1f) else 0f
        val def = if (cSh >= 0.40f && (warmDelta <= -14f || (warmDelta <= -8f && bS >= 0.55f))) (cSh * 0.35f + ((-warmDelta - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + bS * 0.25f).coerceIn(0f, 1f) else 0f
        return listOf(vic, def, warmDelta, sideL)
    }
    private fun evalLemonYellowRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var yC = 0
        forEachSample(a, x0, x1, y0, y1) { x, y -> val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 175 && g >= 165 && b <= 95 && (r - b) >= 80 && abs(r - g) <= 45) yC++; t++ }
        return if (t == 0) 0f else ((yC.toFloat() / t) / 0.22f).coerceIn(0f, 1f)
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
