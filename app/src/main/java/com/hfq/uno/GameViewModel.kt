package com.hfq.uno

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hfq.uno.engine.BotAction
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.PlayError
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoBot
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoPlayer
import com.hfq.uno.i18n.PlayerNames
import com.hfq.uno.i18n.tr
import com.hfq.uno.net.Mp
import com.hfq.uno.net.MpHostBridge
import com.hfq.uno.net.RemoteHuman
import com.hfq.uno.ui.CardFlightTiming
import com.hfq.uno.ui.CardFlightUi
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.GameUi
import com.hfq.uno.ui.PlayerUi
import com.hfq.uno.ui.Screen
import com.hfq.uno.ui.flightWaves
import com.hfq.uno.ui.flightsFromEvents
import com.hfq.uno.ui.formatEvent
import com.hfq.uno.ui.gameUiFromSnapshot
import com.hfq.uno.ui.nextDeckCount
import com.hfq.uno.ui.pendingDrawCards
import com.hfq.uno.ui.playErrorText
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 单机/房主权威 VM：本地跑完整引擎、机器人、UNO 抢喊窗口和 +4 挑战计时；
 * 联机时把每个客人的脱敏快照广播出去，远程动作从这里落账。
 */
class GameViewModel(app: Application) : AndroidViewModel(app), MpHostBridge {
    var ui by mutableStateOf(GameUi())
        private set

    private var engine: UnoEngine? = null
    private var bot: UnoBot? = null
    private var mpMode = false
    private var remoteHumanSeats = emptySet<Int>()

    private var driveJob: Job? = null
    private var animationJob: Job? = null
    private var animationBusy = false
    private var currentFlights: List<CardFlightUi> = emptyList()
    private var flightIdSeq = 0L
    private var toastJob: Job? = null
    private var toastText: String? = null

    private val unoSafeJobs = HashMap<Int, Job>()
    /** 动画期间新产生的罚抽飞牌先排在这里，等当前这批播完接着播，不打断当前动画。 */
    private val extraFlights = ArrayDeque<CardFlightUi>()
    private val botCallJobs = HashMap<Int, Job>()
    private val catchJobs = HashMap<Int, Job>()
    /** 已经过了 100ms 保护期、允许别人点击抢喊的座位，由房主统一计时并下发。 */
    private val catchableSeats = HashSet<Int>()
    private val catchArmJobs = HashMap<Int, Job>()
    private var challengeTimerJob: Job? = null
    private var challengeTimerId = -1

    /** 联机回合倒计时：房主权威计时，客人只按快照里的剩余毫秒本地播放。 */
    private var turnTimerJob: Job? = null
    private var turnTimerDeadline = 0L
    private var turnTimerRound = -1
    private var turnTimerSeat = -1

    /** 跨局保留的完整日志，供牌桌左上角的日志面板展开查看。 */
    private val sessionLog = ArrayDeque<String>()
    private var syncedLogRound = -1
    private var syncedLogCount = 0
    private var unoBurstSeq = 0L
    private var unoBurstSeen = 0
    private var unoBurstSeat = -1
    private var unoBurstCatch = false

    fun startGame(
        name: String,
        avatar: String,
        playerCount: Int,
        difficulty: Difficulty,
        mode: GameMode = GameMode.CLASSIC,
    ) {
        resetRuntime()
        mpMode = false
        remoteHumanSeats = emptySet()
        val config = UnoConfig(
            playerCount = playerCount.coerceIn(2, 12),
            startingHand = 7,
            difficulty = difficulty,
            mode = mode,
        )
        val e = UnoEngine(config)
        e.players[0].name = name.ifBlank { PlayerNames.random() }
        e.players[0].avatar = avatar.ifBlank { "🙂" }
        e.players[0].isHuman = true
        val names = PlayerNames.botPool().filter { it != e.players[0].name }
        val avatars = PlayerNames.botAvatars()
        for (i in 1 until e.players.size) {
            e.players[i].isHuman = false
            e.players[i].name = names.getOrElse(i - 1) { tr(R.string.bot_name, i) }
            e.players[i].avatar = avatars[(i - 1) % avatars.size]
        }
        engine = e
        bot = UnoBot(difficulty)
        e.startRound()
        refresh()
        drive()
    }

    override fun startMpGame(config: UnoConfig, humans: List<RemoteHuman>) {
        resetRuntime()
        mpMode = true
        remoteHumanSeats = humans.map { it.seat }.toSet()
        Mp.get(getApplication()).hostBridge = this
        val e = UnoEngine(config)
        val prefs = getApplication<Application>().getSharedPreferences("uno_lobby", Context.MODE_PRIVATE)
        val hostName = PlayerNames.resolveSaved(prefs.getString("nickname", ""))
        val hostAvatar = prefs.getString("avatar", "").orEmpty().ifBlank { "🙂" }
        e.players[0].name = hostName
        e.players[0].avatar = hostAvatar
        e.players[0].isHuman = true
        humans.forEach { h ->
            e.players.getOrNull(h.seat)?.let { p ->
                p.name = h.name
                p.avatar = h.avatar
                p.isHuman = true
            }
        }
        val humansTotal = humans.size + 1
        val avatars = PlayerNames.botAvatars()
        // 机器人也用名字池，避免出现「机器人 11」这种占位名。
        val usedNames = e.players.filter { it.isHuman }.map { it.name }.toMutableSet()
        val botNames = PlayerNames.botPool().filter { usedNames.add(it) }.toMutableList()
        for (i in humansTotal until e.players.size) {
            val botNumber = i - humansTotal + 1
            e.players[i].isHuman = false
            e.players[i].name = botNames.removeFirstOrNull() ?: tr(R.string.bot_name, botNumber)
            e.players[i].avatar = avatars[(botNumber - 1) % avatars.size]
        }
        engine = e
        bot = UnoBot(config.difficulty)
        e.startRound()
        refresh()
        drive()
    }

