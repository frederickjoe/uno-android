package com.hfq.uno

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.net.Mp
import com.hfq.uno.net.MpGuestBridge
import com.hfq.uno.ui.CardFlightTiming
import com.hfq.uno.ui.CardFlightUi
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.GameUi
import com.hfq.uno.ui.PlayerUi
import com.hfq.uno.ui.Screen
import com.hfq.uno.ui.flightsFromEvents
import com.hfq.uno.ui.formatEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.hfq.uno.ui.gameUiFromSnapshot
import com.hfq.uno.ui.nextDeckCount
import org.json.JSONArray
import org.json.JSONObject

/** 联机客人端：不跑引擎，只把房主的脱敏快照映射成界面，并把操作原样上行。 */
class GuestViewModel(app: Application) : AndroidViewModel(app), MpGuestBridge {
    var ui by mutableStateOf(GameUi())
        private set

    private val mp = Mp.get(app)
    private var mySeat = 0
    private var baseUi = GameUi()
    private var currentFlights: List<CardFlightUi> = emptyList()
    private var animating = false
    private var swapHiddenSeats = emptySet<Int>()
    private val flightQueue = ArrayDeque<CardFlightUi>()
    // 摸牌动画期间的临时显示：牌堆数字随着起飞逐张减少，迷你手牌等落地才逐个增加。
    private var visualDeckCount: Int? = null
    private val pendingLands = mutableMapOf<Int, Int>()
    // 自己刚摸到、还没落地的牌：先藏起来，随每张飞牌落地再露出来。
    private val pendingMyDraws = mutableListOf<UnoCard>()
    private var flightJob: Job? = null
    private var flightIdSeq = 0L
    private var seenRound = -1
    private var seenEventTotal = 0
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
        flightQueue.clear()
        currentFlights = emptyList()
        swapHiddenSeats = emptySet()
        visualDeckCount = null
        pendingLands.clear()
        pendingMyDraws.clear()
        animating = false
        seenRound = -1
        seenEventTotal = 0
        unoBurstSeq = 0L
        unoBurstSeat = -1
        unoBurstCatch = false
        sessionLog.clear()
        baseUi = GameUi(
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
        ui = baseUi
    }

