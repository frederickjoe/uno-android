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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * 房主下发快照的出口。生产环境走进程级联机总控（[com.hfq.uno.net.MultiplayerController]），
 * 本机联调（`HostSimulatorTest`）直接挂在真 `UnoServer` 上，复用同一份串行编排。
 */
fun interface HostLink {
    fun broadcast(build: (Int) -> String)
}

/**
 * 单机/房主权威 VM：本地跑完整引擎、机器人、UNO 抢喊窗口和 +4 挑战。
 *
 * UNO 的规则完全串行，这里也只用一条协程表达它：
 *
 * ```
 * 决策 → 引擎变更 → B1 广播（倒计时冻结） → 播动画 → B2 广播（计时/保护期起表） → 下一个决策
 * ```
 *
 * 所有动作（本机点击、客人上行、超时代打、断线接管、下一局）都排进同一个命令队列，
 * 由 [runMatchLoop] 在「本轮该等谁」的等待点落账，落账时再用引擎校验。
 * 抢 UNO 是唯一的异步中断：立刻结算 + B3 广播，罚抽飞牌追加到串行动画队尾。
 *
 * [clock] / [hostLink] / [testScope] 只在联调测试里替换，生产环境用默认实现。
 */
class GameViewModel(
    app: Application,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    private val hostLink: HostLink? = null,
    testScope: CoroutineScope? = null,
    private val hostSeatIsBot: Boolean = false,
) : AndroidViewModel(app), MpHostBridge {
    var ui by mutableStateOf(GameUi())
        private set

    private val scope: CoroutineScope = testScope ?: viewModelScope

    /**
     * AndroidViewModelFactory 只会找 `(Application)` 单参构造，必须显式保留；
     * 其余参数是联调测试用的注入点，生产环境走默认值。
     */
    constructor(app: Application) : this(
        app = app,
        clock = { SystemClock.elapsedRealtime() },
        hostLink = null,
        testScope = null,
        hostSeatIsBot = false,
    )

    private var engine: UnoEngine? = null
    private var bot: UnoBot? = null
    private var mpMode = false
    private var remoteHumanSeats = emptySet<Int>()

    // ---------- 串行主循环 ----------

    /** 排进唯一串行链的动作。seat = null 表示本机（房主自己）点击。 */
    private sealed interface Cmd {
        val seat: Int?

        /** 发送方看到的快照序号；落账时用 `>= actionSeq` 丢弃上一状态的迟到动作。 */
        val seq: Long

        data class Play(
            val index: Int,
            val color: UnoColor?,
            override val seat: Int?,
            override val seq: Long,
        ) : Cmd

        data class Draw(override val seat: Int?, override val seq: Long) : Cmd

        data class Pass(override val seat: Int?, override val seq: Long) : Cmd

        data class Challenge(
            val accept: Boolean,
            override val seat: Int?,
            override val seq: Long,
        ) : Cmd

        data class Swap(
            val target: Int,
            override val seat: Int?,
            override val seq: Long,
        ) : Cmd

        data class Roulette(
            val color: UnoColor,
            override val seat: Int?,
            override val seq: Long,
        ) : Cmd

        data class NextRound(override val seat: Int?, override val seq: Long) : Cmd

        /** 让主循环重新推导等待点（断线接管 / 调试入口），或补播 UNO 中断产生的飞牌。 */
        data object Wake : Cmd {
            override val seat: Int? = null
            override val seq: Long = -1L
        }
    }

    private sealed interface CmdOutcome {
        data class Got(val cmd: Cmd) : CmdOutcome
        data object Timeout : CmdOutcome

        /** 状态可能变了：回主循环重新推导等待点。 */
        data object Wake : CmdOutcome
        data object Closed : CmdOutcome
    }

    private var commands: Channel<Cmd> = Channel(Channel.UNLIMITED)
    private var matchJob: Job? = null
    private var stateSeq = 0L

    /** 当前等待窗口可接受的最小快照序号（本回合 B1/B2 的 seq）。 */
    private var actionSeq = 0L

    // ---------- 视觉/动画 ----------

    private var animationBusy = false
    private var currentFlights: List<CardFlightUi> = emptyList()
    private var flightIdSeq = 0L
    private var toastJob: Job? = null
    private var toastText: String? = null

    /** UNO 中断（抢喊罚抽）产生的飞牌：接到串行动画队尾，不打断正在播的牌。 */
    private val pendingFlights = ArrayDeque<CardFlightUi>()
    private val unoSafeJobs = HashMap<Int, Job>()
    private val botCallJobs = HashMap<Int, Job>()
    private val catchJobs = HashMap<Int, Job>()

    /** 已经过了 100ms 保护期、允许别人点击抢喊的座位，由房主统一计时并下发。 */
    private val catchableSeats = HashSet<Int>()
    private val catchArmJobs = HashMap<Int, Job>()

    // ---------- 回合计时（冻结语义） ----------

    private var turnRound = -1
    private var turnSeat = -1
    private var turnFrozenMs = -1L
    private var turnDeadline = 0L
    private var turnRunning = false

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
        startMatch()
    }

    override fun startMpGame(config: UnoConfig, humans: List<RemoteHuman>) {
        resetRuntime()
        mpMode = true
        remoteHumanSeats = humans.map { it.seat }.toSet()
        val e = UnoEngine(config)
        // 联调测试里没有 SharedPreferences（Application 是桩），用占位昵称即可。
        val prefs = runCatching {
            getApplication<Application>().getSharedPreferences("uno_lobby", Context.MODE_PRIVATE)
        }.getOrNull()
        val hostName = PlayerNames.resolveSaved(prefs?.getString("nickname", "You") ?: "You")
        val hostAvatar = prefs?.getString("avatar", "").orEmpty().ifBlank { "🙂" }
        e.players[0].name = hostName
        e.players[0].avatar = hostAvatar
        // 本机联调时房主座位也交给机器人，整局只留真机客人一个真人。
        e.players[0].isHuman = !hostSeatIsBot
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
        startMatch()
    }

    fun registerAsHostBridge() {
        Mp.get(getApplication()).hostBridge = this
    }

    private fun resetRuntime() {
        matchJob?.cancel()
        matchJob = null
        commands.close()
        commands = Channel(Channel.UNLIMITED)
        animationBusy = false
        currentFlights = emptyList()
        pendingFlights.clear()
        toastJob?.cancel()
        toastJob = null
        toastText = null
        unoSafeJobs.values.forEach { it.cancel() }
        unoSafeJobs.clear()
        botCallJobs.values.forEach { it.cancel() }
        botCallJobs.clear()
        catchJobs.values.forEach { it.cancel() }
        catchJobs.clear()
        catchArmJobs.values.forEach { it.cancel() }
        catchArmJobs.clear()
        catchableSeats.clear()
        stateSeq = 0L
        actionSeq = 0L
        turnRound = -1
        turnSeat = -1
        turnFrozenMs = -1L
        turnDeadline = 0L
        turnRunning = false
        sessionLog.clear()
        syncedLogRound = -1
        syncedLogCount = 0
        unoBurstSeq = 0L
        unoBurstSeen = 0
        unoBurstSeat = -1
        unoBurstCatch = false
    }

    // ---------- 本地玩家操作（入队，由串行主循环落账） ----------

    fun playCard(index: Int, color: UnoColor? = null) {
        commands.trySend(Cmd.Play(index, color, seat = null, seq = stateSeq))
    }

    fun drawCard() {
        commands.trySend(Cmd.Draw(seat = null, seq = stateSeq))
    }

    fun pass() {
        commands.trySend(Cmd.Pass(seat = null, seq = stateSeq))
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
        // 只同步 UNO 状态，不打断正在播放的飞牌动画。
        refreshUnoOnly()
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
        // 红框、UNO 按钮、特效、日志立刻生效（不动动画正在显示的牌堆/张数）。
        refreshUnoOnly()
        // 罚抽飞牌接到串行动画队尾：主循环空闲时由 Wake 唤醒补播。
        pendingFlights.addAll(flightsSince(before))
        commands.trySend(Cmd.Wake)
    }

    fun respondChallenge(challengeIt: Boolean) {
        commands.trySend(Cmd.Challenge(accept = !challengeIt, seat = null, seq = stateSeq))
    }

    /** No Mercy：出 7 后选择换牌对象。选完面板立刻收起，换牌飞牌由主循环串行播放。 */
    fun chooseSwapTarget(targetSeat: Int) {
        commands.trySend(Cmd.Swap(targetSeat, seat = null, seq = stateSeq))
    }

    /** No Mercy：颜色轮盘选择要翻出的颜色。 */
    fun chooseRouletteColor(color: UnoColor) {
        commands.trySend(Cmd.Roulette(color, seat = null, seq = stateSeq))
    }

    fun nextRound() {
        commands.trySend(Cmd.NextRound(seat = null, seq = stateSeq))
    }

    fun leaveToLobby() {
        resetRuntime()
        if (mpMode) {
            mpMode = false
            // 联调测试没有联机总控，别去碰进程级单例。
            if (hostLink == null) Mp.get(getApplication()).hostLeave()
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
        refreshUnoOnly()
    }

    /** 仅 debug 包：模拟远端真人抢 UNO，复用 applyRemoteUno 的完整处理路径。 */
    fun debugRemoteCatch(catcherSeat: Int = 1, targetSeat: Int = 0) {
        val e = engine ?: return
        if (catcherSeat == targetSeat) return
        if (e.players.getOrNull(catcherSeat) == null) return
        if (e.players.getOrNull(targetSeat) == null) return
        scope.launch {
            if (e.players[targetSeat].needsUnoCall.not()) {
                e.debugGiveOneCard(targetSeat)
            }
            catchableSeats += targetSeat
            refresh()
            handleRemoteUno(catcherSeat, targetSeat)
        }
    }

    fun debugGiveOneCard(seat: Int) {
        if (engine?.debugGiveOneCard(seat) == true) debugStateChanged()
    }

    /** 仅 debug 包：把手牌补到指定张数，检查堆叠与横向滑动。 */
    fun debugFillHand(seat: Int = 0, total: Int = 18) {
        if (engine?.debugFillHand(seat, total) == true) debugStateChanged()
    }

    fun debugForceChallenge() {
        if (engine?.debugForceDrawFourChallenge(0) == true) debugStateChanged()
    }

    fun debugForcePenalty(total: Int = 2) {
        if (engine?.debugForcePenalty(0, total) == true) debugStateChanged()
    }

    fun debugGiveWildCards() {
        if (engine?.debugGiveWildCards(0) == true) debugStateChanged()
    }

    /** 仅 debug：直接开一局 4 人 No Mercy，检查深色牌面。 */
    fun debugNoMercyGame() {
        startGame("You", "🙂", 4, Difficulty.NORMAL, GameMode.NO_MERCY)
    }

    fun debugMercyHand() {
        if (engine?.debugGiveNoMercyCards(0) == true) debugStateChanged()
    }

    fun debugSwapChoice(seat: Int = 0) {
        if (engine?.debugForceSwap(seat) == true) debugStateChanged()
    }

    /** 仅 debug：把牌堆削减到指定张数，检查摸空回洗的动画。 */
    fun debugTrimDeck(keep: Int = 3) {
        if (engine?.debugTrimDrawPile(keep) == true) debugStateChanged()
    }

    /** 仅 debug：直接淘汰某个座位，检查头像上的淘汰标记。 */
    fun debugEliminate(seat: Int = 1) {
        if (engine?.debugEliminate(seat) == true) debugStateChanged()
    }

    /** 仅 debug：直接播一次 0 传牌，检查所有人的迷你手牌同时飞。 */
    fun debugPassHands() {
        val e = engine ?: return
        val before = e.events.size
        if (!e.debugForcePass(0)) return
        applyRouletteColor(before)
        pendingFlights.addAll(flightsSince(before))
        refresh()
        commands.trySend(Cmd.Wake)
    }

    fun debugRouletteChoice(seat: Int = 0) {
        if (engine?.debugForceRoulette(seat) == true) debugStateChanged()
    }

    fun debugFinishRound() {
        if (engine?.debugFinishRound(0) == true) debugStateChanged()
    }

    /** 调试入口直接改引擎：广播一次，再让主循环重新推导等待点。 */
    private fun debugStateChanged() {
        refresh()
        commands.trySend(Cmd.Wake)
    }

    private fun showError(error: PlayError) {
        val text = playErrorText(error).ifBlank { return }
        toastText = text
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2600)
            toastText = null
            ui = ui.copy(toast = null)
        }
        ui = ui.copy(toast = text)
    }

    // ---------- 联机（客人动作） ----------

    override fun applyRemotePlay(seat: Int, cardIndex: Int, color: UnoColor?, seq: Long) {
        commands.trySend(Cmd.Play(cardIndex, color, seat = seat, seq = seq))
    }

    override fun applyRemoteDraw(seat: Int, seq: Long) {
        commands.trySend(Cmd.Draw(seat = seat, seq = seq))
    }

    override fun applyRemotePass(seat: Int, seq: Long) {
        commands.trySend(Cmd.Pass(seat = seat, seq = seq))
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
            if (e.declareUno(seat).ok) refreshUnoOnly()
            return
        }
        catchUnoNow(e, seat, target)
    }

    override fun applyRemoteChallenge(seat: Int, accept: Boolean, seq: Long) {
        commands.trySend(Cmd.Challenge(accept = accept, seat = seat, seq = seq))
    }

    override fun applyRemoteSwap(seat: Int, targetSeat: Int, seq: Long) {
        commands.trySend(Cmd.Swap(targetSeat, seat = seat, seq = seq))
    }

    override fun applyRemoteRoulette(seat: Int, color: UnoColor, seq: Long) {
        commands.trySend(Cmd.Roulette(color, seat = seat, seq = seq))
    }

    override fun remoteNextRound(seat: Int, seq: Long) {
        commands.trySend(Cmd.NextRound(seat = seat, seq = seq))
    }

    override fun remoteLeft(seat: Int) {
        val e = engine ?: return
        if (!mpMode) return
        val p = e.players.getOrNull(seat) ?: return
        p.connected = false
        p.isHuman = false
        remoteHumanSeats = remoteHumanSeats - seat
        // 这个座位可能正在计时：断线后交给机器人，倒计时立刻收起。
        syncTurnClock(e)
        refresh()
        commands.trySend(Cmd.Wake)
    }

    // ---------- 串行主循环 ----------

    /** 起一局：先广播初始状态（含计时），再启动唯一串行链。 */
    private fun startMatch() {
        val e = engine ?: return
        syncTurnClock(e)
        refresh()
        actionSeq = stateSeq
        matchJob?.cancel()
        matchJob = scope.launch { runMatchLoop(e) }
    }

    private suspend fun runMatchLoop(e: UnoEngine) {
        while (currentCoroutineContext().isActive) {
            when (val wait = nextWaitState(e)) {
                WaitState.RoundOver -> waitRoundOver(e)
                is WaitState.Challenge -> waitChallenge(e, wait.seat)
                is WaitState.Choice -> waitChoice(e, wait.seat)
                is WaitState.Human -> waitHuman(e, wait.seat)
                is WaitState.Bot -> runBot(e, wait.seat)
            }
        }
    }

    private suspend fun waitHuman(e: UnoEngine, seat: Int) {
        val deadline = clockDeadline(syncTurnClock(e))
        while (currentCoroutineContext().isActive) {
            when (val outcome = awaitCommand(acceptAction(seat), deadline)) {
                is CmdOutcome.Got -> if (applyCommand(e, outcome.cmd)) return
                CmdOutcome.Timeout -> {
                    if (e.phase != RoundPhase.PLAYING || e.currentSeat != seat) return
                    freezeTurnClock()
                    val before = e.events.size
                    autoPlayOrDraw(e, seat)
                    finishAction(e, before)
                    return
                }

                CmdOutcome.Wake, CmdOutcome.Closed -> return
            }
            // 引擎拒绝（非法牌 / 已摸过牌）：继续等同一座位；本机点击会弹错误提示。
        }
    }

    private suspend fun waitChoice(e: UnoEngine, seat: Int) {
        val b = bot ?: return
        val deadline = clockDeadline(syncTurnClock(e))
        val human = e.players.getOrNull(seat)?.isHuman == true
        if (!human) {
            delay(b.thinkDelayMs())
            if (!currentCoroutineContext().isActive) return
            if (e.pendingSwapSeat != seat && e.rouletteSeat != seat) return
            val before = e.events.size
            autoPlayOrDraw(e, seat)
            finishAction(e, before)
            return
        }
        while (currentCoroutineContext().isActive) {
            when (val outcome = awaitCommand(acceptChoice(seat), deadline)) {
                is CmdOutcome.Got -> if (applyCommand(e, outcome.cmd)) return
                CmdOutcome.Timeout -> {
                    if (e.pendingSwapSeat != seat && e.rouletteSeat != seat) return
                    freezeTurnClock()
                    val before = e.events.size
                    autoPlayOrDraw(e, seat)
                    finishAction(e, before)
                    return
                }

                CmdOutcome.Wake, CmdOutcome.Closed -> return
            }
        }
    }

    private suspend fun waitChallenge(e: UnoEngine, seat: Int) {
        val b = bot ?: return
        // 挑战期间不显示回合计时，交给 18 秒挑战超时。
        syncTurnClock(e)
        val human = e.players.getOrNull(seat)?.isHuman == true
        if (!human) {
            delay(b.thinkDelayMs())
            if (!currentCoroutineContext().isActive) return
            if (e.challenge?.targetSeat != seat) return
            val before = e.events.size
            e.respondChallenge(seat, challengeIt = b.shouldChallengeDrawFour())
            finishAction(e, before)
            return
        }
        val deadline = clock() + CHALLENGE_TIMEOUT_MS
        while (currentCoroutineContext().isActive) {
            when (val outcome = awaitCommand(acceptChallenge(seat), deadline)) {
                is CmdOutcome.Got -> if (applyCommand(e, outcome.cmd)) return
                CmdOutcome.Timeout -> {
                    if (e.challenge?.targetSeat != seat) return
                    val before = e.events.size
                    e.resolveChallengeTimeout()
                    finishAction(e, before)
                    return
                }

                CmdOutcome.Wake, CmdOutcome.Closed -> return
            }
        }
    }

    private suspend fun runBot(e: UnoEngine, seat: Int) {
        val b = bot ?: return
        val p = e.players.getOrNull(seat) ?: return
        syncTurnClock(e)
        delay(b.thinkDelayMs())
        if (!currentCoroutineContext().isActive) return
        if (e.phase != RoundPhase.PLAYING || e.challenge != null || e.currentSeat != seat) return
        if (nextWaitState(e) != WaitState.Bot(seat)) return
        if (p.hand.size == 1 && !p.calledUno && e.declareUno(seat).ok) {
            // 喊完 UNO 立即同步，别让红框继续挂到出牌动画结束。
            refresh()
        }
        val before = e.events.size
        when (val action = b.decide(e, seat)) {
            is BotAction.Play -> e.playCard(seat, action.index, action.color)
            BotAction.Draw -> e.drawCard(seat)
            BotAction.Pass -> e.passAfterDraw(seat)
        }
        finishAction(e, before)
    }

    private suspend fun waitRoundOver(e: UnoEngine) {
        syncTurnClock(e)
        // 终局状态已在上一条 B2 播完时广播过，这里不再重复发，避免 seq 把客人挡在门外。
        actionSeq = stateSeq
        while (currentCoroutineContext().isActive) {
            when (val outcome = awaitCommand(acceptNextRound(), 0L)) {
                is CmdOutcome.Got -> {
                    if (e.phase != RoundPhase.ROUND_OVER) return
                    pendingFlights.clear()
                    currentFlights = emptyList()
                    e.startRound()
                    syncTurnClock(e)
                    refresh()
                    actionSeq = stateSeq
                    return
                }

                CmdOutcome.Wake, CmdOutcome.Closed, CmdOutcome.Timeout -> return
            }
        }
    }

    /**
     * 一个动作 = 一个原子步骤：
     * 冻结计时 → B1 广播（状态+事件已可见）→ 串行动画 → 起下一回合计时 → B2 广播。
     */
    private suspend fun finishAction(e: UnoEngine, eventsBefore: Int) {
        freezeTurnClock()
        applyRouletteColor(eventsBefore)
        val flights = flightsSince(eventsBefore)
        refresh()                       // B1
        actionSeq = stateSeq
        playFlights(flights)            // 串行动画（UNO 中断的罚抽在 pendingFlights 里接在后面）
        syncTurnClock(e)                // 下一个可行动真人起表（同座位恢复冻结剩余）
        refresh()                       // B2
    }

    private suspend fun applyCommand(e: UnoEngine, cmd: Cmd): Boolean {
        val actor = cmd.seat ?: 0
        val before = e.events.size
        val result = when (cmd) {
            is Cmd.Play -> e.playCard(actor, cmd.index, cmd.color)
            is Cmd.Draw -> e.drawCard(actor)
            is Cmd.Pass -> e.passAfterDraw(actor)
            is Cmd.Challenge -> e.respondChallenge(actor, challengeIt = !cmd.accept)
            is Cmd.Swap -> e.chooseSwapTarget(actor, cmd.target)
            is Cmd.Roulette -> e.chooseRouletteColor(actor, cmd.color)
            is Cmd.NextRound, Cmd.Wake -> return false
        }
        if (!result.ok) {
            // 本机非法操作要提示；客人的过期动作由下一次快照校正，不打扰房主。
            if (cmd.seat == null) showError(result.error)
            return false
        }
        finishAction(e, before)
        return true
    }

    private fun acceptAction(seat: Int): (Cmd) -> Boolean = { cmd ->
        cmd.seq >= actionSeq && (cmd.seat ?: 0) == seat &&
            (cmd is Cmd.Play || cmd is Cmd.Draw || cmd is Cmd.Pass)
    }

    private fun acceptChallenge(seat: Int): (Cmd) -> Boolean = { cmd ->
        cmd.seq >= actionSeq && (cmd.seat ?: 0) == seat && cmd is Cmd.Challenge
    }

    private fun acceptChoice(seat: Int): (Cmd) -> Boolean = { cmd ->
        cmd.seq >= actionSeq && (cmd.seat ?: 0) == seat &&
            (cmd is Cmd.Swap || cmd is Cmd.Roulette)
    }

    private fun acceptNextRound(): (Cmd) -> Boolean = { cmd ->
        cmd.seq >= actionSeq && cmd is Cmd.NextRound
    }

    /**
     * 等一条属于当前等待点的命令。
     * `deadline <= 0` 表示不计时；命令与超时同刻到达也不会被吞掉（select 而非 withTimeoutOrNull）。
     * 过期/别人的命令直接丢弃，不提示、不改变状态。
     *
     * `onTimeout` 的成员重载在 coroutines 1.6 里被标成 ERROR 级弃用（建议换同签名扩展，
     * 但成员优先级更高），语义完全一样，这里直接压掉弃用诊断。
     */
    @Suppress("DEPRECATION_ERROR")
    private suspend fun awaitCommand(accept: (Cmd) -> Boolean, deadline: Long): CmdOutcome {
        while (true) {
            drainPendingFlights()
            val cmd: Cmd? = if (deadline <= 0L) {
                commands.receiveCatching().getOrNull()
            } else {
                val left = deadline - clock()
                if (left <= 0L) return CmdOutcome.Timeout
                select {
                    commands.onReceiveCatching { it.getOrNull() }
                    onTimeout(left) { null }
                }
            }
            if (cmd == null) {
                return if (deadline <= 0L) CmdOutcome.Closed else CmdOutcome.Timeout
            }
            if (cmd is Cmd.Wake) return CmdOutcome.Wake
            if (accept(cmd)) return CmdOutcome.Got(cmd)
        }
    }

    /** UNO 中断产生的罚抽飞牌：主循环空闲时补播（串行，不开第二条动画链）。 */
    private suspend fun drainPendingFlights() {
        if (pendingFlights.isEmpty()) return
        playFlights(emptyList())
    }

    // ---------- 刷新 / 广播 ----------

    private fun flightsSince(before: Int): List<CardFlightUi> {
        val e = engine ?: return emptyList()
        if (before < 0 || before >= e.events.size) return emptyList()
        return flightsFromEvents(e.events.drop(before)) { ++flightIdSeq }
    }

    /** 出牌起飞的瞬间就把这张牌从手牌/座位张数里拿掉，避免“飞出去的同时还留在手里”。 */
    private fun applyVisualPlay(flight: CardFlightUi) {
        if (flight.kind != FlightKind.PLAY) return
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
        if (flights.isEmpty() && pendingFlights.isEmpty()) return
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
                                drawsAfter = drawsLeft + pendingFlights.count { it.kind == FlightKind.DRAW },
                            )
                        }
                    }
                    currentFlights = wave
                    ui = ui.copy(animating = true, flights = wave)
                    delay(wave.maxOf { CardFlightTiming.durationMs(it) })
                    wave.forEach { applyVisualDrawLand(it) }
                }
                // 播放期间抢 UNO 产生的罚抽飞牌接在后面，不打断当前动画。
                if (pendingFlights.isEmpty()) break
                batch = pendingFlights.toList()
                pendingFlights.clear()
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

    /** 全量刷新：引擎状态 → 房主 UI，并广播一次（B1/B2/调试）。 */
    private fun refresh() {
        val e = engine ?: return
        trackUnoBurst(e)
        val obj = e.snapshot(0, catchableSeats = catchableSeats, turnRemainingMs = turnRemainingForSnapshot())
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
        scheduleUnoTimers()
        broadcastCurrent()
    }

    /**
     * UNO 中断专用刷新（B3）：只同步 UNO 相关字段。
     * 飞牌动画正在逐张调整牌堆/各家张数/自己手牌，不能被引擎的最终值覆盖，
     * 但红框、UNO 按钮、特效和日志必须立刻生效。
     */
    private fun refreshUnoOnly() {
        val e = engine ?: return
        trackUnoBurst(e)
        syncSessionLog(ui.players, e.events, e.roundNumber)
        ui = ui.copy(
            myUnoRequired = engineNeedsUnoCall(),
            players = ui.players.map { p ->
                val real = e.players.getOrNull(p.seat) ?: return@map p
                p.copy(
                    calledUno = real.calledUno,
                    catchable = p.seat in catchableSeats,
                    out = real.out,
                )
            },
            log = sessionLog.toList(),
            unoBurstId = unoBurstSeq,
            unoBurstSeat = unoBurstSeat,
            unoBurstCatch = unoBurstCatch,
        )
        scheduleUnoTimers()
        broadcastCurrent()
    }

    /** 房主权威地把当前引擎状态发给所有客人；快照字符串在主线程同步生成，保证顺序一致。 */
    private fun broadcastCurrent() {
        if (!mpMode) return
        val e = engine ?: return
        stateSeq++
        val seq = stateSeq
        val remaining = turnRemainingForSnapshot()
        val build: (Int) -> String = { seat ->
            e.snapshot(seat, catchableSeats = catchableSeats, turnRemainingMs = remaining)
                .put("seq", seq)
                .toString()
        }
        val link = hostLink
        if (link != null) link.broadcast(build) else Mp.get(getApplication()).broadcastState(build)
    }

    // ---------- 回合计时 ----------

    /**
     * 进入等待点时对齐计时：
     * - 真人/选择座位：满额起表，或恢复同一座位冻结前的剩余；
     * - 机器人/挑战/终局：不计时，冻结记录作废（下一回合是全新回合）。
     * 已经在本座位计时则原样保留（B2 之后主循环还会再对齐一次，不能重新起表）。
     */
    private fun syncTurnClock(e: UnoEngine): Long {
        val seat = when (val wait = nextWaitState(e)) {
            is WaitState.Human -> wait.seat
            is WaitState.Choice -> wait.seat
            else -> -1
        }
        if (!mpMode || seat < 0) {
            turnRunning = false
            turnDeadline = 0L
            turnRound = -1
            turnSeat = -1
            turnFrozenMs = -1L
            return -1L
        }
        if (turnRunning && turnRound == e.roundNumber && turnSeat == seat) {
            return turnRemainingLive()
        }
        val frozen = if (turnFrozenMs >= 0L) TurnClock(turnRound, turnSeat, turnFrozenMs) else null
        val ms = turnClockMs(e.roundNumber, seat, frozen, e.config.turnSeconds)
        turnRound = e.roundNumber
        turnSeat = seat
        turnFrozenMs = -1L
        turnDeadline = clock() + ms
        turnRunning = true
        return ms
    }

    /** 玩家动作落账瞬间冻结计时：动画、结算、思考期间都不再倒数。 */
    private fun freezeTurnClock() {
        if (!turnRunning) return
        turnFrozenMs = turnRemainingLive()
        turnRunning = false
        turnDeadline = 0L
    }

    private fun turnRemainingLive(): Long =
        (turnDeadline - clock()).coerceAtLeast(0L)

    /** 下发给客人的剩余毫秒；-1 表示不显示倒计时（动画/机器人/挑战/选择他人/终局）。 */
    private fun turnRemainingForSnapshot(): Long =
        if (mpMode && turnRunning) turnRemainingLive() else -1L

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
        // 否则该座位停在必打状态、回合不推进，整桌会被卡住）。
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

    /**
     * 每次刷新都做幂等检查：
     * - 剩一张的人 6.5 秒内没喊 UNO 就自动安全（按钮消失）。
     * - 机器人通常会自己喊 UNO；其他机器人会在这段时间里尝试抢喊。
     *
     * UNO 是唯一的异步中断：这些任务只改 UNO 状态 + B3 广播，不参与决策→动画主线。
     */
    private fun scheduleUnoTimers() {
        val e = engine ?: return
        val b = bot ?: return
        val activeRisk = HashSet<Int>()
        e.players.forEach { p ->
            if (p.needsUnoCall && e.phase == RoundPhase.PLAYING) {
                activeRisk += p.seat
                // 自己先看到 UNO 按钮；100ms 后才把头像变红，允许别人抢喊。
                if (p.seat !in catchableSeats && catchArmJobs[p.seat] == null) {
                    catchArmJobs[p.seat] = scope.launch {
                        delay(100)
                        val current = e.players.getOrNull(p.seat)
                        if (current?.needsUnoCall == true && e.phase == RoundPhase.PLAYING) {
                            catchableSeats += p.seat
                        }
                        catchArmJobs.remove(p.seat)
                        refreshUnoOnly()
                    }
                }
                if (unoSafeJobs[p.seat] == null) {
                    unoSafeJobs[p.seat] = scope.launch {
                        delay(6500)
                        if (e.players.getOrNull(p.seat)?.needsUnoCall == true) {
                            e.markUnoSafe(p.seat)
                            unoSafeJobs.remove(p.seat)
                            refreshUnoOnly()
                        } else {
                            unoSafeJobs.remove(p.seat)
                        }
                    }
                }
                if (!p.isHuman && botCallJobs[p.seat] == null) {
                    botCallJobs[p.seat] = scope.launch {
                        delay(b.thinkDelayMs())
                        val target = e.players.getOrNull(p.seat)
                        if (target?.needsUnoCall == true && b.shouldCallUno()) {
                            e.declareUno(p.seat)
                            botCallJobs.remove(p.seat)
                            refreshUnoOnly()
                        } else {
                            botCallJobs.remove(p.seat)
                        }
                    }
                }
                if (catchJobs[p.seat] == null) {
                    catchJobs[p.seat] = scope.launch {
                        // 给人类一点反应时间，机器人在这几轮里尝试抢喊。
                        delay(1700L)
                        repeat(3) {
                            if (!isActive) return@launch
                            val target = e.players.getOrNull(p.seat)
                            if (target?.needsUnoCall != true) return@launch
                            val catchers = e.players.filter {
                                it.seat != p.seat && !it.isHuman && e.phase == RoundPhase.PLAYING
                            }
                            val catcher = catchers.firstOrNull { b.shouldCatchUno() }
                            if (catcher != null && e.challenge == null) {
                                catchJobs.remove(p.seat)
                                catchUnoNow(e, catcher.seat, p.seat)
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
    }

    /** 不计时的等待点用 0 表示“永远等”；计时的用 now + 毫秒数。 */
    private fun clockDeadline(ms: Long): Long =
        if (ms < 0L) 0L else clock() + ms.coerceAtLeast(1L)

    private companion object {
        const val CHALLENGE_TIMEOUT_MS = 18_000L
    }
}