    fun registerAsHostBridge() {
        Mp.get(getApplication()).hostBridge = this
    }

    private fun resetRuntime() {
        driveJob?.cancel()
        driveJob = null
        animationJob?.cancel()
        animationJob = null
        animationBusy = false
        currentFlights = emptyList()
        toastJob?.cancel()
        toastJob = null
        toastText = null
        unoSafeJobs.values.forEach { it.cancel() }
        unoSafeJobs.clear()
        botCallJobs.values.forEach { it.cancel() }
        botCallJobs.clear()
        catchJobs.values.forEach { it.cancel() }
        catchJobs.clear()
        extraFlights.clear()
        catchArmJobs.values.forEach { it.cancel() }
        catchArmJobs.clear()
        catchableSeats.clear()
        challengeTimerJob?.cancel()
        challengeTimerJob = null
        challengeTimerId = -1
        turnTimerJob?.cancel()
        turnTimerJob = null
        turnTimerDeadline = 0L
        turnTimerRound = -1
        turnTimerSeat = -1
        sessionLog.clear()
        syncedLogRound = -1
        syncedLogCount = 0
        unoBurstSeq = 0L
        unoBurstSeen = 0
        unoBurstSeat = -1
        unoBurstCatch = false
    }

    // ---------- 本地玩家操作 ----------

    fun playCard(index: Int, color: UnoColor? = null) {
        if (animationBusy) return
        val e = engine ?: return
        val before = e.events.size
        val result = e.playCard(0, index, color)
        if (!result.ok) {
            showError(result.error)
            return
        }
        afterMutation(before)
    }

    fun drawCard() {
        if (animationBusy) return
        val e = engine ?: return
        val before = e.events.size
        val result = e.drawCard(0)
        if (!result.ok) {
            showError(result.error)
            return
        }
        afterMutation(before)
    }

    fun pass() {
        if (animationBusy) return
        val e = engine ?: return
        val before = e.events.size
        val result = e.passAfterDraw(0)
        if (!result.ok) {
            showError(result.error)
            return
        }
        afterMutation(before)
    }

    /**
     * 自己的 UNO 按钮在飞行动画期间也保持可点，点击立即生效：
     * 喊 UNO 只改引擎状态、不产生飞牌，所以不需要等动画结束。
     */
    fun callUno() {
        val e = engine ?: return
        if (e.players.getOrNull(0)?.needsUnoCall != true) return
        val result = e.declareUno(0)
        if (!result.ok) {
            showError(result.error)
            return
        }
        // 只刷新状态，不打断正在播放的飞牌动画。
        refresh()
    }

    /** 抢喊立即结算；罚抽飞牌会追加到当前动画队列后面，不打断正在播的牌。 */
    fun catchUno(targetSeat: Int) {
        val e = engine ?: return
        catchUnoNow(e, 0, targetSeat)
    }

    private fun catchUnoNow(e: UnoEngine, catcherSeat: Int, targetSeat: Int) {
        if (e.players.getOrNull(targetSeat)?.needsUnoCall != true) return
        // 头像变红之前不结算抢喊：保证目标自己的 UNO 按钮至少早 100ms 出现。
        if (targetSeat !in catchableSeats) return
        if (e.challenge != null) return
        val before = e.events.size
        val result = e.catchUno(catcherSeat, targetSeat)
        if (!result.ok) {
            if (catcherSeat == 0) showError(result.error)
            return
        }
        // 被抢后红框要立刻消失、抢喊特效也立刻开始，不等罚抽的飞牌动画。
        if (animationBusy) {
            settleDuringAnimation(before)
        } else {
            refresh()
            afterMutation(before)
        }
    }

    fun respondChallenge(challengeIt: Boolean) {
        if (animationBusy) return
        val e = engine ?: return
        val before = e.events.size
        val result = e.respondChallenge(0, challengeIt)
        if (!result.ok) {
            showError(result.error)
            return
        }
        afterMutation(before)
    }

    /** No Mercy：出 7 后选择换牌对象。选择本身只换状态不打断飞牌，动画期间也立即生效。 */
    fun chooseSwapTarget(targetSeat: Int) {
        val e = engine ?: return
        val before = e.events.size
        val result = e.chooseSwapTarget(0, targetSeat)
        if (!result.ok) {
            showError(result.error)
            return
        }
        // 选完立刻收起选择面板，让下面的换牌飞行动画看得见。
        if (ui.pendingSwapSeat >= 0) ui = ui.copy(pendingSwapSeat = -1)
        if (animationBusy) settleDuringAnimation(before) else afterMutation(before)
    }

    /** No Mercy：颜色轮盘选择要翻出的颜色。同换牌，动画期间也立即结算。 */
    fun chooseRouletteColor(color: UnoColor) {
        val e = engine ?: return
        val before = e.events.size
        val result = e.chooseRouletteColor(0, color)
        if (!result.ok) {
            showError(result.error)
            return
        }
        // 选完立刻收起轮盘面板：抽到的牌要一张张飞进手牌，不能被面板挡住。
        if (ui.rouletteSeat >= 0) ui = ui.copy(rouletteSeat = -1)
        if (animationBusy) settleDuringAnimation(before) else afterMutation(before)
    }

