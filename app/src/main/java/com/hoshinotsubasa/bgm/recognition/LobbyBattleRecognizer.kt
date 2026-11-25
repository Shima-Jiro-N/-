package com.hoshinotsubasa.bgm.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class LobbyBattleRecognizer {
    companion object {
        private const val REQUIRED_CONSECUTIVE = 3
        private const val MAX_HISTORY = 30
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
        val w = bitmap.width
        val h = bitmap.height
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
        val boundsStr = "frame=${w}x$h active=[${active.left}..${active.right}, ${active.top}..${active.bottom}]"

        val radar = evalRadar(pixelBuf, w, active)
        val gauge = evalTeamEnemyGauge(pixelBuf, w, active)
        val timer = evalTopTimer(pixelBuf, w, active)
        val boost = evalBottomBoost(pixelBuf, w, active)

        val topYellow = evalYellowRatio(pixelBuf, w, active, 0.13f, 0.33f, 0.015f, 0.10f)
        val brYellow = evalYellowRatio(pixelBuf, w, active, 0.70f, 0.98f, 0.72f, 0.94f)
        val bottomMenu = evalLobbyBottomMenu(pixelBuf, w, active)
        val otherPenalty = evalNonTargetPenalty(pixelBuf, w, active, avgLuma)

        val battleParts = listOf(radar, gauge, timer, boost)
        val battleOverCount = battleParts.count { it >= 0.48f }
        val rawBattle = (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f - otherPenalty * 0.25f).coerceIn(0f, 1f)

        val lobbyPositive = maxOf(
            (topYellow * 0.55f + brYellow * 0.45f),
            (brYellow * 0.65f + bottomMenu * 0.35f),
            (topYellow * 0.65f + bottomMenu * 0.35f)
        )
        val rawLobby = (lobbyPositive - rawBattle * 0.6f - otherPenalty * 0.5f).coerceIn(0f, 1f)

        val bd = FeatureBreakdown(
            battleScore = rawBattle, lobbyScore = rawLobby,
            radarScore = radar, teamGaugeScore = gauge, timerScore = timer, boostScore = boost,
            lobbyTopYellowScore = topYellow, lobbyBottomRightYellowScore = brYellow,
            lobbyBottomMenuScore = bottomMenu, otherScreenPenalty = otherPenalty
        )

        val gap = abs(rawBattle - rawLobby)
        val (raw, conf, reason) = when {
            otherPenalty >= 0.55f -> Triple(DebugScene.UNCERTAIN, 0f, "VS/BAN・PICK等 別画面の特徴が強いため保留")
            battleParts.count { it >= 0.45f } >= 2 && rawBattle >= 0.50f && rawBattle - rawLobby >= 0.14f ->
                Triple(DebugScene.BATTLE, rawBattle, "レーダー/TEAM-ENEMY等の対戦HUD一致 ($battleOverCount/4パーツ)")
            rawBattle < 0.42f && rawLobby >= 0.48f && rawLobby - rawBattle >= 0.14f ->
                Triple(DebugScene.LOBBY, rawLobby, "ロビー黄色タブ・ボタン/メニュー帯一致")
            gap < 0.14f ->
                Triple(DebugScene.UNCERTAIN, maxOf(rawBattle, rawLobby), "スコア接戦のため判定保留 (B=${pct(rawBattle)}% L=${pct(rawLobby)}%)")
            else ->
                Triple(DebugScene.UNCERTAIN, maxOf(rawBattle, rawLobby), "特徴スコアが閾値未満のため保留 (B=${pct(rawBattle)}% L=${pct(rawLobby)}%)")
        }

        updateState(raw, conf, reason, boundsStr, avgLuma, bd, context)
    }

    private fun updateState(
        raw: DebugScene, conf: Float, reason: String, boundsStr: String, avgLuma: Float,
        bd: FeatureBreakdown, context: Context
    ) {
        if (raw == candidateScene) {
            candidateCount++
        } else {
            candidateScene = raw
            candidateCount = 1
        }

        var transitioned: String? = null
        if (candidateCount >= REQUIRED_CONSECUTIVE && confirmedScene != candidateScene) {
            val prev = confirmedScene
            confirmedScene = candidateScene
            val ts = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
            val line = "$ts ${prev.label} → ${confirmedScene.label} (確信度${pct(conf)}% / $reason)"
            transitioned = line
            DiagLogger.logEvent(context, "RECOG", line)
        }

        RecognitionStateHolder.updateSnapshot { cur ->
            val nextHist = if (transitioned != null) (cur.recentTransitions + transitioned).takeLast(MAX_HISTORY) else cur.recentTransitions
            cur.copy(
                stabilizedScene = confirmedScene,
                rawScene = raw,
                confidence = conf,
                consecutiveCount = candidateCount.coerceAtMost(REQUIRED_CONSECUTIVE),
                requiredCount = REQUIRED_CONSECUTIVE,
                reason = reason,
                activeBoundsText = boundsStr,
                avgLuma = avgLuma,
                breakdown = bd,
                recentTransitions = nextHist
            )
        }
    }

    private fun detectActiveArea(px: IntArray, w: Int, h: Int): Rect {
        val maxTrimX = (w * 0.14f).toInt()
        var left = 0
        for (x in 0 until maxTrimX) {
            if (colMeanLuma(px, w, h, x) >= 16f) { left = x; break }
            left = x
        }
        var right = w - 1
        for (x in w - 1 downTo (w - maxTrimX)) {
            if (colMeanLuma(px, w, h, x) >= 16f) { right = x; break }
            right = x
        }
        if (right - left < w / 2) return Rect(0, 0, w, h)
        return Rect(left, 0, right + 1, h)
    }

    private fun colMeanLuma(px: IntArray, w: Int, h: Int, x: Int): Float {
        var sum = 0f; var cnt = 0
        var y = h / 5
        while (y < h * 4 / 5) {
            val c = px[y * w + x]
            sum += (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f
            cnt++; y += 4
        }
        return if (cnt > 0) sum / cnt else 0f
    }

    private fun evalRadar(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var green = 0; var dark = 0; var edge = 0
        forEachSample(a, 0.80f, 0.96f, 0.04f, 0.34f) { x, y ->
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val l = (r + g + b) / 3
            if (g - r >= 16 && g - b >= 14 && g >= 60) green++
            if (l < 95) dark++
            if (x + 1 < w) {
                val c2 = px[y * w + x + 1]
                val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3
                if (abs(l - l2) >= 24) edge++
            }
            total++
        }
        if (total == 0) return 0f
        val gR = green.toFloat() / total
        val dR = dark.toFloat() / total
        val eR = edge.toFloat() / total
        val gScore = ((gR - 0.02f) / 0.12f).coerceIn(0f, 1f)
        val dScore = ((dR - 0.15f) / 0.35f).coerceIn(0f, 1f)
        val eScore = ((eR - 0.06f) / 0.16f).coerceIn(0f, 1f)
        return (gScore * 0.50f + dScore * 0.25f + eScore * 0.25f)
    }

    private fun evalTeamEnemyGauge(px: IntArray, w: Int, a: Rect): Float {
        var tCnt = 0; var tGreen = 0
        forEachSample(a, 0.04f, 0.24f, 0.015f, 0.052f) { x, y ->
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (g - r >= 22 && g - b >= 12 && g >= 85) tGreen++
            tCnt++
        }
        var eCnt = 0; var eRed = 0
        forEachSample(a, 0.04f, 0.24f, 0.055f, 0.095f) { x, y ->
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r - g >= 30 && r - b >= 20 && r >= 105) eRed++
            eCnt++
        }
        if (tCnt == 0 || eCnt == 0) return 0f
        val gPart = ((tGreen.toFloat() / tCnt) / 0.18f).coerceIn(0f, 1f)
        val rPart = ((eRed.toFloat() / eCnt) / 0.16f).coerceIn(0f, 1f)
        return if (gPart > 0.25f && rPart > 0.25f) (gPart + rPart) / 2f else minOf(gPart, rPart) * 0.5f
    }

    private fun evalTopTimer(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var bright = 0; var edge = 0
        forEachSample(a, 0.45f, 0.55f, 0.01f, 0.09f) { x, y ->
            val c = px[y * w + x]
            val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 185) bright++
            if (x + 1 < w) {
                val c2 = px[y * w + x + 1]
                val l2 = (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3
                if (abs(l - l2) >= 40) edge++
            }
            total++
        }
        if (total == 0) return 0f
        val bS = ((bright.toFloat() / total) / 0.18f).coerceIn(0f, 1f)
        val eS = ((edge.toFloat() / total) / 0.18f).coerceIn(0f, 1f)
        return (bS * 0.45f + eS * 0.55f)
    }

    private fun evalBottomBoost(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var cyanOrWhite = 0; var dark = 0
        forEachSample(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y ->
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val l = (r + g + b) / 3
            if ((b >= 170 && g >= 160) || l >= 200) cyanOrWhite++
            if (l < 80) dark++
            total++
        }
        if (total == 0) return 0f
        val cS = ((cyanOrWhite.toFloat() / total) / 0.18f).coerceIn(0f, 1f)
        val dS = ((dark.toFloat() / total) / 0.25f).coerceIn(0f, 1f)
        return (cS * 0.6f + dS * 0.4f)
    }

    private fun evalYellowRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var total = 0; var yellow = 0
        forEachSample(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 170 && g >= 155 && b <= 95 && (r - b) >= 75) yellow++
            total++
        }
        if (total == 0) return 0f
        return ((yellow.toFloat() / total) / 0.22f).coerceIn(0f, 1f)
    }

    private fun evalLobbyBottomMenu(px: IntArray, w: Int, a: Rect): Float {
        var total = 0; var bright = 0; var dark = 0
        forEachSample(a, 0.52f, 0.96f, 0.89f, 0.985f) { x, y ->
            val c = px[y * w + x]
            val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 180) bright++ else if (l < 85) dark++
            total++
        }
        if (total == 0) return 0f
        val bS = ((bright.toFloat() / total) / 0.16f).coerceIn(0f, 1f)
        val dS = ((dark.toFloat() / total) / 0.25f).coerceIn(0f, 1f)
        return (bS * 0.5f + dS * 0.5f)
    }

    private fun evalNonTargetPenalty(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        // BAN/PICKの明るい白灰色全体背景
        if (avgLuma >= 165f) return 0.85f
        // VS画面の特徴: 左半分にオレンジ/赤系、右半分に青系、かつ最下部が黒Tip帯
        var lWarm = 0f; var rCool = 0f; var lCnt = 0; var rCnt = 0
        forEachSample(a, 0.15f, 0.45f, 0.20f, 0.80f) { x, y ->
            val c = px[y * w + x]; lWarm += ((c shr 16) and 0xFF) - (c and 0xFF); lCnt++
        }
        forEachSample(a, 0.55f, 0.85f, 0.20f, 0.80f) { x, y ->
            val c = px[y * w + x]; rCool += (c and 0xFF) - ((c shr 16) and 0xFF); rCnt++
        }
        val lw = if (lCnt > 0) lWarm / lCnt else 0f
        val rc = if (rCnt > 0) rCool / rCnt else 0f
        if (lw >= 28f && rc >= 28f) return 0.90f
        return 0f
    }

    private inline fun forEachSample(a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, block: (Int, Int) -> Unit) {
        val x0 = (a.left + (a.width() * rx0).toInt()).coerceIn(a.left, a.right - 1)
        val x1 = (a.left + (a.width() * rx1).toInt()).coerceIn(x0 + 1, a.right)
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1)
        val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) { block(x, y); x += 2 }
            y += 2
        }
    }

    private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
}
