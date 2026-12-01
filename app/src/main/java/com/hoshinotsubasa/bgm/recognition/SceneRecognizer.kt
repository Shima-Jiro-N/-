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
 * 画面の特徴量から場面を判定する（NX769J 実画面ベース改修版）。
 *
 * 主な仕様・改善点：
 *  1. 季節イラスト部分は参照せず、固定UI枠（ヘッダ・チーム赤/青・Tip黒帯・HUD等）のみで判定。
 *  2. ローディング画面（Tip:+右下%表示）は即無音、真っ暗暗転は約2.5秒以上の長いロードのみ無音。
 *  3. 攻略コーナーは動画領域を除いた固定枠で判定し、即無音にする。
 *  4. 訓練所を対戦中から分離（チーム赤/緑バー・タイマー有無と右上コンボ表で切り分け）。
 *  5. バッグ・フレンド申請・ショップ・狐ローディング・戦闘中の誤爆と暗いステージの勝利取りこぼしを解消。
 *  6. 保険用の画面登録機能（SceneTemplates）はそのまま維持。
 */
class SceneRecognizer(
    private val onMessage: ((String) -> Unit)? = null,
    private val onSceneConfirmed: ((DebugScene) -> Unit)? = null
) {
    companion object {
        private const val REQ_PORTRAIT_STOP = 4
        private const val MAX_HISTORY = 40
        private const val HIST = 16
        private const val DARK_LOAD_FRAMES = 7          // 真っ暗画面が約2.5秒以上続いたらローディング無音
        private const val TPL_ON = 0.88f
        private const val TPL_GAP = 0.03f
        private const val TPL_STABLE = 0.80f
        private const val DEFAULT_REG_DELAY_MS = 8000L
        private const val SETTLE_MS = 2000L
        private const val REG_EXPIRE_MS = 8000L
        private const val PRE_BATTLE_MIN_MS = 2500L
        private const val PRE_BATTLE_MAX_MS = 40_000L
        private const val PRE_BATTLE_VS_FRAMES = 2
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
    private var pendingRes: DebugScene? = null
    private var resHoldStartMs = 0L
    private var logoGoneCnt = 0
    private var prevFp: ByteArray? = null
    private var settleUntilMs = 0L
    private var vsFrames = 0
    private var lastTraceMs = 0L
    private val fullRect = Rect()
    @Volatile private var pendingReg: RegReq? = null

    fun reset() {
        confScene = DebugScene.UNCERTAIN; confSinceMs = 0L; hist.clear()
        portraitCnt = 0; darkCnt = 0
        pendingRes = null; resHoldStartMs = 0L; logoGoneCnt = 0
        prevFp = null; pendingReg = null
        settleUntilMs = 0L; vsFrames = 0; lastTraceMs = 0L
    }

    fun requestRegister(scene: DebugScene, delayMs: Long = DEFAULT_REG_DELAY_MS) {
        pendingReg = RegReq(scene, System.currentTimeMillis() + delayMs)
    }

    fun analyze(context: Context, bitmap: Bitmap, avgLuma: Float) {
        val w = bitmap.width; val h = bitmap.height
        if (w <= h) {
            prevFp = null
            darkCnt = 0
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
            prevFp = null
            expireRegistration()
            darkCnt++
            if (pendingRes != null) {
                checkPendingResult(0f, 0f, avgLuma, "${w}x$h", FeatureBreakdown(), context)
            } else if (darkCnt >= DARK_LOAD_FRAMES) {
                val bd = FeatureBreakdown(loadingSilentScore = 1f, detailText = "dark=${darkCnt}F")
                if (nowMs < settleUntilMs) {
                    updateSnapshotOnly(DebugScene.LOADING, 1f, "復帰直後のため判定待ち(暗転ロード)", "${w}x$h", avgLuma, bd, 0, 0)
                } else {
                    step(DebugScene.LOADING, 1f, "長暗転ローディング(${darkCnt}F)", "${w}x$h", avgLuma, bd, context)
                }
            } else {
                val bd = FeatureBreakdown(loadingSilentScore = (darkCnt.toFloat() / DARK_LOAD_FRAMES).coerceIn(0f, 1f), detailText = "dark=${darkCnt}/$DARK_LOAD_FRAMES")
                step(DebugScene.UNCERTAIN, 0f, "暗転フェード待機 (${darkCnt}/$DARK_LOAD_FRAMES)", "${w}x$h", avgLuma, bd, context)
            }
            return
        }
        darkCnt = 0

        val needed = w * h; if (pixelBuf.size != needed) pixelBuf = IntArray(needed)
        bitmap.getPixels(pixelBuf, 0, w, 0, 0, w, h)
        val a = detectActive(pixelBuf, w, h)
        val bStr = "frame=${w}x$h active=[${a.left}..${a.right}]"

        // --- 固定UIからの各特徴量算出 ---
        val tipJetBlack = darkRatio(pixelBuf, w, a, 0.05f, 0.95f, 0.945f, 0.995f, 34)
        val tipText = brightRatio(pixelBuf, w, a, 0.10f, 0.84f, 0.948f, 0.992f, 140)
        val tipOrange = evalOrangePill(pixelBuf, w, a, 0.10f, 0.22f, 0.948f, 0.992f)
        val hasTipBar = tipJetBlack >= 0.65f && (tipText >= 0.015f || tipOrange >= 0.05f)
        val botRightSpinner = brightRatio(pixelBuf, w, a, 0.88f, 0.985f, 0.945f, 0.992f, 150)

        val radar = evalRadar(pixelBuf, w, a)
        val (gauge, gp, rp, hpWhite) = evalGaugeDetail(pixelBuf, w, a)
        val timer = evalTimer(pixelBuf, w, a)
        val boost = evalBoost(pixelBuf, w, a)
        val hasTeamOrTimer = gp >= 0.22f || rp >= 0.22f || timer >= 0.28f

        val bStrong = listOf(radar, gauge, timer, boost).count { it >= 0.40f }
        val hasCoreHud = hasTeamOrTimer && ((radar >= 0.35f && gauge >= 0.30f) || bStrong >= 3)
        val hudRaw = if (hasTeamOrTimer) (radar * 0.34f + gauge * 0.34f + timer * 0.16f + boost * 0.16f).coerceIn(0f, 1f) else 0f
        val hudScore = if (!hasCoreHud && tipJetBlack >= 0.56f) (hudRaw * 0.4f) else hudRaw
        val stbyScore = if (hasCoreHud || tipJetBlack >= 0.56f) 0f else evalStandby(pixelBuf, w, a)
        val battleScore = maxOf(hudScore, stbyScore)
        val isStby = stbyScore > hudScore && stbyScore >= 0.46f

        val trainingScore = if (hasTeamOrTimer || isStby || hasTipBar) 0f else evalTraining(pixelBuf, w, a, boost, hpWhite)
        val guideScore = if (hasCoreHud || isStby || hasTipBar) 0f else evalGuideVideo(pixelBuf, w, a)
        val loadingScore = if (hasCoreHud || isStby || guideScore >= 0.65f) 0f else evalLoading(hasTipBar, tipJetBlack, botRightSpinner)

        val customScore = if (hasCoreHud || isStby || hasTipBar || guideScore >= 0.65f) 0f else evalCustom(pixelBuf, w, a, avgLuma)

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
            hasCoreHud || trainingScore >= 0.55f || guideScore >= 0.65f || loadingScore >= 0.65f -> 0.70f
            customScore >= 0.50f -> 0.60f
            else -> 0f
        }
        val lobbyScore = (maxOf(stdLobby, matchS, succS) - lobbyPenalty).coerceIn(0f, 1f)

        val bpScore = if (hasCoreHud || isStby || hasTipBar || guideScore >= 0.65f || customScore >= 0.50f) 0f else evalBanPick(pixelBuf, w, a, avgLuma)
        val vsScore = if (hasCoreHud || isStby || loadingScore >= 0.65f || guideScore >= 0.65f || customScore >= 0.50f) {
            0f
        } else {
            evalVsAndId(pixelBuf, w, a, hasTipBar, tipJetBlack, botRightSpinner)
        }
        val (vicS, defS, warmD) = if (hasCoreHud || isStby || hudScore >= 0.45f || tipJetBlack >= 0.58f || guideScore >= 0.65f) {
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
            loadingScore >= 0.65f || guideScore >= 0.65f || hasCoreHud || isStby -> null
            tplC >= TPL_ON && tplC >= tplL + TPL_GAP -> DebugScene.CUSTOM_ROOM
            tplL >= TPL_ON && tplL >= tplC + TPL_GAP -> DebugScene.LOBBY
            else -> null
        }

        val detail = "R=${pct(radar)} G=${pct(gauge)} T=${pct(timer)} B=${pct(boost)} tip=${pct(tipJetBlack)} sp=${pct(botRightSpinner)} tr=${pct(trainingScore)} gd=${pct(guideScore)} cust=${pct(customScore)} w=${"%.1f".format(warmD)} tplL=${pct(tplL)}% tplC=${pct(tplC)}%"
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
        } else if (loadingScore >= 0.65f) {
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

            // VS直後のカウントダウン緩和（STANDBYまたは一部HUDが出た直後）
            val inVs = confScene == DebugScene.VS
            val sinceVs = nowMs - confSinceMs
            if (inVs && vsFrames >= PRE_BATTLE_VS_FRAMES && sinceVs >= PRE_BATTLE_MIN_MS && sinceVs <= PRE_BATTLE_MAX_MS &&
                raw != DebugScene.BATTLE && raw != DebugScene.TRAINING &&
                battleScore >= 0.34f && (hasCoreHud || isStby || (hasTeamOrTimer && bStrong >= 1)) &&
                vsScore < 0.30f && lobbyScore < 0.40f && vicS < 0.50f && defS < 0.50f
            ) {
                raw = DebugScene.BATTLE; conf = battleScore; reason = "カウントダウン(VS直後)"
            }

            if (tplScene != null) {
                raw = tplScene
                conf = if (tplScene == DebugScene.CUSTOM_ROOM) tplC else tplL
                reason = "登録画面と一致(${tplScene.label})"
            }
        }

        trace(context, nowMs, raw, lobbyScore, vsScore, bpScore, customScore, battleScore, trainingScore, guideScore, loadingScore, vicS, defS)

        if (nowMs < settleUntilMs) {
            updateSnapshotOnly(raw, conf, "復帰直後のため判定待ち($reason)", bStr, avgLuma, bd, 0, 0)
            return
        }

        step(raw, conf, reason, bStr, avgLuma, bd, context)
    }

    // ---- 確定ルール -------------------------------------------------------------

    private fun needFor(from: DebugScene, to: DebugScene): Need {
        val cold = from == DebugScene.UNCERTAIN || from == DebugScene.OUT_OF_GAME || from == DebugScene.LOADING || from == DebugScene.GUIDE_VIDEO
        val afterResult = from == DebugScene.VICTORY || from == DebugScene.DEFEAT
        return when (to) {
            DebugScene.BATTLE -> when {
                from == DebugScene.VS -> if (vsFrames >= PRE_BATTLE_VS_FRAMES) Need(3, 2) else Need(10, 9)
                from == DebugScene.BAN_PICK -> Need(4, 3)
                cold -> Need(5, 4)
                else -> Need(10, 9)
            }
            DebugScene.TRAINING -> if (from == DebugScene.VS || cold) Need(3, 2) else Need(5, 4)
            DebugScene.LOADING -> if (from == DebugScene.BATTLE) Need(4, 3) else Need(2, 2)
            DebugScene.GUIDE_VIDEO -> if (from == DebugScene.BATTLE) Need(8, 7) else Need(2, 2)
            DebugScene.VS -> if (from == DebugScene.BATTLE || cold) Need(8, 7) else Need(3, 3)
            DebugScene.VICTORY, DebugScene.DEFEAT -> Need(3, 2)
            else -> when {
                from == DebugScene.BATTLE -> Need(8, 6)
                afterResult -> Need(6, 5)
                else -> Need(2, 2)
            }
        }
    }

    private fun recent(scene: DebugScene, n: Int): Int {
        var c = 0
        var i = (hist.size - n).coerceAtLeast(0)
        while (i < hist.size) { if (hist[i] == scene) c++; i++ }
        return c
    }

    private fun step(raw: DebugScene, conf: Float, reason: String, bStr: String, avgLuma: Float, bd: FeatureBreakdown, context: Context) {
        hist.add(raw)
        while (hist.size > HIST) hist.removeAt(0)
        if (raw == DebugScene.VS && confScene == DebugScene.VS) vsFrames++

        val isRes = raw == DebugScene.VICTORY || raw == DebugScene.DEFEAT
        // 勝利・敗北は「対戦中」からしか遷移しない（メニュー等での誤爆を完全防止）
        val resInvalid = isRes && confScene != DebugScene.BATTLE
        // 勝敗確定後はロビー・カスタム等へ戻るまでVS遷移禁止（戦後ローディングでのVS誤爆防止）
        val postResVsInvalid = raw == DebugScene.VS && (confScene == DebugScene.VICTORY || confScene == DebugScene.DEFEAT)

        if (raw == DebugScene.UNCERTAIN || raw == confScene || resInvalid || postResVsInvalid) {
            updateSnapshotOnly(raw, conf, reason, bStr, avgLuma, bd, 0, 0)
            return
        }

        val n = needFor(confScene, raw)
        val c = recent(raw, n.win)
        if (c < n.need) {
            updateSnapshotOnly(raw, conf, reason, bStr, avgLuma, bd, c, n.need)
            return
        }

        val now = System.currentTimeMillis()
        val from = confScene
        hist.clear()
        if (isRes) {
            pendingRes = raw; resHoldStartMs = now; logoGoneCnt = 0
            confScene = DebugScene.RESULT_HOLD; confSinceMs = now
            recordAndNotify("勝敗ロゴ検知(${raw.label})→停止", conf, "ロゴ検知でBGM停止(消去待ち)", bStr, avgLuma, bd, context, n.need, n.need)
            return
        }
        confScene = raw; confSinceMs = now
        if (raw == DebugScene.VS) vsFrames = 0
        recordAndNotify("${raw.label} (${pct(conf)}% / $reason) ←${from.label}", conf, reason, bStr, avgLuma, bd, context, n.need, n.need)
    }

    private fun checkPendingResult(vicS: Float, defS: Float, avgLuma: Float, bStr: String, bd: FeatureBreakdown, context: Context) {
        if (vicS < 0.38f && defS < 0.38f) logoGoneCnt++ else logoGoneCnt = 0
        val elapsed = System.currentTimeMillis() - resHoldStartMs
        if (logoGoneCnt >= 2 || elapsed >= 2300L) {
            val target = pendingRes ?: return
            pendingRes = null; logoGoneCnt = 0
            confScene = target; confSinceMs = System.currentTimeMillis(); hist.clear()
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
        lobby: Float, vs: Float, bp: Float, cust: Float, batt: Float, train: Float, guide: Float, load: Float, vic: Float, dfs: Float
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
            "$t 現在=${confScene.label} 生=${raw.label} ロ${pct(lobby)} カ${pct(cust)} BP${pct(bp)} VS${pct(vs)} 戦${pct(batt)} 訓${pct(train)} 攻${pct(guide)} 読${pct(load)} 勝${pct(vic)} 敗${pct(dfs)}"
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

    /** 訓練所：左下Boost + 左上白HP + 右上の暗半透明ダメージ表（赤/緑チームバーとタイマーは無し） */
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

    /** イラストローディング：上部の絵は見ず、下端の純黒Tip:帯と右下%スピナーだけで判定 */
    private fun evalLoading(hasTipBar: Boolean, tipJetBlack: Float, botRightSpinner: Float): Float {
        if (!hasTipBar || botRightSpinner < 0.025f) return 0f
        return (0.60f + ((tipJetBlack - 0.65f) / 0.30f).coerceIn(0f, 1f) * 0.20f + (botRightSpinner / 0.12f).coerceIn(0f, 1f) * 0.20f).coerceIn(0f, 1f)
    }

    /** カスタムルーム(1V1/2V2/準備後/まもなく戦闘開始)：上部暗バー + 左上チーム赤 + 右上チーム青 + 中央ルーム名枠 */
    private fun evalCustom(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        if (avgLuma < 40f) return 0f
        val topD = darkRatio(px, w, a, 0.05f, 0.95f, 0.005f, 0.090f, 85)
        if (topD < 0.42f) return 0f
        val redRatio = darkRedRatio(px, w, a, 0.06f, 0.32f, 0.105f, 0.165f)
        val blueRatioVal = darkBlueRatio(px, w, a, 0.68f, 0.94f, 0.105f, 0.165f)
        val leftRB = meanRB(px, w, a, 0.06f, 0.32f, 0.105f, 0.165f)
        val rightRB = meanRB(px, w, a, 0.68f, 0.94f, 0.105f, 0.165f)
        if (redRatio < 0.22f || blueRatioVal < 0.22f || leftRB < 10f || rightRB > -10f) return 0f
        val midHdrD = darkRatio(px, w, a, 0.35f, 0.65f, 0.105f, 0.175f, 85)
        if (midHdrD < 0.38f) return 0f
        val rScore = ((redRatio - 0.15f) / 0.35f).coerceIn(0f, 1f)
        val bScore = ((blueRatioVal - 0.15f) / 0.35f).coerceIn(0f, 1f)
        return (0.45f + rScore * 0.20f + bScore * 0.20f + ((midHdrD - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.15f).coerceIn(0f, 1f)
    }

    private fun evalMatching(px: IntArray, w: Int, a: Rect, topY: Float, brY: Float): Float {
        val brD = darkRatio(px, w, a, 0.74f, 0.96f, 0.74f, 0.89f, 65)
        val tmD = darkRatio(px, w, a, 0.42f, 0.58f, 0.01f, 0.08f, 60)
        val mA = if (topY >= 0.45f && brY < 0.15f && brD >= 0.45f) (topY * 0.45f + ((brD - 0.35f) / 0.45f).coerceIn(0f, 1f) * 0.55f) else 0f
        val mB = if (tmD >= 0.55f && brY < 0.15f && evalLemon(px, w, a, 0.14f, 0.30f, 0.01f, 0.08f) >= 0.35f) 0.65f else 0f
        return maxOf(mA, mB)
    }

    private fun evalMatchSuccess(px: IntArray, w: Int, a: Rect): Float {
        val bs = minOf(
            ((darkRatio(px, w, a, 0.05f, 0.22f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f),
            ((darkRatio(px, w, a, 0.78f, 0.95f, 0.25f, 0.68f, 80) - 0.35f) / 0.45f).coerceIn(0f, 1f)
        )
        val btn = evalLemon(px, w, a, 0.33f, 0.76f, 0.69f, 0.79f)
        return if (bs >= 0.35f && btn >= 0.35f && darkRatio(px, w, a, 0.72f, 0.96f, 0.86f, 0.98f, 95) >= 0.25f) (bs * 0.45f + btn * 0.55f) else 0f
    }

    /** BAN/PICK (1V1/2V2 × BAN/PICK 全4パターン対応) */
    private fun evalBanPick(px: IntArray, w: Int, a: Rect, avgLuma: Float): Float {
        val gapL = 0.5f * (meanLuma(px, w, a, 0.24f, 0.35f, 0.005f, 0.07f) + meanLuma(px, w, a, 0.65f, 0.76f, 0.005f, 0.07f))
        if (gapL < 135f || avgLuma < 100f) return 0f
        val botD = darkRatio(px, w, a, 0.25f, 0.70f, 0.89f, 0.99f, 85)
        if (botD < 0.48f) return 0f
        val sideDark = minOf(darkRatio(px, w, a, 0.08f, 0.24f, 0.26f, 0.78f, 105), darkRatio(px, w, a, 0.76f, 0.92f, 0.26f, 0.78f, 105))
        if (sideDark < 0.35f) return 0f
        val chatS = ((brightRatio(px, w, a, 0.02f, 0.24f, 0.89f, 0.97f, 180) - 0.08f) / 0.30f).coerceIn(0f, 1f)
        val confirmBtn = evalOliveOrYellow(px, w, a, 0.74f, 0.97f, 0.90f, 0.97f)
        if (chatS < 0.12f || confirmBtn < 0.18f) return 0f
        return (
            ((gapL - 130f) / 45f).coerceIn(0f, 1f) * 0.28f +
                ((botD - 0.42f) / 0.45f).coerceIn(0f, 1f) * 0.22f +
                ((sideDark - 0.30f) / 0.45f).coerceIn(0f, 1f) * 0.22f +
                chatS * 0.14f + confirmBtn * 0.14f
            ).coerceIn(0f, 1f)
    }

    /** 個人IDカード(1V1/2V2) 〜 VS画面(1V1/2V2/訓練場)。フレンド申請・ローディングを確実に除外 */
    private fun evalVsAndId(px: IntArray, w: Int, a: Rect, hasTipBar: Boolean, tipJetBlack: Float, botRightSpinner: Float): Float {
        if (!hasTipBar || botRightSpinner >= 0.02f) return 0f
        val tipS = ((tipJetBlack - 0.55f) / 0.35f).coerceIn(0f, 1f)
        val lw = maxOf(meanRB(px, w, a, 0.35f, 0.47f, 0.14f, 0.82f), meanRB(px, w, a, 0.12f, 0.44f, 0.15f, 0.82f))
        val rc = maxOf(-meanRB(px, w, a, 0.53f, 0.65f, 0.14f, 0.82f), -meanRB(px, w, a, 0.56f, 0.88f, 0.15f, 0.82f))
        val sp = minOf(((lw - 12f) / 30f).coerceIn(0f, 1f), ((rc - 12f) / 30f).coerceIn(0f, 1f))
        val vsW = ((brightRatio(px, w, a, 0.43f, 0.57f, 0.34f, 0.58f, 200) - 0.10f) / 0.25f).coerceIn(0f, 1f)
        val vsMode = if (sp >= 0.25f || (sp >= 0.15f && vsW >= 0.40f)) (sp * 0.55f + tipS * 0.30f + vsW * 0.15f) else 0f

        val midGapD = darkRatio(px, w, a, 0.475f, 0.525f, 0.12f, 0.85f, 95)
        val cardHdr = darkRatio(px, w, a, 0.28f, 0.44f, 0.26f, 0.50f, 75)
        val lrDiff = meanRB(px, w, a, 0.14f, 0.46f, 0.12f, 0.86f) - meanRB(px, w, a, 0.54f, 0.86f, 0.12f, 0.86f)
        val badgeY = maxOf(evalLemon(px, w, a, 0.34f, 0.48f, 0.065f, 0.115f), evalLemon(px, w, a, 0.34f, 0.48f, 0.24f, 0.30f))
        val idS = if (midGapD >= 0.35f && cardHdr >= 0.20f && (lrDiff >= 10f || badgeY >= 0.18f)) {
            val splitS = ((lrDiff - 6f) / 22f).coerceIn(0f, 1f)
            (tipS * 0.35f + ((midGapD - 0.25f) / 0.45f).coerceIn(0f, 1f) * 0.25f + maxOf(splitS, badgeY) * 0.40f).coerceIn(0f, 1f)
        } else 0f
        return maxOf(vsMode, idS)
    }

    /** STANDBY (3-2-1-GO)：上下のオレンジラインと中央帯の相対暗さで、明るいステージでも確実に拾う */
    private fun evalStandby(px: IntArray, w: Int, a: Rect): Float {
        val topLine = maxHorizOrangeRow(px, w, a, 0.456f, 0.478f)
        val botLine = maxHorizOrangeRow(px, w, a, 0.522f, 0.544f)
        val lineScore = minOf(topLine, botLine)
        if (lineScore < 0.22f) return 0f

        val bandL = 0.5f * (meanLuma(px, w, a, 0.08f, 0.35f, 0.478f, 0.522f) + meanLuma(px, w, a, 0.65f, 0.92f, 0.478f, 0.522f))
        val aboveL = 0.5f * (meanLuma(px, w, a, 0.08f, 0.35f, 0.38f, 0.44f) + meanLuma(px, w, a, 0.65f, 0.92f, 0.38f, 0.44f))
        val belowL = 0.5f * (meanLuma(px, w, a, 0.08f, 0.35f, 0.56f, 0.62f) + meanLuma(px, w, a, 0.65f, 0.92f, 0.56f, 0.62f))
        val contrastS = (((0.5f * (aboveL + belowL) - bandL) - 8f) / 35f).coerceIn(0f, 1f)
        val darkFallback = ((105f - bandL) / 40f).coerceIn(0f, 1f)
        val bandScore = maxOf(contrastS, darkFallback)
        if (bandScore < 0.22f) return 0f

        val cs = ((brightRatio(px, w, a, 0.43f, 0.57f, 0.39f, 0.61f, 175) - 0.03f) / 0.18f).coerceIn(0f, 1f)
        if (cs < 0.12f) return 0f

        return ((lineScore / 0.70f).coerceIn(0f, 1f) * 0.45f + bandScore * 0.35f + cs * 0.20f).coerceIn(0f, 1f)
    }

    /** 勝利・敗北ロゴ：背景の暗壁や青シールドに左右されないよう中央菱形＋コア帯を中心に判定 */
    private fun evalResult(px: IntArray, w: Int, a: Rect): List<Float> {
        val wd = meanRB(px, w, a, 0.26f, 0.74f, 0.41f, 0.59f) - 0.5f * (
            meanRB(px, w, a, 0.26f, 0.74f, 0.16f, 0.28f) + meanRB(px, w, a, 0.26f, 0.74f, 0.72f, 0.84f)
            )
        val centerL = meanLuma(px, w, a, 0.28f, 0.72f, 0.43f, 0.57f)
        if (centerL < 75f) return listOf(0f, 0f, wd)

        var ct = 0; var wt = 0; var ce = 0
        forEachS(a, 0.39f, 0.61f, 0.44f, 0.56f) { x, y ->
            val c = px[y * w + x]
            val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 200) wt++
            if (x + 1 < w) {
                val c2 = px[y * w + x + 1]
                if (abs(l - (((c2 shr 16) and 0xFF) + ((c2 shr 8) and 0xFF) + (c2 and 0xFF)) / 3) >= 42) ce++
            }
            ct++
        }
        val csh = (if (ct > 0) ((wt.toFloat() / ct) / 0.20f).coerceIn(0f, 1f) else 0f) * 0.55f +
            (if (ct > 0) ((ce.toFloat() / ct) / 0.13f).coerceIn(0f, 1f) else 0f) * 0.45f
        if (csh < 0.38f) return listOf(0f, 0f, wd)

        val (topG, topB) = evalDiamondColors(px, w, a, 0.25f, 0.40f)
        val (botG, botB) = evalDiamondColors(px, w, a, 0.60f, 0.75f)
        val gs = minOf(topG, botG) * 0.45f + maxOf(topG, botG) * 0.55f
        val bs = minOf(topB, botB) * 0.45f + maxOf(topB, botB) * 0.55f

        val vic = if ((wd >= 10f && gs >= 0.45f) || (wd >= 4f && gs >= 0.68f)) {
            (csh * 0.35f + ((wd - 6f) / 22f).coerceIn(0f, 1f) * 0.30f + gs * 0.35f).coerceIn(0f, 1f)
        } else 0f
        val def = if ((wd <= -10f && bs >= 0.45f) || (wd <= -4f && bs >= 0.68f)) {
            (csh * 0.35f + ((-wd - 6f) / 22f).coerceIn(0f, 1f) * 0.30f + bs * 0.35f).coerceIn(0f, 1f)
        } else 0f
        return listOf(vic, def, wd)
    }

    private fun evalDiamondColors(px: IntArray, w: Int, a: Rect, y0: Float, y1: Float): Pair<Float, Float> {
        var dt = 0; var gc = 0; var bc = 0
        forEachS(a, 0.42f, 0.58f, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 165 && g >= 115 && b <= 115 && (r - b) >= 60) gc++
            if (b >= 145 && (b - r) >= 18) bc++
            dt++
        }
        return if (dt == 0) 0f to 0f else ((gc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f) to ((bc.toFloat() / dt) / 0.16f).coerceIn(0f, 1f)
    }

    private fun maxHorizOrangeRow(px: IntArray, w: Int, a: Rect, ry0: Float, ry1: Float): Float {
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1)
        val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        val lx0 = (a.left + (a.width() * 0.05f).toInt()).coerceIn(a.left, a.right - 1)
        val lx1 = (a.left + (a.width() * 0.36f).toInt()).coerceIn(lx0 + 1, a.right)
        val rx0 = (a.left + (a.width() * 0.64f).toInt()).coerceIn(a.left, a.right - 1)
        val rx1 = (a.left + (a.width() * 0.95f).toInt()).coerceIn(rx0 + 1, a.right)
        var best = 0f
        var y = y0
        while (y < y1) {
            var t = 0; var oc = 0
            var x = lx0; while (x < lx1) { val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 130 && (r - b) >= 38 && (r - g) >= 12) oc++; t++; x += 2 }
            x = rx0; while (x < rx1) { val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF; if (r >= 130 && (r - b) >= 38 && (r - g) >= 12) oc++; t++; x += 2 }
            if (t > 0) { val ratio = oc.toFloat() / t; if (ratio > best) best = ratio }
            y++
        }
        return best
    }

    private fun evalLemon(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var yc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 175 && g >= 165 && b <= 95 && (r - b) >= 80 && abs(r - g) <= 45) yc++; t++
        }
        return if (t == 0) 0f else ((yc.toFloat() / t) / 0.22f).coerceIn(0f, 1f)
    }

    private fun evalOliveOrYellow(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var oc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 105 && g >= 100 && (r + g) / 2 - b >= 40 && abs(r - g) <= 45) oc++; t++
        }
        return if (t == 0) 0f else ((oc.toFloat() / t) / 0.35f).coerceIn(0f, 1f)
    }

    private fun evalSoftYellow(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var yc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 150 && g >= 140 && b <= 135 && (r - b) >= 32 && abs(r - g) <= 45) yc++; t++
        }
        return if (t == 0) 0f else ((yc.toFloat() / t) / 0.12f).coerceIn(0f, 1f)
    }

    private fun evalOrangePill(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var oc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 160 && (r - b) >= 60 && (r - g) >= 18) oc++; t++
        }
        return if (t == 0) 0f else ((oc.toFloat() / t) / 0.08f).coerceIn(0f, 1f)
    }

    private fun blueRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float, minDiff: Int, minB: Int): Float {
        var t = 0; var bc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val b = c and 0xFF
            if (b >= minB && (b - r) >= minDiff) bc++; t++
        }
        return if (t > 0) bc.toFloat() / t else 0f
    }

    private fun darkRedRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var rc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r >= 68 && (r - b) >= 20 && (r - g) >= 14) rc++; t++
        }
        return if (t > 0) rc.toFloat() / t else 0f
    }

    private fun darkBlueRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var t = 0; var bc = 0
        forEachS(a, x0, x1, y0, y1) { x, y ->
            val c = px[y * w + x]; val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (b >= 68 && (b - r) >= 20 && (b - g) >= 8) bc++; t++
        }
        return if (t > 0) bc.toFloat() / t else 0f
    }

    private fun evalBotMenu(px: IntArray, w: Int, a: Rect): Float {
        var t = 0; var br = 0; var dk = 0
        forEachS(a, 0.52f, 0.96f, 0.89f, 0.985f) { x, y ->
            val c = px[y * w + x]
            val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3
            if (l >= 180) br++ else if (l < 85) dk++
            t++
        }
        return if (t == 0) 0f else (((br.toFloat() / t) / 0.16f).coerceIn(0f, 1f) * 0.5f + ((dk.toFloat() / t) / 0.25f).coerceIn(0f, 1f) * 0.5f)
    }

    private fun meanRB(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var s = 0f; var c = 0
        forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; s += ((p shr 16) and 0xFF) - (p and 0xFF); c++ }
        return if (c > 0) s / c else 0f
    }

    private fun meanLuma(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float): Float {
        var s = 0f; var c = 0
        forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; s += (((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3f; c++ }
        return if (c > 0) s / c else 0f
    }

    private fun darkRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float, thr: Int): Float {
        var t = 0; var d = 0
        forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 < thr) d++; t++ }
        return if (t > 0) d.toFloat() / t else 0f
    }

    private fun brightRatio(px: IntArray, w: Int, a: Rect, x0: Float, x1: Float, y0: Float, y1: Float, thr: Int): Float {
        var t = 0; var b = 0
        forEachS(a, x0, x1, y0, y1) { x, y -> val p = px[y * w + x]; if ((((p shr 16) and 0xFF) + ((p shr 8) and 0xFF) + (p and 0xFF)) / 3 >= thr) b++; t++ }
        return if (t > 0) b.toFloat() / t else 0f
    }

    private inline fun forEachS(a: Rect, rx0: Float, rx1: Float, ry0: Float, ry1: Float, block: (Int, Int) -> Unit) {
        val x0 = (a.left + (a.width() * rx0).toInt()).coerceIn(a.left, a.right - 1)
        val x1 = (a.left + (a.width() * rx1).toInt()).coerceIn(x0 + 1, a.right)
        val y0 = (a.top + (a.height() * ry0).toInt()).coerceIn(a.top, a.bottom - 1)
        val y1 = (a.top + (a.height() * ry1).toInt()).coerceIn(y0 + 1, a.bottom)
        var y = y0; while (y < y1) { var x = x0; while (x < x1) { block(x, y); x += 2 }; y += 2 }
    }

    private fun pct(v: Float): Int = (v * 100).toInt().coerceIn(0, 100)
}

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