    fun nextRound() {
        if (animationBusy) return
        val e = engine ?: return
        if (e.phase != RoundPhase.ROUND_OVER) return
        e.startRound()
        refresh()
        drive()
    }

    fun leaveToLobby() {
        resetRuntime()
        if (mpMode) {
            mpMode = false
            Mp.get(getApplication()).hostLeave()
        }
        engine = null
        remoteHumanSeats = emptySet()
        ui = GameUi()
    }

    // 仅 debug 包通过广播调用，真机检查 UNO 按钮与 +4 挑战弹窗。
    fun debugUnoBurst(seat: Int = 0, isCatch: Boolean = false) {
        unoBurstSeq++
        unoBurstSeat = seat
        unoBurstCatch = isCatch
        refresh()
    }

    /** 仅 debug 包：模拟远端真人抢 UNO，复用 applyRemoteUno 的完整处理路径。 */
    fun debugRemoteCatch(catcherSeat: Int = 1, targetSeat: Int = 0) {
        val e = engine ?: return
        if (catcherSeat == targetSeat) return
        if (e.players.getOrNull(catcherSeat) == null) return
        if (e.players.getOrNull(targetSeat) == null) return
        viewModelScope.launch {
            if (e.players[targetSeat].needsUnoCall.not()) {
                e.debugGiveOneCard(targetSeat)
            }
            catchableSeats += targetSeat
            refresh()
            handleRemoteUno(catcherSeat, targetSeat)
        }
    }

    fun debugGiveOneCard(seat: Int) {
        if (engine?.debugGiveOneCard(seat) == true) {
            refresh()
            drive()
        }
    }

    /** 仅 debug 包：把手牌补到指定张数，检查堆叠与横向滑动。 */
    fun debugFillHand(seat: Int = 0, total: Int = 18) {
        if (engine?.debugFillHand(seat, total) == true) {
            refresh()
        }
    }

    fun debugForceChallenge() {
        if (engine?.debugForceDrawFourChallenge(0) == true) {
            refresh()
            drive()
        }
    }

    fun debugForcePenalty(total: Int = 2) {
        if (engine?.debugForcePenalty(0, total) == true) {
            refresh()
        }
    }

    fun debugGiveWildCards() {
        if (engine?.debugGiveWildCards(0) == true) {
            refresh()
        }
    }

    /** 仅 debug：直接开一局 4 人 No Mercy，检查深色牌面。 */
    fun debugNoMercyGame() {
        startGame("You", "🙂", 4, Difficulty.NORMAL, GameMode.NO_MERCY)
    }

    fun debugMercyHand() {
        if (engine?.debugGiveNoMercyCards(0) == true) {
            refresh()
        }
    }

    fun debugSwapChoice(seat: Int = 0) {
        if (engine?.debugForceSwap(seat) == true) {
            refresh()
            // 机器人座位会自动按正常思考延迟选目标，不会卡在等待状态。
            drive()
        }
    }

    /** 仅 debug：把牌堆削减到指定张数，检查摸空回洗的动画。 */
    fun debugTrimDeck(keep: Int = 3) {
        if (engine?.debugTrimDrawPile(keep) == true) {
            refresh()
        }
    }

    /** 仅 debug：直接淘汰某个座位，检查头像上的淘汰标记。 */
    fun debugEliminate(seat: Int = 1) {
        if (engine?.debugEliminate(seat) == true) {
            refresh()
        }
    }

    /** 仅 debug：直接播一次 0 传牌，检查所有人的迷你手牌同时飞。 */
    fun debugPassHands() {
        val e = engine ?: return
        val before = e.events.size
        if (!e.debugForcePass(0)) return
        afterMutation(before)
    }

    fun debugRouletteChoice(seat: Int = 0) {
        if (engine?.debugForceRoulette(seat) == true) {
            refresh()
            // 机器人座位会自动按正常思考延迟选色，不会卡在等待状态。
            drive()
        }
    }

    fun debugFinishRound() {
        if (engine?.debugFinishRound(0) == true) {
            refresh()
            drive()
        }
    }

