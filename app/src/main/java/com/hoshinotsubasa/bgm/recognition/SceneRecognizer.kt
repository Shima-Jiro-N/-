package com.hoshinotsubasa.bgm.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Base64
import com.hoshinotsubasa.bgm.diagnostics.DiagLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 画面の特徴量から場面を判定する（NX769J 実画面・全ログ統合版）。
 *
 * 主な仕様・改善点：
 *  1. 季節イラスト部分は参照せず、固定UI枠のみで判定。
 *  2. ローディング(下端黒帯 + オレンジTip: + 右端スピナー x=0.954..0.990)を最優先で無音化。
 *  3. VS/個人IDカードは下端黒帯(thr=68) + オレンジTip: + 左青絵IDカード対応(フレンド申請は除外)。
 *  4. カスタムルーム(1v1/2v2)は下部暗バー + 準備ボタン(明/鈍黄) + gapL<120 + 赤青差 + 中央明で判定(バッグ/縦直前誤爆防止)。
 *  5. STANDBY(70%+ x2F)でカウントダウン通過中フラグを立て、VS取り逃し時も即対戦中へ切替。
 *  6. リザルト後14秒間は二段しきい値(88%+ x4連続 / 72%+ x(8,7))でMVP中のジングル切断を防止。
 */
class SceneRecognizer(
    private val onMessage: ((String) -> Unit)? = null,
    private val onSceneConfirmed: ((DebugScene) -> Unit)? = null
) {
    companion object {
        private const val REQ_PORTRAIT_STOP = 4
        private const val MAX_HISTORY = 40
        private const val HIST = 16
        private const val DARK_LOAD_FRAMES = 7
        private const val STANDBY_BOOST_MS = 8000L
        private const val POST_RESULT_GUARD_MS = 14_000L
        private const val TPL_ON = 0.88f
        private const val TPL_GAP = 0.03f
        private const val TPL_STABLE = 0.80f
        private const val DEFAULT_REG_DELAY_MS = 8000L
        private const val SETTLE_MS = 2000L
        private const val REG_EXPIRE_MS = 8000L
        private const val TRACE_WINDOW_MS = 15_000L
    }

    private class Need(val win: Int, val need: Int)
    private class RegReq(val scene: DebugScene, val readyAtMs: Long)

    private var pixelBuf = IntArray(0)
    private var confScene = DebugScene.UNCERTAIN
    private var confSinceMs = 0L
    private val hist = ArrayList<DebugScene>()
    private var portraitCnt = 0
    private var darkCnt = 0
    private var stbyConsec = 0
    private var standbyBoostUntilMs = 0L
    private var highLobbyConsec = 0
    private var pendingRes: DebugScene? = null
    private var resHoldStartMs = 0L
    private var logoGoneCnt = 0
    private var prevFp: ByteArray? = null
    private var settleUntilMs = 0L
    private var lastTraceMs = 0L
    private val fullRect = Rect()
    @Volatile private var pendingReg: RegReq? = null

    fun reset() {
        confScene = DebugScene.UNCERTAIN; confSinceMs = 0L; hist.clear()
        portraitCnt = 0; darkCnt = 0; stbyConsec = 0; standbyBoostUntilMs = 0L; highLobbyConsec = 0
        pendingRes = null; resHoldStartMs = 0L; logoGoneCnt = 0
        prevFp = null; pendingReg = null
        settleUntilMs = 0L; lastTraceMs = 0L
    }

    fun requestRegister(scene: DebugScene, delayMs: Long = DEFAULT_REG_DELAY_MS) {
        pendingReg = RegReq(scene, System.currentTimeMillis() + delayMs)
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) {
            prevFp = null; darkCnt = 0; stbyConsec = 0; standbyBoostUntilMs = 0L; highLobbyConsec = 0
            expireRegistration()
            portraitCnt++
            if (portraitCnt >= REQ_PORTRAIT_STOP && confScene != DebugScene.OUT_OF_GAME) {
                confScene = DebugScene.OUT_OF_GAME; confSinceMs = System.currentTimeMillis()
                hist.clear(); pendingRes = null
                recordAndNotify("ゲーム外(縦画面)→停止", 1f, "ゲーム外のため停止", "-", avgLuma, FeatureBreakdown(), context, 0, 0)
            } else {
                updateSnapshotOnly(DebugScene.UNCERTAIN, 0f, "縦画面 (${portraitCnt}/$REQ_PORTRAIT_STOP)", "-", avgLuma, FeatureBreakdown(), 0, 0)
            }
            return
        }

        val nowMs = System.currentTimeMillis()
        if (portraitCnt > 0) settleUntilMs = nowMs + SETTLE_MS
        portraitCnt = 0

        if (avgLuma < 14f) {
            prevFp = null; stbyConsec = 0
            expireRegistration()
            darkCnt++
            if (pendingRes != null) {
                checkPendingResult(0f, 0f, avgLuma, "${w}x$h", FeatureBreakdown(), context)
            } else if (darkCnt >= DARK_LOAD_FRAMES) {
                val bd = FeatureBreakdown(loadingSilentScore = 1f, detailText = "dark=${darkCnt}F")
                if (nowMs < settleUntilMs) {
                    updateSnapshotOnly(DebugScene.LOADING, 1f, "復帰直後のため判定待ち(暗転ロード)", "${w}x$h", avgLuma, bd, 0, 0)
                } else {
                    step(DebugScene.LOADING, 1f, "長暗転ローディング(${darkCnt}F)", "${w}x$h", avgLuma, bd, "", context)
                }
            } else {
                val bd = FeatureBreakdown(loadingSilentScore = (darkCnt.toFloat() / DARK_LOAD_FRAMES).coerceIn(0f, 1f), detailText = "dark=${darkCnt}/$DARK_LOAD_FRAMES")
                step(DebugScene.UNCERTAIN, 0f, "暗転フェード待機 (${darkCnt}/$DARK_LOAD_FRAMES)", "${w}x$h", avgLuma, bd, "", context)
            }
            return
        }
        darkCnt = 0

        val needed = w * h; if (pixelBuf.size != needed) pixelBuf = IntArray(needed)
        bitmap.getPixels(pixelBuf, 0, w, 0, 0, w, h)
        val a = detectActive(pixelBuf, w, h)
        val bStr = "frame=${w}x$h active=[${a.left}..${a.right}]"
        val wideEnough = w.toFloat() > h.toFloat() * 1.5f

        // --- 固定UIからの各特徴量算出 ---
        val tipBlack = darkRatio(pixelBuf, w, a, 0.05f, 0.95f, 0.945f, 0.995f, 68)
        val tipText = brightRatio(pixelBuf, w, a, 0.10f, 0.84f, 0.948f, 0.992f, 130)
        val hasTipOrange = hasOrangeTip(pixelBuf, w, a)
        val hasTipBar = tipBlack >= 0.65f && tipText >= 0.015f && hasTipOrange
        val botRightSpinner = brightRatio(pixelBuf, w, a, 0.954f, 0.990f, 0.946f, 0.992f, 135)

        val radar = evalRadar(pixelBuf, w, a)
        val (gauge, gp, rp, hpWhite) = evalGaugeDetail(pixelBuf, w, a)
        val timer = evalTimer(pixelBuf, w, a)
        val boost = evalBoost(pixelBuf, w, a)
        val hasTeamOrTimer = gp >= 0.22f || rp >= 0.22f || timer >= 0.28f

        val bStrong = listOf(radar, gauge, timer, boost).count { it >= 0.40f }
        val isRealBattleHud = hasTeamOrTimer && radar >= 0.35f && gauge >= 0.30f
        val hasCoreHud = isRealBattleHud || (hasTeamOrTimer && bStrong >= 3 && tipBlack < 0.56f)
        val hudRaw = if (hasTeamOrTimer) (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f) else 0f
        val hudScore = if (!hasCoreHud && tipBlack >= 0.56f) (hudRaw * 0.4f) else hudRaw
        val stbyScore = if (hasCoreHud || tipBlack >= 0.56f) 0f else evalStandby(pixelBuf, w, a)
        val isStby = stbyScore > hudScore && stbyScore >= 0.46f

        if (isStby && stbyScore >= 0.70f) {
            stbyConsec++
            if (stbyConsec >= 2) standbyBoostUntilMs = nowMs + STANDBY_BOOST_MS
        } else {
            stbyConsec = 0
        }

        val guideScore = if (isRealBattleHud || isStby || hasTipBar) 0f else evalGuideVideo(pixelBuf, w, a)
        val loadingScore = if (isRealBattleHud || isStby || guideScore >= 0.65f) 0f else evalLoading(hasTipBar, tipBlack, botRightSpinner)
        val isLoading = loadingScore >= 0.65f

        val battleScore = if (isLoading) 0f else maxOf(hudScore, stbyScore)
        val trainingScore = if (hasTeamOrTimer || isStby || hasTipBar || isLoading) 0f else evalTraining(pixelBuf, w, a, boost, hpWhite)

        val (customScore, custDbg) = if (!wideEnough || hasCoreHud || isStby || hasTipBar || guideScore >= 0.65f || isLoading) {
            0f to "skip"
        } else {
            evalCustomDetail(pixelBuf, w, a, avgLuma)
        }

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
        val matchS = if (hasCoreHud || confScene == DebugScene.CUSTOM_ROOM) 0f else evalMatching(pixelBuf, w, a, topY, brY)
        val succS = if (hasCoreHud || confScene == DebugScene.CUSTOM_ROOM) 0f else evalMatchSuccess(pixelBuf, w, a)
        val lobbyPenalty = when {
            hasCoreHud || trainingScore >= 0.55f || guideScore >= 0.65f || isLoading -> 0.70f
            customScore >= 0.50f -> 0.60f
            else -> 0f
        }
        val lobbyScore = (maxOf(stdLobby, matchS, succS) - lobbyPenalty).coerceIn(0f, 1f)

        val bpScore = if (hasCoreHud || isStby || hasTipBar || guideScore >= 0.65f || customScore >= 0.50f || isLoading) 0f else evalBanPick(pixelBuf, w, a, avgLuma)
        val vsScore = if (hasCoreHud || isStby || isLoading || guideScore >= 0.65f || customScore >= 0.50f) {
            0f
        } else {
            evalVsAndId(pixelBuf, w, a, hasTipBar, tipBlack, botRightSpinner)
        }
        val (vicS, defS, warmD) = if (hasCoreHud || isStby || hudScore >= 0.45f || tipBlack >= 0.58f || guideScore >= 0.65f || isLoading) {
            listOf(0f, 0f, 0f)
        } else {
            evalResult(pixelBuf, w, a)
        }

        // --- ユーザー登録画面との照合(保険用: 登録が無ければ 0) ---
        fullRect.set(0, 0, w, h)
        val fp = SceneTemplates.fingerprint(pixelBuf, w, fullRect)
        handleRegistration(context, fp)
        prevFp = fp
        val tplC = SceneTemplates.best(context, DebugScene.CUSTOM_ROOM, fp)
        val tplL = SceneTemplates.best(context, DebugScene.LOBBY, fp)
        val tplScene: DebugScene? = when {
            isLoading || guideScore >= 0.65f || hasCoreHud || isStby -> null
            tplC >= TPL_ON && tplC >= tplL + TPL_GAP -> DebugScene.CUSTOM_ROOM
            tplL >= TPL_ON && tplL >= tplC + TPL_GAP -> DebugScene.LOBBY
            else -> null
        }

        val dbgExtra = "tip68=${pct(tipBlack)} org=${if (hasTipOrange) 1 else 0} sp=${pct(botRightSpinner)} stby=${pct(stbyScore)} $custDbg"
        val detail = "R=${pct(radar)} G=${pct(gauge)} T=${pct(timer)} B=${pct(boost)} $dbgExtra tr=${pct(trainingScore)} gd=${pct(guideScore)} w=${"%.1f".format(warmD)} tplL=${pct(tplL)}% tplC=${pct(tplC)}%"
        val bd = FeatureBreakdown(
            lobbyScore = lobbyScore,
            customRoomScore = customScore,
            banPickScore = bpScore,
            vsScore = vsScore,
            loadingSilentScore = loadingScore,
            battleScore = battleScore,
            trainingScore = trainingScore,
            guideScore = guideScore,
            victoryScore = vicS,
            defeatScore = defS,
            detailText = detail
        )

        if (pendingRes != null) {
            checkPendingResult(vicS, defS, avgLuma, bStr, bd, context)
            return
        }

        var raw: DebugScene
        var conf: Float
        var reason: String

        if (guideScore >= 0.65f) {
            raw = DebugScene.GUIDE_VIDEO; conf = guideScore; reason = "攻略コーナー(無音)"
        } else if (isLoading) {
            raw = DebugScene.LOADING; conf = loadingScore; reason = "ローディング(無音)"
        } else {
            val scores = listOf(
                DebugScene.BATTLE to battleScore,
                DebugScene.TRAINING to trainingScore,
                DebugScene.VICTORY to vicS,
                DebugScene.DEFEAT to defS,
                DebugScene.BAN_PICK to bpScore,
                DebugScene.VS to vsScore,
                DebugScene.CUSTOM_ROOM to customScore,
                DebugScene.LOBBY to lobbyScore
            ).sortedByDescending { it.second }
            val top = scores[0]; val sec = scores[1]
            val minThr = when (top.first) {
                DebugScene.BATTLE -> if (isStby) 0.46f else 0.50f
                DebugScene.TRAINING -> 0.52f
                DebugScene.VICTORY, DebugScene.DEFEAT -> 0.70f
                DebugScene.BAN_PICK -> 0.52f
                DebugScene.VS -> 0.54f
                DebugScene.CUSTOM_ROOM -> 0.52f
                else -> 0.46f
            }
            val base: Triple<DebugScene, Float, String> = when {
                top.first == DebugScene.BATTLE && (isStby || (hasTeamOrTimer && bStrong >= 2)) && top.second >= minThr && top.second - sec.second >= 0.10f ->
                    Triple(DebugScene.BATTLE, top.second, if (isStby) "対戦開始(STANDBY)" else "対戦HUD($bStrong/4)")
                top.first != DebugScene.BATTLE && top.second >= minThr && top.second - sec.second >= 0.10f ->
                    Triple(top.first, top.second, "${top.first.label}一致")
                else ->
                    Triple(DebugScene.UNCERTAIN, top.second, "保留 (1:${top.first.label}${pct(top.second)}% 2:${sec.first.label}${pct(sec.second)}%)")
            }
            raw = base.first; conf = base.second; reason = base.third

            if (tplScene != null) {
                raw = tplScene
                conf = if (tplScene == DebugScene.CUSTOM_ROOM) tplC else tplL
                reason = "登録画面と一致(${tplScene.label})"
            }
        }

        trace(context, nowMs, raw, lobbyScore, vsScore, bpScore, customScore, battleScore, trainingScore, guideScore, loadingScore, vicS, defS, dbgExtra)

        if (nowMs < settleUntilMs) {
            updateSnapshotOnly(raw, conf, "復帰直後のため判定待ち($reason)", bStr, avgLuma, bd, 0, 0)
            return
        }

        step(raw, conf, reason, bStr, avgLuma, bd, dbgExtra, context)
    }

    // ---- 確定ルール -------------------------------------------------------------

    private fun needFor(from: DebugScene, to: DebugScene, nowMs: Long): Need {
        val cold = from == DebugScene.UNCERTAIN || from == DebugScene.OUT_OF_GAME || from == DebugScene.LOADING || from == DebugScene.GUIDE_VIDEO
        return when (to) {
            DebugScene.BATTLE -> when {
                from == DebugScene.VS || nowMs <= standbyBoostUntilMs -> Need(3, 2)
                from == DebugScene.BAN_PICK -> Need(4, 3)
                cold -> Need(5, 4)
                else -> Need(10, 9)
            }
            DebugScene.TRAINING -> if (from == DebugScene.VS || cold) Need(3, 2) else Need(5, 4)
            DebugScene.LOADING -> if (from == DebugScene.BATTLE) Need(4, 3) else Need(2, 2)
            DebugScene.GUIDE_VIDEO -> if (from == DebugScene.BATTLE) Need(8, 7) else Need(2, 2)
            DebugScene.VS -> if (from == DebugScene.BATTLE || cold) Need(8, 7) else Need(3, 3)
            DebugScene.VICTORY, DebugScene.DEFEAT -> Need(3, 2)
            else -> if (from == DebugScene.BATTLE) Need(8, 6) else Need(2, 2)
        }
    }

    private fun recent(scene: DebugScene, n: Int): Int {
        var c = 0
        var i = (hist.size - n).coerceAtLeast(0)
        while (i < hist.size) { if (hist[i] == scene) c++; i++ }
        return c
    }

    private fun step(raw: DebugScene, conf: Float, reason: String, bStr: String, avgLuma: Float, bd: FeatureBreakdown, dbgExtra: String, context: Context) {
        val now = System.currentTimeMillis()
        val inPostResGuard = (confScene == DebugScene.VICTORY || confScene == DebugScene.DEFEAT) &&
            (now - confSinceMs < POST_RESULT_GUARD_MS)
        val inPostResLobby = inPostResGuard && raw == DebugScene.LOBBY

        if (inPostResLobby && conf >= 0.88f) highLobbyConsec++ else highLobbyConsec = 0

        val effectiveRaw = if (inPostResLobby && conf < 0.72f) DebugScene.UNCERTAIN else raw
        hist.add(effectiveRaw)
        while (hist.size > HIST) hist.removeAt(0)

        val isRes = effectiveRaw == DebugScene.VICTORY || effectiveRaw == DebugScene.DEFEAT
        val resInvalid = isRes && confScene != DebugScene.BATTLE
        val postResVsInvalid = effectiveRaw == DebugScene.VS && (confScene == DebugScene.VICTORY || confScene == DebugScene.DEFEAT)

        if (effectiveRaw == DebugScene.UNCERTAIN || effectiveRaw == confScene || resInvalid || postResVsInvalid) {
            updateSnapshotOnly(effectiveRaw, conf, reason, bStr, avgLuma, bd, 0, 0)
            return
        }

        val fastLobby = inPostResLobby && highLobbyConsec >= 4
        val n = if (inPostResLobby && !fastLobby) Need(8, 7) else needFor(confScene, effectiveRaw, now)
        val c = if (fastLobby) 4 else recent(effectiveRaw, n.win)
        val reqNeed = if (fastLobby) 4 else n.need
        if (c < reqNeed) {
            updateSnapshotOnly(effectiveRaw, conf, reason, bStr, avgLuma, bd, c, reqNeed)
            return
        }

        val from = confScene
        hist.clear()
        highLobbyConsec = 0
        if (effectiveRaw == DebugScene.BATTLE) standbyBoostUntilMs = 0L
        if (isRes) {
            pendingRes = effectiveRaw; resHoldStartMs = now; logoGoneCnt = 0
            confScene = DebugScene.RESULT_HOLD; confSinceMs = now
            recordAndNotify("勝敗ロゴ検知(${effectiveRaw.label})→停止", conf, "ロゴ検知でBGM停止(消去待ち)", bStr, avgLuma, bd, context, reqNeed, reqNeed)
            return
        }
        confScene = effectiveRaw; confSinceMs = now
        recordAndNotify("${effectiveRaw.label} (${pct(conf)}% / $reason) ←${from.label}", conf, reason, bStr, avgLuma, bd, context, reqNeed, reqNeed)
    }

    private fun checkPendingResult(vicS: Float, defS: Float, avgLuma: Float, bStr: String, bd: FeatureBreakdown, context: Context) {
        if (vicS < 0.38f && defS < 0.38f) logoGoneCnt++ else logoGoneCnt = 0
        val elapsed = System.currentTimeMillis() - resHoldStartMs
        if (logoGoneCnt >= 2 || elapsed >= 2300L) {
            val target = pendingRes ?: return
            pendingRes = null; logoGoneCnt = 0
            confScene = target; confSinceMs = System.currentTimeMillis(); hist.clear(); highLobbyConsec = 0
            recordAndNotify("${target.label} (ロゴ消去後再生)", 0.95f, "勝敗ロゴ消去で再生開始", bStr, avgLuma, bd, context, 2, 2)
        } else {
            updateSnapshotOnly(DebugScene.RESULT_HOLD, 0.9f, "勝敗ロゴ消去待ち (${elapsed}ms)", bStr, avgLuma, bd, 0, 0)
        }
    }

    // ---- 保険用の画面登録 -------------------------------------------------------------

    private fun handleRegistration(context: Context, fp: ByteArray) {
        val req = pendingReg ?: return
        val now = System.currentTimeMillis()
        if (now < req.readyAtMs) return
        if (now - req.readyAtMs > REG_EXPIRE_MS) {
            pendingReg = null
            onMessage?.invoke("登録できませんでした(画面が安定しませんでした)")
            return
        }
        val prev = prevFp
        if (prev == null || SceneTemplates.similarity(prev, fp) < TPL_STABLE) return
        pendingReg = null
        val other = if (req.scene == DebugScene.LOBBY) DebugScene.CUSTOM_ROOM else DebugScene.LOBBY
        val sOther = SceneTemplates.best(context, other, fp)
        val n = SceneTemplates.add(context, req.scene, fp)
        DiagLogger.logEvent(context, "RECOG", "画面登録: ${req.scene.label} 計${n}件 (他方類似=${pct(sOther)}%)")
        val msg = if (sOther >= TPL_ON) {
            "${req.scene.label}として登録しました(${n}件 / 注意:${other.label}と${pct(sOther)}%類似)"
        } else {
            "${req.scene.label}として登録しました(${n}件)"
        }
        onMessage?.invoke(msg)
    }

    private fun expireRegistration() {
        val req = pendingReg ?: return
        if (System.currentTimeMillis() - req.readyAtMs > REG_EXPIRE_MS) {
            pendingReg = null
            onMessage?.invoke("登録できませんでした(ゲーム画面が見つかりません)")
        }
    }

    // ---- 診断ログ -------------------------------------------------------------------

    private fun trace(
        context: Context, now: Long, raw: DebugScene,
        lobby: Float, vs: Float, bp: Float, cust: Float, batt: Float, train: Float, guide: Float, load: Float, vic: Float, dfs: Float,
        dbgExtra: String
    ) {
        val inResult = (confScene == DebugScene.VICTORY || confScene == DebugScene.DEFEAT) && now - confSinceMs < TRACE_WINDOW_MS
        val inVs = confScene == DebugScene.VS && now - confSinceMs < TRACE_WINDOW_MS
        val disagree = raw != DebugScene.UNCERTAIN && raw != confScene
        if (!inResult && !inVs && !disagree) return
        val minGap = if (inResult || inVs) 1000L else 1500L
        if (now - lastTraceMs < minGap) return
        lastTraceMs = now
        val t = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date(now))
        DiagLogger.logEvent(
            context, "TRACE",
            "$t 現在=${confScene.label} 生=${raw.label} ロ${pct(lobby)} カ${pct(cust)} BP${pct(bp)} VS${pct(vs)} 戦${pct(batt)} 訓${pct(train)} 攻${pct(guide)} 読${pct(load)} 勝${pct(vic)} 敗${pct(dfs)} [$dbgExtra]"
        )
    }

    private fun recordAndNotify(msg: String, conf: Float, reason: String, bStr: String, luma: Float, bd: FeatureBreakdown, ctx: Context, cnt: Int, req: Int) {
        val line = "${SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())} $msg"
        DiagLogger.logEvent(ctx, "RECOG", line)
        onSceneConfirmed?.invoke(confScene)
        RecognitionStateHolder.updateSnapshot { cur ->
            cur.copy(
                stabilizedScene = confScene, rawScene = confScene, confidence = conf,
                consecutiveCount = cnt, requiredCount = req, reason = reason,
                activeBoundsText = bStr, avgLuma = luma, breakdown = bd,
                recentTransitions = (cur.recentTransitions + line).takeLast(MAX_HISTORY)
            )
        }
    }

    private fun updateSnapshotOnly(raw: DebugScene, conf: Float, reason: String, bStr: String, luma: Float, bd: FeatureBreakdown, cnt: Int, req: Int) {
        RecognitionStateHolder.updateSnapshot { cur ->
            cur.copy(
                stabilizedScene = confScene, rawScene = raw, confidence = conf,
                consecutiveCount = cnt, requiredCount = req, reason = reason,
                activeBoundsText = bStr, avgLuma = luma, breakdown = bd
            )
        }
    }

    // ---- 特徴量計算（NX769J 実画面ベース） ---------------------------------------------

    private fun detectActive(px: IntArray, w: Int, h: Int): Rect {
        val m = (w * 0.14f).toInt(); var l = 0; var r = w - 1
        for (x in 0 until m) { if (colL(px, w, h, x) >= 8f) { l = x; break }; l = x }
        for (x in w - 1 downTo (w - m)) { if (colL(px, w, h, x) >= 8f) { r = x; break }; r = x }
        val rBar = w - 1 - r
        val symmetricBars = l >= (w * 0.04f).toInt() && rBar >= (w * 0.04f).toInt() && abs(l - rBar) <= (w * 0.04f).toInt()
        return if (!symmetricBars || r - l < w / 2) Rect(0, 0, w, h) else Rect(l, 0, r + 1, h)
    }

    private fun colL(px: IntArray, w: Int, h: Int, x: Int): Float {
        var s = 0f; var c = 0; var y = h / 5
        while (y < h * 4 / 5) {
            val p = px[y * w + x]
            s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f
            c++; y += 4
        }
        return if (c > 0) s / c else 0f
    }

    private fun evalRadar(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var gr = 0; var dk = 0; var ed = 0
        forEachS(a, 0.80f, 0.96f, 0.04f, 0.34f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val l = (r + g + b) / 3
            if (g - r >= 16 && g - b >= 14 && g >= 60) gr++
            if (l < 95) dk++
            if (x + 1 < w) {
                val c2 = px[y * w + x + 1]
                if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 24) ed++
            }
            t++
        }
        return if (t == 0) 0f else (
            ((gr.toFloat() / t - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.50f +
                ((dk.toFloat() / t - 0.12f) / 0.35f).coerceIn(0f, 1f) * 0.25f +
                ((ed.toFloat() / t - 0.06f) / 0.16f).coerceIn(0f, 1f) * 0.25f
            )
    }

    private fun evalGaugeDetail(px: IntArray, w: Int, a: Rect): List<Float> {
        var tc = 0; var tg = 0; var td = 0
        forEachS(a, 0.04f, 0.22f, 0.015f, 0.050f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (g - r >= 20 && g - b >= 10 && g >= 80) tg++
            if ((r + g + b) / 3 < 75) td++
            tc++
        }
        var ec = 0; var er = 0; var ed = 0
        forEachS(a, 0.04f, 0.22f, 0.052f, 0.092f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r - g >= 28 && r - b >= 18 && r >= 100) er++
            if ((r + g + b) / 3 < 75) ed++
            ec++
        }
        var hc = 0; var hw = 0
        forEachS(a, 0.07f, 0.22f, 0.07f, 0.165f) { x, y ->
            val c = px[y * w + x]
            if ((((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 >= 200) hw++
            hc++
        }
        if (tc == 0 || ec == 0) return listOf(0f, 0f, 0f, 0f)
        val gp = ((tg.toFloat() / tc) / 0.11f).coerceIn(0f, 1f)
        val rp = ((er.toFloat() / ec) / 0.10f).coerceIn(0f, 1f)
        val fp = (((td + ed).toFloat() / (tc + ec) - 0.18f) / 0.35f).coerceIn(0f, 1f)
        val hp = if (hc > 0) ((hw.toFloat() / hc) / 0.18f).coerceIn(0f, 1f) else 0f
        val score = ((if (gp > 0.20f && rp > 0.20f) (gp + rp) / 2f else maxOf(gp, rp) * 0.65f) * 0.72f + fp * 0.15f + hp * 0.13f).coerceIn(0f, 1f)
        return listOf(score, gp, rp, hp)
    }

    private fun evalTimer(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var br = 0; var ed = 0
        forEachS(a, 0.45f, 0.55f, 0.01f, 0.09f) { x, y ->
            val c = px[y * w + x]
            val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 180) br++
            if (x + 1 < w) {
                val c2 = px[y * w + x + 1]
                if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 35) ed++
            }
            t++
        }
        return if (t == 0) 0f else (((br.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.45f + ((ed.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.55f)
    }

    private fun evalBoost(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var cw = 0; var dk = 0
        forEachS(a, 0.38f, 0.62f, 0.91f, 0.97f) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            val l = (r + g + b) / 3
            if ((b >= 170 && g >= 160) || l >= 200) cw++
            if (l < 80) dk++
            t++
        }
        return if (t == 0) 0f else (((cw.toFloat() / t) / 0.18f).coerceIn(0f, 1f) * 0.6f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.4f)
    }

    /** 訓練所：左下Boost + 左上白HP + 右上の暗半透明ダメージ表 */
    private fun evalTraining(px: IntArray, w: Int, a: Rect, boost: Float, hpWhite: Float): Float {
        if (boost < 0.40f || hpWhite < 0.32f) return 0f
        val panelDark = darkRatio(px, w, a, 0.77f, 0.96f, 0.09f, 0.27f, 95)
        val panelText = brightRatio(px, w, a, 0.77f, 0.96f, 0.09f, 0.27f, 155)
        if (panelDark < 0.35f || panelText < 0.025f) return 0f
        return (boost * 0.35f + hpWhite * 0.25f + ((panelDark - 0.25f) / 0.45f).coerceIn(0f, 1f) * 0.25f + ((panelText - 0.02f) / 0.12f).coerceIn(0f, 1f) * 0.15f).coerceIn(0f, 1f)
    }

    /** 攻略コーナー：サムネや動画領域は一切見ず、WebView固定UI枠だけで判定 */
    private fun evalGuideVideo(px: IntArray, w: Int, a: Rect): Float {
        val topSearch = brightRatio(px, w, a, 0.36f, 0.60f, 0.045f, 0.115f, 215)
        if (topSearch < 0.58f) return 0f
        val topBlue = blueRatio(px, w, a, 0.615f, 0.69f, 0.045f, 0.115f, 50, 155)
        val leftBlue = blueRatio(px, w, a, 0.04f, 0.235f, 0.17f, 0.25f, 50, 155)
        if (topBlue < 0.20f || leftBlue < 0.32f) return 0f
        val topRightDark = darkRatio(px, w, a, 0.855f, 0.96f, 0.045f, 0.115f, 80)
        val leftDark = darkRatio(px, w, a, 0.04f, 0.235f, 0.28f, 0.92f, 95)
        val gutterLuma = 0.5f * (meanLuma(px, w, a, 0.24f, 0.35f, 0.16f, 0.88f) + meanLuma(px, w, a, 0.87f, 0.98f, 0.16f, 0.88f))
        if (topRightDark < 0.40f || leftDark < 0.45f || gutterLuma < 170f) return 0f
        return (0.65f + (topSearch - 0.55f) * 0.35f + (leftBlue - 0.30f) * 0.25f).coerceIn(0f, 1f)
    }

    /** イラストローディング：下端黒帯 + オレンジTip: + 右端スピナー(x=0.954..0.990) */
    private fun evalLoading(hasTipBar: Boolean, tipBlack: Float, botRightSpinner: Float): Float {
        if (!hasTipBar || botRightSpinner < 0.045f) return 0f
        return (0.60f + ((tipBlack - 0.65f) / 0.30f).coerceIn(0f, 1f) * 0.20f + (botRightSpinner / 0.16f).coerceIn(0f, 1f) * 0.20f).coerceIn(0f, 1f)
    }

    /** カスタムルーム(1v1/2v2)：上部暗バー + 下部暗バー + 右下準備(明/鈍黄) + gapL<120 + 赤青差 + 中央明 */
    private fun evalCustomDetail(px: IntArray, w: Int, a: Rect, avgLuma: Float): Pair<Float, String> {
        val topD = darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.088f, 88)
        val bs
