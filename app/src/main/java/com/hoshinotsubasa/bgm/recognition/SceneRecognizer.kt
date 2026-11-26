package com.hoshinotsubasa.bgm.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class SceneRecognizer {
    companion object {
        private const val REQUIRED_NORMAL = 3
        private const val REQUIRED_SHORT = 2
        private const val REQUIRED_UNCERTAIN = 5
        private const val MAX_HISTORY = 40
    }

    private var pixelBuf = IntArray(0)
    private var candidateScene = DebugScene.UNCERTAIN
    private var candidateCount = 0
    private var confirmedScene = DebugScene.UNCERTAIN

    fun reset() {
        candidateScene = DebugScene.UNCERTAIN
        candidateCount = 0
        confirmedScene = DebugScene.UNCERTAIN
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) {
            updateState(DebugScene.UNCERTAIN, 0f, "縦画面のため保留 ($w x $h)", "-", avgLuma, FeatureBreakdown(), context)
            return
        }
        if (avgLuma < 14f) {
            updateState(DebugScene.UNCERTAIN, 0f, "暗転・黒画面のため保留 (luma=${"%.1f".format(avgLuma)})", "${w}x$h", avgLuma, FeatureBreakdown(), context)
            return
        }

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
        val hasCoreHud = (radar >= 0.33f && gauge >= 0.28f) || battleStrong >= 3
        val battleScore = (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f)

        val topYellow = evalLemonYellowRatio(pixelBuf, w, active, 0.13f, 0.33f, 0.015f, 0.10f)
        val brYellow = evalLemonYellowRatio(pixelBuf, w, active, 0.70f, 0.98f, 0.72f, 0.94f)
        val bottomMenu = evalLobbyBottomMenu(pixelBuf, w, active)
        val lobbyRaw = maxOf(topYellow * 0.55f + brYellow * 0.45f, brYellow * 0.65f + bottomMenu * 0.35f, topYellow * 0.65f + bottomMenu * 0.35f)
        val lobbyScore = (lobbyRaw - if (hasCoreHud) 0.6f else battleScore * 0.45f).coerceIn(0f, 1f)

        val customRoomScore = if (hasCoreHud) 0f else evalCustomRoom(pixelBuf, w, active)
        val matchingScore = if (hasCoreHud) 0f else evalMatching(pixelBuf, w, active, topYellow, brYellow)
        val matchSuccessScore = if (hasCoreHud) 0f else evalMatchSuccess(pixelBuf, w, active)
        val banPickScore = if (hasCoreHud) 0f else evalBanPick(pixelBuf, w, active, avgLuma)
        val vsScore = if (hasCoreHud) 0f else evalVsScreen(pixelBuf, w, active)
        val loadingIdScore = if (hasCoreHud || vsScore >= 0.48f) 0f else evalLoadingId(pixelBuf, w, active)
        val battleStartScore = if (hasCoreHud) 0f else evalBattleStartStandby(pixelBuf, w, active)

        val (victoryScore, defeatScore, warmDelta, bandLuma) =
            if (hasCoreHud || battleScore >= 0.45f || battleStartScore >= 0.48f) {
                listOf(0f, 0f, 0f, 0f)
            } else {
                evalResultVictoryDefeat(pixelBuf, w, active)
            }

        val detail = "R=${pct(radar)} G=${pct(gauge)} T=${pct(timer)} B=${pct(boost)} | bandL=${"%.0f".format(bandLuma)} w=${"%.1f".format(warmDelta)}"
        val bd = FeatureBreakdown(
            lobbyScore = lobbyScore, customRoomScore = customRoomScore,
            matchingScore = matchingScore, matchSuccessScore = matchSuccessScore,
            banPickScore = banPickScore, vsScore = vsScore,
            loadingIdScore = loadingIdScore, battleStartScore = battleStartScore,
            battleScore = battleScore, victoryScore = victoryScore, defeatScore = defeatScore,
            detailText = detail
        )

        val scores = listOf(
            DebugScene.BATTLE to battleScore,
            DebugScene.VICTORY to victoryScore,
            DebugScene.DEFEAT to defeatScore,
            DebugScene.BATTLE_START to battleStartScore,
            DebugScene.MATCH_SUCCESS to matchSuccessScore,
            DebugScene.BAN_PICK to banPickScore,
            DebugScene.VS to vsScore,
            DebugScene.LOADING_ID to loadingIdScore,
            DebugScene.CUSTOM_ROOM to customRoomScore,
            DebugScene.MATCHING to matchingScore,
            DebugScene.LOBBY to lobbyScore
        ).sortedByDescending { it.second }

        val top = scores[0]; val second = scores[1]
        val minThr = when (top.first) {
            DebugScene.BATTLE -> 0.45f
            DebugScene.LOBBY -> 0.48f
            DebugScene.CUSTOM_ROOM, DebugScene.MATCHING -> 0.50f
            else -> 0.54f
        }

        val (raw, conf, reason) = when {
            top.first == DebugScene.BATTLE && battleStrong >= 2 && top.second >= minThr && top.second - second.second >= 0.10f ->
                Triple(DebugScene.BATTLE, top.second, "対戦HUD一致 ($battleStrong/4)")
            top.first != DebugScene.BATTLE && top.second >= minThr && top.second - second.second >= 0.10f ->
                Triple(top.first, top.second, "${top.first.label}特徴一致")
            else ->
                Triple(DebugScene.UNCERTAIN, top.second, "保留 (1位:${top.first.label}${pct(top.second)}% 2位:${second.first.label}${pct(second.second)}%)")
        }
        updateState(raw, conf, reason, boundsStr, avgLuma, bd, context)
    }

    private fun updateState(raw: DebugScene, conf: Float, reason: String, boundsStr: String, avgLuma: Float, bd: FeatureBreakdown, context: Context) {
        if (raw == candidateScene) candidateCount++ else { candidateScene = raw; candidateCount = 1 }
        val required = when (candidateScene) {
            DebugScene.VICTORY, DebugScene.DEFEAT, DebugScene.MATCH_SUCCESS, DebugScene.BATTLE_START -> REQUIRED_SHORT
            DebugScene.UNCERTAIN -> REQUIRED_UNCERTAIN
            else -> REQUIRED_NORMAL
        }
        var transitioned: String? = null
        if (candidateCount >= required && confirmedScene != candidateScene) {
            val prev = confirmedScene; confirmedScene = candidateScene
            val ts = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
            val line = "$ts ${prev.label} → ${confirmedScene.label} (${pct(conf)}% / $reason)"
            transitioned = line
            DiagLogger.logEvent(context, "RECOG", line)
        }
        RecognitionStateHolder.updateSnapshot { cur ->
            val nextHist = if (transitioned != null) (cur.recentTransitions + transitioned).takeLast(MAX_HISTORY) else cur.recentTransitions
            cur.copy(stabilizedScene = confirmedScene, rawScene = raw, confidence = conf, consecutiveCount = candidateCount.coerceAtMost(required), requiredCount = required, reason = reason, activeBoundsText = boundsStr, avgLuma = avgLuma, breakdown = bd, recentTransitions = nextHist)
        }
    }

    private fun detectActiveArea(px: IntArray, w: Int, h: Int): Rect {
        val maxTrimX = (w * 0.14f).toInt()
        var left = 0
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
        if (total == 0) return 0f
        return (((green.toFloat() / total - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.50f + ((dark.toFloat() / total - 0.12f) / 0.35f).coerceIn(0f, 1f) * 0.25f + ((edge.toFloat() / total - 0.06f) / 0.16f).coerceIn(0f, 1f) * 0.25f)
    }

    private fun evalTeamEnemyGauge(px: IntArray, w: Int, a: Rect): Float {
        var tCnt = 0; var tGreen = 0; var tDark = 0
        forEachSample(a, 0.03f, 0.22f, 0.015f, 0.052f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (g - r >= 20 && g - b >= 10 && g >= 80) tGreen++; if ((r + g + b) / 3 < 75) tDark++; tCnt++
        }
        var eCnt = 0; var eRed = 0; var eDark = 0
        forEachSample(a, 0.03f, 0.22f, 0.055f, 0.095f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r - g >= 28 && r - b >= 18 && r >= 100) eRed++; if ((r + g + b) / 3 < 75) eDark++; eCnt++
        }
        var hpCnt = 0; var hpWhite = 0
        forEachSample(a, 0.06f, 0.22f, 0.11f, 0.17f) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= 205) hpWhite++; hpCnt++ }
        if (tCnt == 0 || eCnt == 0) return 0f
        val gPart = ((tGreen.toFloat() / tCnt) / 0.12f).coerceIn(0f, 1f)
        val rPart = ((eRed.toFloat() / eCnt) / 0.11f).coerceIn(0f, 1f)
        val framePart = (((tDark + eDark).toFloat() / (tCnt + eCnt) - 0.18f) / 0.35f).coerceIn(0f, 1f)
        val hpPart = if (hpCnt > 0) ((hpWhite.toFloat() / hpCnt) / 0.18f).coerceIn(0f, 1f) else 0f
        val colorCombo = if (gPart > 0.20f && rPart > 0.20f) (gPart + rPart) / 2f else maxOf(gPart, rPart) * 0.65f
        return (colorCombo * 0.72f + framePart * 0.15f + hpPart * 0.13f).coerceIn(0f, 1f)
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
        forEachSample(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; val l = (r + g + b) / 3
            if ((b >= 170 && g >= 160) || l >= 200) cyanOrWhite++; if (l < 80) dark++; total++
        }
        return if (total == 0) 0f else (((cyanOrWhite.toFloat() / total) / 0.18f).coerceIn(0f, 1f) * 0.6f + ((dark.toFloat() / total) / 0.25f).coerceIn(0f, 1f) * 0.4f)
    }

    private fun evalCustomRoom(px: IntArray, w: Int, a: Rect): Float {
        val topDark = darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.092f, 80)
        val botDark = darkRatio(px, w, a, 0.05f, 0.65f, 0.87f, 0.985f, 85)
        val btnYellow = evalLemonYellowRatio(px, w, a, 0.71f, 0.97f, 0.87f, 0.98f)
        val tS = ((topDark - 0.35f) / 0.40f).coerceIn(0f, 1f); val bS = ((botDark - 0.35f) / 0.40f).coerceIn(0f, 1f)
        return if (tS > 0.3f && bS > 0.3f && btnYellow > 0.3f) (tS * 0.30f + bS * 0.30f + btnYellow * 0.40f) else 0f
    }

    private fun evalMatching(px: IntArray, w: Int, a: Rect, topYellow: Float, brYellow: Float): Float {
        // 待機画面で右下黄色が消え暗いタイマー枠(73..97%, 74..90%)が出る + 上部黄色タブあり、または上部中央黒タイマーバー(42..58%, 1..8%)
        val brDark = darkRatio(px, w, a, 0.74f, 0.96f, 0.74f, 0.89f, 65)
        val topMidDark = darkRatio(px, w, a, 0.42f, 0.58f, 0.01f, 0.08f, 60)
        val modeA = if (topYellow >= 0.45f && brYellow < 0.15f && brDark >= 0.45f) (topYellow * 0.45f + ((brDark - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.55f) else 0f
        val modeB = if (topMidDark >= 0.55f && brYellow < 0.15f && evalLemonYellowRatio(px, w, a, 0.14f, 0.30f, 0.01f, 0.08f) >= 0.35f) 0.65f else 0f
        return maxOf(modeA, modeB)
    }

    private fun evalMatchSuccess(px: IntArray, w: Int, a: Rect): Float {
        // 中央横帯全体が非常に暗い半透明(y: 25..66%, 左右側が暗い) + 中央下(x: 34..76%, y: 69..79%)にレモンイエロー「参戦/まもなく」ボタン
        val leftBandDark = darkRatio(px, w, a, 0.05f, 0.22f, 0.25f, 0.68f, 80)
        val rightBandDark = darkRatio(px, w, a, 0.78f, 0.95f, 0.25f, 0.68f, 80)
        val centerBtnYellow = evalLemonYellowRatio(px, w, a, 0.33f, 0.76f, 0.69f, 0.79f)
        val botCornerDark = darkRatio(px, w, a, 0.72f, 0.96f, 0.86f, 0.98f, 95)
        val bandScore = minOf(((leftBandDark - 0.35f) / 0.45f).coerceIn(0f, 1f), ((rightBandDark - 0.35f) / 0.45f).coerceIn(0f, 1f))
        return if (bandScore >= 0.35f && centerBtnYellow >= 0.35f && botCornerDark >= 0.25f) (bandScore * 0.45f + centerBtnYellow * 0.55f) else 0f
    }

    private fun evalBanPick(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        val topLuma = meanLuma(px, w, a, 0.05f, 0.32f, 0.01f, 0.085f)
        if (topLuma < 140f || avgLuma < 130f) return 0f
        val botDark = darkRatio(px, w, a, 0.05f, 0.65f, 0.88f, 0.99f, 75)
        val btnYellow = evalLemonYellowRatio(px, w, a, 0.73f, 0.97f, 0.89f, 0.98f)
        return if (botDark > 0.50f && btnYellow > 0.25f) (((topLuma - 140f) / 45f).coerceIn(0f, 1f) * 0.35f + ((botDark - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.30f + btnYellow * 0.35f) else 0f
    }

    private fun evalVsScreen(px: IntArray, w: Int, a: Rect): Float {
        // キャラ立ち絵の薄い中央端を避け、中央寄りの背景帯(0.35..0.47 暖 / 0.53..0.65 寒)と外側の広い領域の最大値を取る + 最下端黒Tip帯
        val lwNear = meanRB(px, w, a, 0.35f, 0.47f, 0.14f, 0.82f)
        val lwWide = meanRB(px, w, a, 0.12f, 0.44f, 0.15f, 0.82f)
        val rcNear = -meanRB(px, w, a, 0.53f, 0.65f, 0.14f, 0.82f)
        val rcWide = -meanRB(px, w, a, 0.56f, 0.88f, 0.15f, 0.82f)
        val lw = maxOf(lwNear, lwWide); val rc = maxOf(rcNear, rcWide)
        val tipBlack = darkRatio(px, w, a, 0.08f, 0.92f, 0.94f, 0.995f, 65)
        val splitScore = minOf(((lw - 14f) / 34f).coerceIn(0f, 1f), ((rc - 14f) / 34f).coerceIn(0f, 1f))
        val tipScore = ((tipBlack - 0.35f) / 0.45f).coerceIn(0f, 1f)
        return if (splitScore > 0.25f && tipScore > 0.30f) (splitScore * 0.62f + tipScore * 0.38f) else 0f
    }

    private fun evalLoadingId(px: IntArray, w: Int, a: Rect): Float {
        // 最下端黒Tip帯 + 左右(0.14..0.44, 0.56..0.86, y: 0.22..0.80)に暗い半透明IDカード(かつ左暖・右寒のVS色対比が弱い)
        val tipBlack = darkRatio(px, w, a, 0.08f, 0.92f, 0.94f, 0.995f, 65)
        if (tipBlack < 0.45f) return 0f
        val lDark = darkRatio(px, w, a, 0.14f, 0.44f, 0.25f, 0.78f, 95)
        val rDark = darkRatio(px, w, a, 0.56f, 0.86f, 0.25f, 0.78f, 95)
        val cardScore = minOf(((lDark - 0.30f) / 0.45f).coerceIn(0f, 1f), ((rDark - 0.30f) / 0.45f).coerceIn(0f, 1f))
        val tipScore = ((tipBlack - 0.35f) / 0.45f).coerceIn(0f, 1f)
        return if (cardScore >= 0.35f) (cardScore * 0.60f + tipScore * 0.40f) else 0f
    }

    private fun evalBattleStartStandby(px: IntArray, w: Int, a: Rect): Float {
        // 中央横帯の左右(x: 0.08..0.38 & 0.62..0.92, y: 0.455..0.545)が非常に暗い黒帯 + 上下フチに赤オレンジ線 + 中央白数字
        val lDark = darkRatio(px, w, a, 0.08f, 0.38f, 0.46f, 0.54f, 68)
        val rDark = darkRatio(px, w, a, 0.62f, 0.92f, 0.46f, 0.54f, 68)
        val bandDark = minOf(lDark, rDark)
        if (bandDark < 0.52f) return 0f
        val topEdgeRB = meanRB(px, w, a, 0.10f, 0.90f, 0.43f, 0.455f)
        val botEdgeRB = meanRB(px, w, a, 0.10f, 0.90f, 0.545f, 0.57f)
        val edgeRed = ((minOf(topEdgeRB, botEdgeRB) - 12f) / 35f).coerceIn(0f, 1f)
        val cWhite = brightRatio(px, w, a, 0.44f, 0.56f, 0.40f, 0.60f, 195)
        val cScore = ((cWhite - 0.05f) / 0.22f).coerceIn(0f, 1f)
        val bScore = ((bandDark - 0.45f) / 0.40f).coerceIn(0f, 1f)
        return if (edgeRed >= 0.20f && cScore >= 0.25f) (bScore * 0.45f + edgeRed * 0.30f + cScore * 0.25f) else 0f
    }

    private fun evalResultVictoryDefeat(px: IntArray, w: Int, a: Rect): List<Float> {
        val warmDelta = meanRB(px, w, a, 0.15f, 0.85f, 0.41f, 0.59f) - 0.5f * (meanRB(px, w, a, 0.15f, 0.85f, 0.15f, 0.28f) + meanRB(px, w, a, 0.15f, 0.85f, 0.72f, 0.85f))
        // STANDBYとの誤爆防止: 帯左右(0.15..0.37 & 0.63..0.85, y: 0.43..0.57)の平均輝度と暗色率を見る（STANDBYは真っ黒、VICTORY/DEFEATは明るい半透明帯）
        val sideBandLuma = 0.5f * (meanLuma(px, w, a, 0.15f, 0.37f, 0.43f, 0.57f) + meanLuma(px, w, a, 0.63f, 0.85f, 0.43f, 0.57f))
        val sideBandDark = 0.5f * (darkRatio(px, w, a, 0.15f, 0.37f, 0.44f, 0.56f, 65) + darkRatio(px, w, a, 0.63f, 0.85f, 0.44f, 0.56f, 65))
        if (sideBandLuma < 82f || sideBandDark >= 0.55f) return listOf(0f, 0f, warmDelta, sideBandLuma)

        var cTot = 0; var whiteText = 0; var cEdge = 0
        forEachSample(a, 0.39f, 0.61f, 0.44f, 0.56f) { x, y ->
            val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 205) whiteText++
            if (x + 1 < w) { val c2 = px[y * w + x + 1]; val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3; if (abs(l - l2) >= 45) cEdge++ }
            cTot++
        }
        val centerShape = (if (cTot > 0) ((whiteText.toFloat() / cTot) / 0.22f).coerceIn(0f, 1f) else 0f) * 0.55f + (if (cTot > 0) ((cEdge.toFloat() / cTot) / 0.14f).coerceIn(0f, 1f) else 0f) * 0.45f
        var dTot = 0; var goldCnt = 0; var blueCnt = 0
        forEachSample(a, 0.44f, 0.56f, 0.24f, 0.39f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 170 && g >= 120 && b <= 110 && (r - b) >= 65) goldCnt++
            if (b >= 145 && (b - r) >= 15) blueCnt++
            dTot++
        }
        val goldScore = if (dTot > 0) ((goldCnt.toFloat() / dTot) / 0.16f).coerceIn(0f, 1f) else 0f
        val blueScore = if (dTot > 0) ((blueCnt.toFloat() / dTot) / 0.16f).coerceIn(0f, 1f) else 0f
        val victory = if (centerShape >= 0.35f && (warmDelta >= 12f || (warmDelta >= 6f && goldScore >= 0.50f))) (centerShape * 0.35f + ((warmDelta - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + goldScore * 0.25f).coerceIn(0f, 1f) else 0f
        val defeat = if (centerShape >= 0.35f && (warmDelta <= -12f || (warmDelta <= -6f && blueScore >= 0.50f))) (centerShape * 0.35f + ((-warmDelta - 10f) / 22f).coerceIn(0f, 1f) * 0.40f + blueScore * 0.25f).coerceIn(0f, 1f) else 0f
        return listOf(victory, defeat, warmDelta, sideBandLuma)
    }

    private fun evalLemonYellowRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var total = 0; var yellow = 0
        forEachSample(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 175 && g >= 165 && b <= 95 && (r - b) >= 80 && abs(r - g) <= 45) yellow++; total++
        }
        return if (total == 0) 0f else ((yellow.toFloat() / total) / 0.22f).coerceIn(0f, 1f)
    }

    private fun evalLobbyBottomMenu(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var bright = 0; var dark = 0
        forEachSample(a, 0.52f, 0.96f, 0.89f, 0.985f) { x, y -> val c = px[y * w + x]; val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3; if (l >= 180) bright++ else if (l < 85) dark++; total++ }
        return if (total == 0) 0f else (((bright.toFloat() / total) / 0.16f).coerceIn(0f, 1f) * 0.5f + ((dark.toFloat() / total) / 0.25f).coerceIn(0f, 1f) * 0.5f)
    }

    private fun meanRB(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float): Float {
        var sum = 0f; var cnt = 0
        forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val c = px[y * w + x]; sum += ((c shr 16) and 0xFF) - (c and 0xFF); cnt++ }
        return if (cnt > 0) sum / cnt else 0f
    }

    private fun meanLuma(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float): Float {
        var sum = 0f; var cnt = 0
        forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val c = px[y * w + x]; sum += (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f; cnt++ }
        return if (cnt > 0) sum / cnt else 0f
    }

    private fun darkRatio(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, thr: Int): Float {
        var tot = 0; var dark = 0
        forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 < thr) dark++; tot++ }
        return if (tot > 0) dark.toFloat() / tot else 0f
    }

    private fun brightRatio(px: IntArray, w: Int, a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, thr: Int): Float {
        var tot = 0; var b = 0
        forEachSample(a, rx0, rx1, ry0, ry1) { x, y -> val c = px[y * w + x]; if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= thr) b++; tot++ }
        return if (tot > 0) b.toFloat() / tot else 0f
    }

    private inline fun forEachSample(a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, block: (Int, Int) -> Unit) {
        val x0 = (a.left + (a.width() * rx0).toInt()).coerceIn(a.left, a.right - 1)
        val x1 = (a.left + (a.width() * rx1).toInt()).coerceIn(x0 + 1, a.right)
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1)
        val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        var y = y0
        while (y < y1) { var x = x0; while (x < x1) { block(x, y); x += 2 }; y += 2 }
    }

    private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
}
