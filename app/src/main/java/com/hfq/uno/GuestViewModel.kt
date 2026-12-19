package com.hfq.uno

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.net.Mp
import com.hfq.uno.net.MpGuestBridge
import com.hfq.uno.ui.GameUi
import com.hfq.uno.ui.PlayerUi
import com.hfq.uno.ui.Screen
import com.hfq.uno.ui.TableDisplay
import com.hfq.uno.ui.formatEvent
import com.hfq.uno.ui.gameUiFromSnapshot
import com.hfq.uno.ui.guestWaveDurationMs
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 联机客人端：不跑引擎，只把房主的脱敏快照映射成界面，并把操作原样上行。 */
class GuestViewModel(app: Application) : AndroidViewModel(app), MpGuestBridge {
    var ui by mutableStateOf(GameUi())
        private set

    // debug 联调日志开关（debug 包才输出飞牌积压，配合 HostSimulatorTest 用）。
    private val isDebugBuild = runCatching {
        (app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }.getOrDefault(false)

    private val mp = Mp.get(app)
    private var mySeat = 0
    private val display = TableDisplay(mySeat)
    private var animating = false
    private var flightJob: Job? = null

    /**
     * 挑战应答已经发出、还在等房主确认：期间锁住操作。
     * 只要收到一份**更新的**快照就解除——哪怕这条上行被房主当成过期动作丢弃
     * （`seq < actionSeq`）也不会播任何快照，不能让它把动作区一直锁成空白。
     */
    private var awaitingChallengeAck = false

    /** 最近一份快照的序号：上行动作带上它，房主用来丢弃上一状态里点出来的迟到动作。 */
    private var seenSeq = 0L
    private var unoBurstSeq = 0L
    private var unoBurstSeat = -1
    private var unoBurstCatch = false
    private val sessionLog = ArrayDeque<String>()

    init {
        mp.guestBridge = this
    }

    fun ensureBridge() {
        mp.guestBridge = this
    }

    override fun onWelcome(seat: Int, room: JSONObject) {
        mySeat = seat
        display.mySeat = seat
        mp.guestRoomUpdated(room.optJSONArray("players") ?: JSONArray())
    }

    override fun onRoomUpdate(players: JSONArray) {
        mp.guestRoomUpdated(players)
    }

    override fun onStartGame(seat: Int, config: JSONObject, players: JSONArray) {
        mySeat = seat
        val difficulty = runCatching {
            Difficulty.valueOf(config.optString("difficulty", Difficulty.NORMAL.name))
        }.getOrDefault(Difficulty.NORMAL)
        val playerUis = ArrayList<PlayerUi>()
        for (i in 0 until players.length()) {
            val p = players.optJSONObject(i) ?: continue
            val s = p.optInt("seat", i)
            playerUis += PlayerUi(
                seat = s,
                name = p.optString("name"),
                avatar = p.optString("avatar"),
                isHuman = !p.optBoolean("bot"),
                cardCount = 0,
                calledUno = false,
                roundWins = 0,
                connected = true,
                isMe = s == seat,
                isTurn = false,
            )
        }
        playerUis.sortBy { it.seat }
        flightJob?.cancel()
        flightJob = null
        animating = false
        awaitingChallengeAck = false
        unoBurstSeq = 0L
        unoBurstSeat = -1
        unoBurstCatch = false
        sessionLog.clear()
        val initial = GameUi(
            screen = Screen.GAME,
            config = com.hfq.uno.engine.UnoConfig(
                playerCount = config.optInt("playerCount", playerUis.size).coerceIn(2, 12),
                startingHand = config.optInt("startingHand", 7),
                difficulty = difficulty,
                turnSeconds = config.optInt("turnSeconds", 10).coerceIn(5, 60),
                mode = com.hfq.uno.engine.GameMode.fromName(config.optString("mode")),
            ),
            players = playerUis,
            mySeat = seat,
            multiplayer = true,
            guest = true,
        )
        display.reset(initial, seat)
        ui = display.ui
    }

    override fun onState(snapshot: String) {
        if (ui.screen != Screen.GAME) return
        val obj = runCatching { JSONObject(snapshot) }.getOrNull() ?: return
        val parsed = gameUiFromSnapshot(obj, mySeat, multiplayer = true, guest = true)
        val snapshotSeq = obj.optLong("seq", seenSeq)
        // 挑战应答发出后等房主确认：只要来了更新的快照就解除等待，
        // 上行被房主当过期动作丢弃时不会再有别的东西来解锁。
        if (awaitingChallengeAck && snapshotSeq > seenSeq) awaitingChallengeAck = false
        seenSeq = snapshotSeq
        if (!display.isSameRound(parsed.roundNumber)) {
            // 新一局不重播上一局没播完的动画。
            flightJob?.cancel()
            flightJob = null
            animating = false
            awaitingChallengeAck = false
        }
        val delta = display.ingest(parsed)
        if (!delta.sameRound && sessionLog.isNotEmpty()) sessionLog.addLast("")
        delta.newEvents.forEach {
            sessionLog.addLast(formatEvent(parsed.players, it))
            // 首次快照会把历史事件当“新事件”，别再重播以前的 UNO 特效。
            if (!delta.firstSnapshot) {
                when (it) {
                    is UnoEvent.UnoCalled -> {
                        unoBurstSeq++
                        unoBurstSeat = it.seat
                        unoBurstCatch = false
                    }

                    is UnoEvent.UnoCaught -> {
                        unoBurstSeq++
                        unoBurstSeat = it.catcher
                        unoBurstCatch = true
                    }

                    else -> Unit
                }
            }
        }
        while (sessionLog.size > 300) sessionLog.removeFirst()
        display.updateBase { base ->
            base.copy(
                log = sessionLog.toList(),
                toast = ui.toast,
                unoBurstId = unoBurstSeq,
                unoBurstSeat = unoBurstSeat,
                unoBurstCatch = unoBurstCatch,
            )
        }
        if (!display.hasQueuedFlights() && flightJob?.isActive != true) animating = false
        // debug 联调：直接量客人端飞牌积压，配合 HostSimulatorTest 诊断掉队。
        if (isDebugBuild) {
            android.util.Log.d(
                "UnoMp",
                "guest queue=${display.queuedFlightCount()} animating=$animating flights=${delta.flights.size}",
            )
        }
        render()
        startFlightJob()
    }

    private fun render() {
        display.render(animating = animating, toast = ui.toast)
        ui = display.ui
    }

    private fun startFlightJob() {
        // 只认「还活着」的 Job：Dispatchers.Main.immediate 下协程体可能同步跑完，
        // 字段里会残留一个已完成的 Job，按 != null 判断会让播放彻底停摆。
        if (flightJob?.isActive == true) return
        // LAZY + 先赋值再 start：否则体内的 flightJob = null 会被外层赋值覆盖，
        // 又变回一个“看似在播”的已完成 Job（队列只增不减、摸牌动画永远不出）。
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            playFlightQueue()
        }
        flightJob = job
        job.start()
    }