    override fun onState(snapshot: String) {
        if (ui.screen != Screen.GAME) return
        val obj = runCatching { JSONObject(snapshot) }.getOrNull() ?: return
        val parsed = gameUiFromSnapshot(obj, mySeat, multiplayer = true, guest = true)
        val firstSnapshot = seenRound < 0
        val total = obj.optInt("eventTotal", parsed.rawEvents.size)
        val newCount = if (parsed.roundNumber == seenRound) {
            (total - seenEventTotal).coerceAtLeast(0)
        } else {
            total
        }
        val sameRound = parsed.roundNumber == seenRound
        val newEvents = parsed.rawEvents.takeLast(newCount.coerceAtMost(parsed.rawEvents.size))
        if (!sameRound) {
            if (sessionLog.isNotEmpty()) sessionLog.addLast("")
            // 新一局不重播上一局没播完的动画，避免牌数和牌堆显示错位。
            flightQueue.clear()
            visualDeckCount = null
            pendingLands.clear()
            pendingMyDraws.clear()
        }
        newEvents.forEach {
            sessionLog.addLast(formatEvent(parsed.players, it))
            // 首次快照会把历史事件当“新事件”，别再重播以前的 UNO 特效。
            if (!firstSnapshot) {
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
        seenRound = parsed.roundNumber
        seenEventTotal = total
        val flights = flightsFromEvents(newEvents) { ++flightIdSeq }
        val drawFlights = flights.filter { it.kind == FlightKind.DRAW }
        if (drawFlights.isNotEmpty() && visualDeckCount == null) {
            // 快照给的是摸完后的牌堆数，这里先回到起飞前的数字，再逐张往下减。
            visualDeckCount = if (sameRound) {
                ui.drawPileCount
            } else {
                // 新一局第一份快照：直接用快照的牌堆数加回还没飞完的张数。
                parsed.drawPileCount + drawFlights.size
            }
        }
        drawFlights.forEach { flight ->
            pendingLands[flight.seat] = (pendingLands[flight.seat] ?: 0) + 1
        }
        // No Mercy 摸到 25 张被淘汰时，快照里的 hand 已经清空（扣进了 setAsidePile），
        // 本人视角的 outHand 带着被扣下的整手牌；摸牌动画期间用它当大手牌基线，
        // 否则大手牌会一直停在摸牌前，等动画播完又突然清空。
        val ownOut = parsed.players.firstOrNull { it.seat == mySeat }?.out == true
        val ownDrawPending = drawFlights.any { it.seat == mySeat } ||
            pendingMyDraws.isNotEmpty() ||
            flightQueue.any { it.kind == FlightKind.DRAW && it.seat == mySeat }
        val animationHand = if (ownOut && ownDrawPending && parsed.outHand.isNotEmpty()) {
            parsed.outHand
        } else {
            parsed.myHand
        }
        // 只藏起自己这次新摸到的牌；已经显示的和已经在等待队列里的都不重复藏。
        if (sameRound && drawFlights.any { it.seat == mySeat }) {
            val known = (ui.myHand + pendingMyDraws).toMutableList()
            animationHand.forEach { card ->
                val at = known.indexOf(card)
                if (at >= 0) known.removeAt(at) else pendingMyDraws += card
            }
        }
        flightQueue.addAll(flights)
        if (flightQueue.isEmpty() && flightJob == null) animating = false
        baseUi = parsed.copy(
            myHand = animationHand,
            log = sessionLog.toList(),
            toast = ui.toast,
            unoBurstId = unoBurstSeq,
            unoBurstSeat = unoBurstSeat,
            unoBurstCatch = unoBurstCatch,
        )
        render()
        startFlightJob()
    }

    private fun render() {
        var players = baseUi.players
        // 摸牌还没落地的张数先不显示，落地一张加一张。
        if (pendingLands.isNotEmpty()) {
            players = players.map {
                val pending = pendingLands[it.seat] ?: 0
                if (pending > 0) {
                    it.copy(cardCount = (it.cardCount - pending).coerceAtLeast(0))
                } else {
                    it
                }
            }
        }
        // 换牌起飞时把源座位的迷你手牌清空，看起来就是头像框里的那叠牌飞了出去。
        if (swapHiddenSeats.isNotEmpty()) {
            players = players.map {
                if (it.seat in swapHiddenSeats) it.copy(cardCount = 0) else it
            }
        }
        var hand = baseUi.myHand
        if (pendingMyDraws.isNotEmpty()) {
            val remove = pendingMyDraws.toMutableList()
            val kept = ArrayList<UnoCard>(baseUi.myHand.size)
            baseUi.myHand.forEach { card ->
                val at = remove.indexOf(card)
                if (at >= 0) remove.removeAt(at) else kept += card
            }
            hand = kept
        }
        ui = baseUi.copy(
            myHand = hand,
            players = players,
            drawPileCount = visualDeckCount ?: baseUi.drawPileCount,
            toast = ui.toast,
            animating = animating,
            flights = currentFlights,
        )
    }

    private fun startFlightJob() {
        if (flightJob != null) return
        flightJob = viewModelScope.launch {
            while (flightQueue.isNotEmpty()) {
                // 连续的换牌合成一波同时播放；出牌/摸牌仍然一张一张排队。
                val wave = mutableListOf(flightQueue.removeFirst())
                if (wave[0].kind == FlightKind.SWAP) {
                    while (flightQueue.isNotEmpty() && flightQueue.first().kind == FlightKind.SWAP) {
                        wave += flightQueue.removeFirst()
                    }
                }
                currentFlights = wave
                swapHiddenSeats = wave.filter { it.kind == FlightKind.SWAP }.map { it.seat }.toSet()
                if (wave.any { it.kind == FlightKind.DRAW }) {
                    // 牌从牌堆起飞，数字先减 1；显示到 0 还有牌飞说明洗过牌，跳到新牌堆数。
                    val drawsAfter = flightQueue.count { it.kind == FlightKind.DRAW }
                    visualDeckCount = nextDeckCount(
                        current = visualDeckCount ?: baseUi.drawPileCount,
                        finalDeck = baseUi.drawPileCount,
                        drawsAfter = drawsAfter,
                    )
                }
                animating = true
                render()
                delay(wave.maxOf { CardFlightTiming.durationMs(it) })
                val draws = wave.filter { it.kind == FlightKind.DRAW }
                if (draws.isNotEmpty()) {
                    // 牌落到座位，迷你手牌才 +1；自己摸的牌同时在大牌里露出来。
                    draws.forEach { flight ->
                        val pending = pendingLands[flight.seat] ?: 0
                        if (pending > 0) pendingLands[flight.seat] = pending - 1
                        if (flight.seat == mySeat && pendingMyDraws.isNotEmpty()) {
                            pendingMyDraws.removeAt(0)
                        }
                    }
                    render()
                }
            }
            swapHiddenSeats = emptySet()
            currentFlights = emptyList()
            animating = false
            visualDeckCount = null
            pendingLands.clear()
            pendingMyDraws.clear()
            // 被淘汰玩家的大手牌只在逐张摸牌动画期间保留，播完后恢复为空。
            if (baseUi.players.firstOrNull { it.seat == mySeat }?.out == true) {
                baseUi = baseUi.copy(myHand = emptyList())
            }
            render()
            flightJob = null
        }
    }

    override fun onKicked(reason: String) {
        flightJob?.cancel()
        flightJob = null
        flightQueue.clear()
        currentFlights = emptyList()
        swapHiddenSeats = emptySet()
        visualDeckCount = null
        pendingLands.clear()
        pendingMyDraws.clear()
        animating = false
        sessionLog.clear()
        baseUi = GameUi()
        ui = baseUi
    }

    fun playCard(index: Int, color: UnoColor? = null) {
        if (animating) return
        if (!mp.guestPlay(index, color?.name)) {
            ui = ui.copy(toast = com.hfq.uno.i18n.tr(R.string.net_disconnected))
        }
    }

    fun drawCard() {
        if (animating) return
        mp.guestDraw()
    }

    fun pass() {
        if (animating) return
        mp.guestPass()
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
        if (animating) return
        // 先本地收起挑战弹窗，别挡住随后飞进来的罚抽牌，并临时锁住操作。
        baseUi = baseUi.copy(challenge = null)
        animating = true
        render()
        mp.guestChallenge(accept = !challengeIt)
    }

    /** No Mercy：出 7 后选择换牌对象。上行动画期间也放行，合法性由房主校验。 */
    fun chooseSwapTarget(targetSeat: Int) {
        baseUi = baseUi.copy(pendingSwapSeat = -1)
        render()
        mp.guestSwapTarget(targetSeat)
    }

    /** No Mercy：颜色轮盘选择颜色。同换牌，动画期间也放行。 */
    fun chooseRouletteColor(color: UnoColor) {
        baseUi = baseUi.copy(rouletteSeat = -1)
        render()
        mp.guestRoulette(color.name)
    }

    fun nextRound() {
        if (animating) return
        mp.guestNextRound()
    }

    fun leave() {
        flightJob?.cancel()
        flightJob = null
        flightQueue.clear()
        currentFlights = emptyList()
        swapHiddenSeats = emptySet()
        visualDeckCount = null
        pendingLands.clear()
        pendingMyDraws.clear()
        animating = false
        mp.guestLeave()
        baseUi = GameUi()
        ui = baseUi
    }
}