    private fun showError(error: PlayError) {
        val text = playErrorText(error).ifBlank { return }
        toastText = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(2600)
            toastText = null
            ui = ui.copy(toast = null)
        }
        ui = ui.copy(toast = text)
    }

    // ---------- 联机（客人动作） ----------

    /**
     * 客人动作在飞行动画中到达时不能静默丢弃：丢弃后界面毫无反馈，
     * 客人会一直锁在等待里（挑战要等 18 秒超时、出牌要等回合超时）。
     * 这里等动画播完再重放，各入口自带座位/阶段校验，过期动作自动失效。
     */
    private fun deferRemote(action: () -> Unit) {
        viewModelScope.launch {
            awaitIdle()
            action()
        }
    }

    override fun applyRemotePlay(seat: Int, cardIndex: Int, color: UnoColor?) {
        if (animationBusy) {
            deferRemote { applyRemotePlay(seat, cardIndex, color) }
            return
        }
        val e = engine ?: return
        if (!mpMode || e.phase != RoundPhase.PLAYING || e.currentSeat != seat) return
        val before = e.events.size
        val result = e.playCard(seat, cardIndex, color)
        if (result.ok) afterMutation(before)
    }

    override fun applyRemoteDraw(seat: Int) {
        if (animationBusy) {
            deferRemote { applyRemoteDraw(seat) }
            return
        }
        val e = engine ?: return
        if (!mpMode || e.currentSeat != seat) return
        val before = e.events.size
        if (e.drawCard(seat).ok) afterMutation(before)
    }

    override fun applyRemotePass(seat: Int) {
        if (animationBusy) {
            deferRemote { applyRemotePass(seat) }
            return
        }
        val e = engine ?: return
        if (!mpMode) return
        val before = e.events.size
        if (e.passAfterDraw(seat).ok) afterMutation(before)
    }

    override fun applyRemoteUno(seat: Int, targetSeat: Int) {
        if (!mpMode) return
        handleRemoteUno(seat, targetSeat)
    }

    /** 联机客人的 UNO 动作落账；调试广播也复用这条路径。 */
    private fun handleRemoteUno(seat: Int, targetSeat: Int) {
        val e = engine ?: return
        val target = if (targetSeat < 0) seat else targetSeat
        if (target == seat) {
            // 自己喊 UNO 不受飞行动画影响，立即生效。
            if (e.players.getOrNull(seat)?.needsUnoCall != true) return
            if (e.declareUno(seat).ok) refresh()
            return
        }
        if (animationBusy) {
            // 抢喊也立即结算，罚抽飞牌会追加到当前动画队列后面。
            catchUnoNow(e, seat, target)
            return
        }
        catchUnoNow(e, seat, target)
    }

    override fun applyRemoteChallenge(seat: Int, accept: Boolean) {
        if (animationBusy) {
            // 挑战应答丢弃会让客人锁死到 18 秒超时，必须等动画播完重放。
            deferRemote { applyRemoteChallenge(seat, accept) }
            return
        }
        val e = engine ?: return
        if (!mpMode) return
        if (e.challenge?.targetSeat != seat) return
        val before = e.events.size
        if (e.respondChallenge(seat, challengeIt = !accept).ok) afterMutation(before)
    }

    override fun applyRemoteSwap(seat: Int, targetSeat: Int) {
        val e = engine ?: return
        if (!mpMode || e.pendingSwapSeat != seat) return
        val before = e.events.size
        if (e.chooseSwapTarget(seat, targetSeat).ok) {
            // 选择立即结算，换牌飞牌接在当前动画队列后面，不打断正在播的牌。
            if (animationBusy) settleDuringAnimation(before) else afterMutation(before)
        }
    }

    override fun applyRemoteRoulette(seat: Int, color: UnoColor) {
        val e = engine ?: return
        if (!mpMode || e.rouletteSeat != seat) return
        val before = e.events.size
        if (e.chooseRouletteColor(seat, color).ok) {
            if (animationBusy) settleDuringAnimation(before) else afterMutation(before)
        }
    }

    override fun remoteNextRound() {
        if (mpMode) nextRound()
    }

    override fun remoteLeft(seat: Int) {
        val e = engine ?: return
        if (!mpMode) return
        val p = e.players.getOrNull(seat) ?: return
        p.connected = false
        p.isHuman = false
        remoteHumanSeats = remoteHumanSeats - seat
        refresh()
        drive()
    }

    // ---------- 刷新 / 驱动 ----------

    private fun flightsSince(before: Int): List<CardFlightUi> {
        val e = engine ?: return emptyList()
        if (before < 0 || before >= e.events.size) return emptyList()
        return flightsFromEvents(e.events.drop(before)) { ++flightIdSeq }
    }

    /** 出牌起飞的瞬间就把这张牌从手牌/座位张数里拿掉，避免“飞出去的同时还留在手里”。 */
    private fun applyVisualPlay(flight: CardFlightUi) {
        if (flight.kind != com.hfq.uno.ui.FlightKind.PLAY) return
        val playerIndex = ui.players.indexOfFirst { it.seat == flight.seat }
        if (playerIndex >= 0) {
            val p = ui.players[playerIndex]
            val players = ui.players.toMutableList()
            players[playerIndex] = p.copy(cardCount = (p.cardCount - 1).coerceAtLeast(0))
            ui = ui.copy(players = players)
        }
        if (flight.seat == ui.mySeat) {
            val hand = ui.myHand.toMutableList()
            val exact = flight.cardIndex.takeIf {
                it in hand.indices && flight.card != null && hand[it] == flight.card
            }
            if (exact != null) {
                hand.removeAt(exact)
            } else {
                val byCard = flight.card?.let { card -> hand.indexOf(card) } ?: -1
                if (byCard >= 0) hand.removeAt(byCard)
            }
            // 打到只剩一张时中央 UNO 按钮立刻出现；引擎在 playCard 时已把
            // calledUno 置回 false，这里直接问引擎要权威状态。
            ui = ui.copy(myHand = hand, playableIndices = emptySet(), myUnoRequired = engineNeedsUnoCall())
        }
    }

    /** 引擎权威的「自己需要喊 UNO」；动画期间按钮的显隐以它为准，不看显示张数。 */
    private fun engineNeedsUnoCall(): Boolean {
        val e = engine ?: return false
        return e.phase == RoundPhase.PLAYING && e.players.getOrNull(ui.mySeat)?.needsUnoCall == true
    }

    /**
     * 摸牌起飞：牌堆数字立刻 -1。
     * 如果显示已经到 0 却还能摸出牌，说明引擎中途回洗过，直接跳到新牌堆数。
     */
    private fun applyVisualDrawStart(flight: CardFlightUi, drawsAfter: Int) {
        if (flight.kind != FlightKind.DRAW) return
        val finalDeck = engine?.drawCount ?: ui.drawPileCount
        ui = ui.copy(drawPileCount = nextDeckCount(ui.drawPileCount, finalDeck, drawsAfter))
        if (flight.seat == ui.mySeat) {
            // 自己被抢喊/罚抽摸牌时引擎已重置 calledUno 且张数 >1，
            // 起飞瞬间就按引擎状态收掉中央 UNO 按钮，不等显示张数涨过 1。
            ui = ui.copy(myUnoRequired = engineNeedsUnoCall())
        }
    }

    /** 摸牌落到座位：该玩家的迷你手牌 +1；自己摸牌时底部的真实牌面也逐张补上。 */
    private fun applyVisualDrawLand(flight: CardFlightUi) {
        if (flight.kind != FlightKind.DRAW) return
        val index = ui.players.indexOfFirst { it.seat == flight.seat }
        if (index >= 0) {
            val players = ui.players.toMutableList()
            val p = players[index]
            players[index] = p.copy(cardCount = p.cardCount + 1)
            ui = ui.copy(players = players)
        }
        if (flight.seat == ui.mySeat) {
            // 引擎里已经摸完了，把已显示的手牌按序对掉，剩下的第一张就是这次落地要补的牌
            // （保持引擎顺序，动画期间的补牌顺序和动画结束后的最终顺序一致）。
            // No Mercy 摸到 25 张被淘汰时引擎已经把手牌扣进 setAsidePile，
            // 改从 outHand 里找，保证摸牌动画期间大手牌仍然逐张更新。
            val engineHand = engine?.players?.getOrNull(ui.mySeat)?.let { p ->
                if (p.out && p.outHand.isNotEmpty()) p.outHand else p.hand
            }.orEmpty()
            val missing = pendingDrawCards(engineHand, ui.myHand).firstOrNull()
            if (missing != null) {
                ui = ui.copy(myHand = ui.myHand + missing, myUnoRequired = engineNeedsUnoCall())
            }
        }
    }

    private suspend fun playFlights(flights: List<CardFlightUi>) {
        if (flights.isEmpty() && extraFlights.isEmpty()) return
        animationBusy = true
        var lastIds = emptySet<Long>()
        try {
            var batch = flights
            while (true) {
                // 挑战结算的罚抽要先把底部面板收起，避免面板挡住飞牌。
                if (batch.any { it.kind == FlightKind.DRAW }) {
                    ui = ui.copy(challenge = null)
                }
                // 换牌时先把 7 的目标选择面板收起，飞牌过程中不再挡住牌桌。
                if (batch.any { it.kind == FlightKind.SWAP }) {
                    ui = ui.copy(pendingSwapSeat = -1)
                }
                // 0 传牌是整波同时播放：所有玩家的迷你手牌一起飞。
                var drawsLeft = batch.count { it.kind == FlightKind.DRAW }
                for (wave in flightWaves(batch)) {
                    lastIds = wave.map { it.id }.toSet()
                    wave.forEach { applyVisualPlay(it) }
                    applyVisualSwap(wave)
                    // 摸牌一张一张飞：起飞时扣牌堆，落座时把迷你手牌加上去。
                    wave.forEach { flight ->
                        if (flight.kind == FlightKind.DRAW) {
                            drawsLeft--
                            applyVisualDrawStart(
                                flight,
                                drawsAfter = drawsLeft + extraFlights.count { it.kind == FlightKind.DRAW },
                            )
                        }
                    }
                    currentFlights = wave
                    ui = ui.copy(animating = true, flights = wave)
                    delay(wave.maxOf { CardFlightTiming.durationMs(it) })
                    wave.forEach { applyVisualDrawLand(it) }
                }
                // 播放期间抢 UNO 产生的罚抽飞牌接在后面，不打断当前动画。
                if (extraFlights.isEmpty()) break
                batch = extraFlights.toList()
                extraFlights.clear()
            }
        } finally {
            currentFlights = emptyList()
            animationBusy = false
            // 动画任务被取消时不会走到后面的 refresh()，这里兜底清掉动画态，
            // 避免界面永远停在最后一张飞牌上、所有按钮都点不了。
            // 只清理自己最后播放的那一波，别误伤已经接上的新动画。
            if (ui.flights.any { it.id in lastIds }) {
                ui = ui.copy(animating = false, flights = emptyList())
            }
        }
    }

    /** 起飞瞬间把源座位的迷你手牌清空，看起来就是头像框里的那叠牌飞了出去。 */
    private fun applyVisualSwap(wave: List<CardFlightUi>) {
        val seats = wave.filter { it.kind == FlightKind.SWAP }.map { it.seat }.toSet()
        if (seats.isEmpty()) return
        ui = ui.copy(
            players = ui.players.map {
                if (it.seat in seats) it.copy(cardCount = 0) else it
            },
        )
    }

    /** 抢喊/挑战计时如果在飞行动画中到点，先等动画播完再改状态。 */
    private suspend fun awaitIdle() {
        while (animationBusy) delay(40)
    }

    /**
     * 动画期间立即结算：先 refresh 同步状态并广播，再把飞牌中正在显示的
     * 牌堆数 / 各家张数 / 自己手牌恢复成动画开始前的值，新的飞牌接到队尾。
     * 否则手牌会瞬间跳到最终张数、牌堆数先跳到最终值再倒着走、结束时又跳回去。
     */
    private fun settleDuringAnimation(eventsBefore: Int) {
        val deckBefore = ui.drawPileCount
        val countsBefore = ui.players.associate { it.seat to it.cardCount }
        val handBefore = ui.myHand
        refresh()
        ui = ui.copy(
            drawPileCount = deckBefore,
            myHand = handBefore,
            players = ui.players.map { p ->
                val shown = countsBefore[p.seat]
                if (shown != null && shown != p.cardCount) p.copy(cardCount = shown) else p
            },
        )
        // 当前还有飞牌在播：接到队列后面，不打断正在播的牌。
        extraFlights.addAll(flightsSince(eventsBefore))
    }

    /**
     * 轮盘选完颜色后，当前颜色（辉光、背景）要立刻切过去，
     * 不能等翻出的牌全部飞完才更新。
     */
    private fun applyRouletteColor(eventsBefore: Int) {
        val e = engine ?: return
        if (eventsBefore < 0 || eventsBefore >= e.events.size) return
        e.events.drop(eventsBefore)
            .filterIsInstance<UnoEvent.RouletteResult>()
            .lastOrNull()
            ?.let { ui = ui.copy(currentColor = it.color) }
    }

    private fun afterMutation(eventsBefore: Int) {
        applyRouletteColor(eventsBefore)
        val flights = flightsSince(eventsBefore)
        driveJob?.cancel()
        driveJob = null
        animationJob?.cancel()
        animationJob = viewModelScope.launch {
            playFlights(flights)
            refresh()
            drive()
        }
    }

    private fun refresh() {
        val e = engine ?: return
        armTurnTimer(e)
        trackUnoBurst(e)
        val remaining = turnRemainingMs(e)
        val obj = e.snapshot(0, catchableSeats = catchableSeats, turnRemainingMs = remaining)
        val parsed = gameUiFromSnapshot(
            obj = obj,
            mySeat = 0,
            multiplayer = mpMode,
            guest = false,
        )
        syncSessionLog(parsed.players, e.events, e.roundNumber)
        val thinking = e.phase == RoundPhase.PLAYING &&
            e.challenge == null &&
            e.players.getOrNull(e.currentSeat)?.isHuman == false
        ui = parsed.copy(
            log = sessionLog.toList(),
            toast = toastText,
            busy = thinking || animationBusy,
            animating = animationBusy,
            flights = currentFlights,
            // 引擎权威状态优先：快照解析值和引擎之间不可能有偏差，
            // 被抢喊/罚抽后按钮立刻消失，打到剩一张时立刻出现。
            myUnoRequired = engineNeedsUnoCall(),
            unoBurstId = unoBurstSeq,
            unoBurstSeat = unoBurstSeat,
            unoBurstCatch = unoBurstCatch,
        )
        if (!animationBusy) scheduleTimers()
        if (mpMode) {
            Mp.get(getApplication()).broadcastState { seat ->
                e.snapshot(seat, catchableSeats = catchableSeats, turnRemainingMs = remaining).toString()
            }
        }
    }

    /**
     * 房主按回合开始时间计时；同一座位连续操作（摸牌后过牌等）不重置。
     * 动画播放期间不启动新计时，等下一个玩家真正能动时再开始。
     */
    private fun armTurnTimer(e: UnoEngine) {
        val active = mpMode && e.phase == RoundPhase.PLAYING &&
            e.challenge == null && !animationBusy
        if (!active) {
            if (!mpMode || e.phase != RoundPhase.PLAYING || e.challenge != null) {
                turnTimerJob?.cancel()
                turnTimerJob = null
                turnTimerDeadline = 0L
                turnTimerRound = -1
                turnTimerSeat = -1
            }
            return
        }
        val seat = e.currentSeat
        if (turnTimerRound == e.roundNumber && turnTimerSeat == seat) return
        turnTimerRound = e.roundNumber
        turnTimerSeat = seat
        val totalMs = e.config.turnSeconds.coerceIn(5, 60) * 1000L
        turnTimerDeadline = SystemClock.elapsedRealtime() + totalMs
        turnTimerJob?.cancel()
        turnTimerJob = viewModelScope.launch {
            delay(totalMs)
            awaitIdle()
            if (!isActive) return@launch
            val current = engine ?: return@launch
            if (current.phase != RoundPhase.PLAYING || current.challenge != null) return@launch
            if (current.roundNumber != turnTimerRound || current.currentSeat != turnTimerSeat) return@launch
            turnTimerJob = null
            driveJob?.cancel()
            driveJob = null
            val before = current.events.size
            autoPlayOrDraw(current, seat)
            afterMutation(before)
        }
    }

    private fun turnRemainingMs(e: UnoEngine): Long {
        if (!mpMode || e.phase != RoundPhase.PLAYING || e.challenge != null) return -1L
        if (turnTimerRound != e.roundNumber || turnTimerSeat != e.currentSeat) return -1L
        if (turnTimerDeadline <= 0L) return -1L
        return (turnTimerDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    /** 倒计时到点：自动打出第一张能出的牌；一张都出不了就摸牌并结束回合。 */
    private fun autoPlayOrDraw(e: UnoEngine, seat: Int) {
        val p = e.players.getOrNull(seat) ?: return
        // 卡在 7 换牌 / 颜色轮盘：自动选一个合法目标，避免计时卡死。
        if (e.pendingSwapSeat == seat) {
            val target = e.players.filter { !it.out && it.seat != seat }
                .minByOrNull { it.hand.size }?.seat
            if (target != null) e.chooseSwapTarget(seat, target)
            return
        }
        if (e.rouletteSeat == seat) {
            e.chooseRouletteColor(seat, UnoColor.playableColors.random())
            return
        }
        if (e.afterDrawSeat == seat) {
            if (e.noMercy) {
                val index = e.afterDrawCardIndex
                val card = p.hand.getOrNull(index)
                if (card != null && e.playCard(seat, index, if (card.isWild) autoWildColor(p) else null).ok) {
                    return
                }
            }
            e.passAfterDraw(seat)
            return
        }
        val index = e.playableIndices(seat).firstOrNull()
        if (index != null) {
            val card = p.hand.getOrNull(index) ?: return
            // 最后一张自动出牌前先替玩家喊 UNO，否则引擎会拒绝出牌。
            if (p.needsUnoCall) e.declareUno(seat)
            val color = if (card.isWild) autoWildColor(p) else null
            e.playCard(seat, index, color)
            return
        }
        // 没有能出的牌：摸一张（No Mercy 会一直摸到能出为止，摸完必须立刻打出，
        // 否则该座位停在必打状态、回合不推进，计时器也不会再挂，整桌会被卡住）。
        if (e.drawCard(seat).ok && e.afterDrawSeat == seat) {
            if (e.noMercy) {
                val index = e.afterDrawCardIndex
                val card = p.hand.getOrNull(index)
                if (card != null) {
                    e.playCard(seat, index, if (card.isWild) autoWildColor(p) else null)
                    return
                }
            }
            e.passAfterDraw(seat)
        }
    }

    private fun autoWildColor(p: UnoPlayer): UnoColor {
        val counts = UnoColor.playableColors.associateWith { color ->
            p.hand.count { it.color == color }
        }
        val best = counts.values.maxOrNull() ?: 0
        return if (best > 0) {
            counts.filterValues { it == best }.keys.random()
        } else {
            UnoColor.playableColors.random()
        }
    }

    /**
     * 只对新增事件触发特效，避免每次刷新重复播放：
     * 喊 UNO 从喊话者座位飞出，抢喊成功则从抢喊者座位飞出。
     */
    private fun trackUnoBurst(e: UnoEngine) {
        if (e.events.size < unoBurstSeen) unoBurstSeen = 0
        for (i in unoBurstSeen until e.events.size) {
            when (val event = e.events[i]) {
                is UnoEvent.UnoCalled -> {
                    unoBurstSeq++
                    unoBurstSeat = event.seat
                    unoBurstCatch = false
                }

                is UnoEvent.UnoCaught -> {
                    unoBurstSeq++
                    unoBurstSeat = event.catcher
                    unoBurstCatch = true
                }

                else -> Unit
            }
        }
        unoBurstSeen = e.events.size
    }

    private fun syncSessionLog(playerList: List<PlayerUi>, events: List<UnoEvent>, round: Int) {
        if (round != syncedLogRound) {
            if (syncedLogRound >= 0 && sessionLog.isNotEmpty()) sessionLog.addLast("")
            syncedLogRound = round
            syncedLogCount = 0
        }
        if (events.size < syncedLogCount) syncedLogCount = 0
        for (i in syncedLogCount until events.size) {
            sessionLog.addLast(formatEvent(playerList, events[i]))
        }
        syncedLogCount = events.size
        while (sessionLog.size > 300) sessionLog.removeFirst()
    }

    private fun drive() {
        driveJob?.cancel()
        if (animationBusy) return
        val e = engine ?: return
        val b = bot ?: return
        driveJob = viewModelScope.launch {
            while (isActive) {
                if (e.phase == RoundPhase.ROUND_OVER) {
                    refresh()
                    return@launch
                }
                // No Mercy 的 7 换牌 / 颜色轮盘：真人等待按钮，机器人自动选。
                if (e.pendingSwapSeat >= 0 || e.rouletteSeat >= 0) {
                    val choiceSeat = if (e.pendingSwapSeat >= 0) e.pendingSwapSeat else e.rouletteSeat
                    val chooser = e.players.getOrNull(choiceSeat) ?: return@launch
                    if (chooser.isHuman) {
                        refresh()
                        return@launch
                    }
                    refresh()
                    delay(b.thinkDelayMs())
                    if (!isActive) return@launch
                    if (e.pendingSwapSeat != choiceSeat && e.rouletteSeat != choiceSeat) continue
                    val before = e.events.size
                    if (e.pendingSwapSeat == choiceSeat) {
                        val target = e.players.filter { !it.out && it.seat != choiceSeat }
                            .minByOrNull { it.hand.size }?.seat
                        if (target != null) e.chooseSwapTarget(choiceSeat, target)
                    } else {
                        e.chooseRouletteColor(choiceSeat, UnoColor.playableColors.random())
                    }
                    applyRouletteColor(before)
                    playFlights(flightsSince(before))
                    refresh()
                    continue
                }
                val c = e.challenge
                if (c != null) {
                    val target = e.players.getOrNull(c.targetSeat) ?: return@launch
                    if (!target.isHuman) {
                        delay(b.thinkDelayMs())
                        if (!isActive) return@launch
                        if (e.challenge?.targetSeat == c.targetSeat) {
                            val before = e.events.size
                            e.respondChallenge(c.targetSeat, challengeIt = b.shouldChallengeDrawFour())
                            playFlights(flightsSince(before))
                            refresh()
                        }
                        continue
                    }
                    // 真人目标：停止驱动，等待本地按钮或网络动作。
                    refresh()
                    return@launch
                }
                val seat = e.currentSeat
                val p = e.players.getOrNull(seat) ?: return@launch
                if (p.isHuman) {
                    refresh()
                    return@launch
                }
                refresh()
                delay(b.thinkDelayMs())
                if (!isActive) return@launch
                if (e.phase == RoundPhase.ROUND_OVER || e.challenge != null || e.currentSeat != seat) {
                    continue
                }
                val before = e.events.size
                if (p.hand.size == 1 && !p.calledUno && e.declareUno(seat).ok) {
                    // 喊完 UNO 立即同步，别让红框继续挂到出牌动画结束。
                    refresh()
                }
                when (val action = b.decide(e, seat)) {
                    is BotAction.Play -> e.playCard(seat, action.index, action.color)
                    BotAction.Draw -> e.drawCard(seat)
                    BotAction.Pass -> e.passAfterDraw(seat)
                }
                // 飞行动画播完再刷新状态并继续下一个动作：这是放慢节奏的关键。
                playFlights(flightsSince(before))
                refresh()
            }
        }
    }

    /**
     * 每次刷新都做幂等检查：
     * - 剩一张的人 6.5 秒内没喊 UNO 就自动安全（按钮消失）。
     * - 机器人通常会自己喊 UNO；其他机器人会在这段时间里尝试抢喊。
     * - +4 挑战 18 秒没人响应时按接受处理，避免联机卡死。
     */
    private fun scheduleTimers() {
        if (animationBusy) return
        val e = engine ?: return
        val b = bot ?: return
        val activeRisk = HashSet<Int>()
        e.players.forEach { p ->
            if (p.needsUnoCall && e.phase == RoundPhase.PLAYING) {
                activeRisk += p.seat
                // 自己先看到 UNO 按钮；100ms 后才把头像变红，允许别人抢喊。
                if (p.seat !in catchableSeats && catchArmJobs[p.seat] == null) {
                    catchArmJobs[p.seat] = viewModelScope.launch {
                        delay(100)
                        awaitIdle()
                        val current = e.players.getOrNull(p.seat)
                        if (current?.needsUnoCall == true && e.phase == RoundPhase.PLAYING) {
                            catchableSeats += p.seat
                        }
                        catchArmJobs.remove(p.seat)
                        refresh()
                    }
                }
                if (unoSafeJobs[p.seat] == null) {
                    unoSafeJobs[p.seat] = viewModelScope.launch {
                        delay(6500)
                        awaitIdle()
                        if (e.players.getOrNull(p.seat)?.needsUnoCall == true) {
                            e.markUnoSafe(p.seat)
                            refresh()
                        }
                        unoSafeJobs.remove(p.seat)
                    }
                }
                if (!p.isHuman && botCallJobs[p.seat] == null) {
                    botCallJobs[p.seat] = viewModelScope.launch {
                        delay(b.thinkDelayMs())
                        awaitIdle()
                        val target = e.players.getOrNull(p.seat)
                        if (target?.needsUnoCall == true && b.shouldCallUno()) {
                            e.declareUno(p.seat)
                            refresh()
                        }
                        botCallJobs.remove(p.seat)
                    }
                }
                if (catchJobs[p.seat] == null) {
                    catchJobs[p.seat] = viewModelScope.launch {
                        // 给人类一点反应时间，机器人在这几轮里尝试抢喊。
                        delay(1700L)
                        repeat(3) {
                            if (!isActive) return@launch
                            awaitIdle()
                            val target = e.players.getOrNull(p.seat)
                            if (target?.needsUnoCall != true) return@launch
                            val catchers = e.players.filter {
                                it.seat != p.seat && !it.isHuman && e.phase == RoundPhase.PLAYING
                            }
                            val catcher = catchers.firstOrNull { b.shouldCatchUno() }
                            if (catcher != null && e.challenge == null) {
                                driveJob?.cancel()
                                driveJob = null
                                val before = e.events.size
                                if (e.catchUno(catcher.seat, p.seat).ok) {
                                    // 先把当前 catch 任务从表里摘掉：refresh() 会按 activeRisk
                                    // 清理抢喊任务，不能让它把正在播放罚抽动画的自己取消掉。
                                    catchJobs.remove(p.seat)
                                    // 先同步一次，让红框和抢喊特效立即生效。
                                    refresh()
                                }
                                playFlights(flightsSince(before))
                                refresh()
                                drive()
                                return@launch
                            }
                            delay(1300L)
                        }
                        catchJobs.remove(p.seat)
                    }
                }
            }
        }
        (unoSafeJobs.keys - activeRisk).toList().forEach { seat ->
            unoSafeJobs.remove(seat)?.cancel()
        }
        (botCallJobs.keys - activeRisk).toList().forEach { seat ->
            botCallJobs.remove(seat)?.cancel()
        }
        (catchJobs.keys - activeRisk).toList().forEach { seat ->
            catchJobs.remove(seat)?.cancel()
        }
        (catchArmJobs.keys - activeRisk).toList().forEach { seat ->
            catchArmJobs.remove(seat)?.cancel()
        }
        catchableSeats.retainAll(activeRisk)

        val c = e.challenge
        if (c == null) {
            challengeTimerJob?.cancel()
            challengeTimerJob = null
            challengeTimerId = -1
        } else if (challengeTimerId != e.challengeId) {
            challengeTimerId = e.challengeId
            challengeTimerJob?.cancel()
            challengeTimerJob = viewModelScope.launch {
                delay(18_000)
                awaitIdle()
                val current = e.challenge
                if (current != null && e.challengeId == challengeTimerId) {
                    driveJob?.cancel()
                    driveJob = null
                    val before = e.events.size
                    e.resolveChallengeTimeout()
                    playFlights(flightsSince(before))
                    refresh()
                    drive()
                }
            }
        }
    }
}