    private suspend fun playFlightQueue() {
        while (display.hasQueuedFlights()) {
            // 连续的换牌合成一波同时播放；出牌/摸牌仍然一张一张排队。
            val rawWave = display.nextWave()
            val batchId = rawWave.firstOrNull()?.batchId ?: 0L
            // 只有队列里已经排进了下一份快照的飞牌（真正掉队）才加速；
            // 同一份快照里的多张罚抽、0 传牌的 PLAY+SWAP 波不是掉队，必须和房主同速。
            val behind = display.hasQueuedBatchOtherThan(batchId)
            val durationMs = guestWaveDurationMs(
                wave = rawWave,
                queuedFlightsAfterWave = display.queuedFlightCount(),
                behind = behind,
            )
            // 动画时长和本波 delay 必须一致：否则加速时段里卡片还在中途就被清掉，看起来一卡一卡。
            val wave = rawWave.map { it.copy(durationMs = durationMs) }
            display.onWaveStart(wave)
            animating = true
            render()
            delay(durationMs)
            display.landWave(wave)
            render()
        }
        animating = false
        display.finishPlayback()
        render()
        flightJob = null
    }

    private fun resetLocal() {
        flightJob?.cancel()
        flightJob = null
        animating = false
        awaitingChallengeAck = false
        display.reset()
        ui = display.ui
    }

    override fun onKicked(reason: String) {
        resetLocal()
        sessionLog.clear()
        ui = GameUi()
    }

    fun playCard(index: Int, color: UnoColor? = null) {
        if (animating) return
        if (!mp.guestPlay(index, color?.name, seenSeq)) {
            ui = ui.copy(toast = com.hfq.uno.i18n.tr(R.string.net_disconnected))
        }
    }

    fun drawCard() {
        if (animating) return
        mp.guestDraw(seenSeq)
    }

    fun pass() {
        if (animating) return
        mp.guestPass(seenSeq)
    }

    fun callUno() {
        // 飞行动画期间也允许立即发送，避免按钮可点时反而点不动。
        mp.guestUno(mySeat)
    }

    fun catchUno(targetSeat: Int) {
        // 抢喊立即上行；房主会立刻结算，罚抽飞牌追加到当前动画队列后面。
        mp.guestUno(targetSeat)
    }

    fun respondChallenge(challengeIt: Boolean) {
        if (animating || awaitingChallengeAck) return
        // 先本地收起挑战弹窗，别挡住随后飞进来的罚抽牌，并临时锁住操作。
        display.updateBase { it.copy(challenge = null) }
        awaitingChallengeAck = true
        animating = true
        render()
        if (!mp.guestChallenge(accept = !challengeIt, seq = seenSeq)) {
            // 发送失败（已断线）：立刻解锁，别让玩家对着没有按钮的牌桌干等。
            awaitingChallengeAck = false
            animating = false
            render()
            ui = ui.copy(toast = com.hfq.uno.i18n.tr(R.string.net_disconnected))
        }
    }

    /** No Mercy：出 7 后选择换牌对象。上行动画期间也放行，合法性由房主校验。 */
    fun chooseSwapTarget(targetSeat: Int) {
        display.updateBase { it.copy(pendingSwapSeat = -1) }
        render()
        mp.guestSwapTarget(targetSeat, seenSeq)
    }

    /** No Mercy：颜色轮盘选择颜色。同换牌，动画期间也放行。 */
    fun chooseRouletteColor(color: UnoColor) {
        display.updateBase { it.copy(rouletteSeat = -1) }
        render()
        mp.guestRoulette(color.name, seenSeq)
    }

    fun nextRound() {
        if (animating) return
        mp.guestNextRound(seenSeq)
    }

    fun leave() {
        resetLocal()
        sessionLog.clear()
        mp.guestLeave()
    }
}
