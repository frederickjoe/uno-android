package com.hfq.uno

import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.CardFlightUi
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.GameUi
import com.hfq.uno.ui.flightsFromEvents
import com.hfq.uno.ui.gameUiFromSnapshot
import com.hfq.uno.ui.guestAnimationHand
import com.hfq.uno.ui.guestFlightPace
import com.hfq.uno.ui.hideNewGuestDraws
import com.hfq.uno.ui.nextDeckCount
import com.hfq.uno.ui.renderGuestDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模拟联机环境：真引擎当房主权威端，按座位下发脱敏快照，
 * 客人端用线上映射（gameUiFromSnapshot）和线上显示规则（ui/GuestDisplay.kt）
 * 逐帧推进动画。动画编排复刻 GuestViewModel 的协程循环，显示规则全部走生产代码。
 */
class GuestMultiplayerSimTest {

    /** 极简客人端模拟：状态字段与 GuestViewModel 一一对应，动画按波推进。 */
    private class GuestSim(private val engine: UnoEngine, private val mySeat: Int) {
        var baseUi: GameUi = GameUi()
            private set
        var ui: GameUi = GameUi()
            private set
        private val pendingLands = mutableMapOf<Int, Int>()
        private val pendingMyDraws = mutableListOf<UnoCard>()
        private var swapHiddenSeats = emptySet<Int>()
        private var visualDeckCount: Int? = null
        private val flightQueue = ArrayDeque<CardFlightUi>()
        private var currentFlights: List<CardFlightUi> = emptyList()
        private var animating = false
        private var seenRound = -1
        private var seenEventTotal = 0
        private var flightIdSeq = 0L

        /** 房主 refresh() 广播：客人收到自己视角的脱敏快照。 */
        fun onState() {
            val obj = engine.snapshot(mySeat)
            val parsed = gameUiFromSnapshot(obj, mySeat, multiplayer = true, guest = true)
            val sameRound = parsed.roundNumber == seenRound
            val total = obj.optInt("eventTotal", parsed.rawEvents.size)
            val newCount = if (sameRound) {
                (total - seenEventTotal).coerceAtLeast(0)
            } else {
                total
            }
            val newEvents = parsed.rawEvents.takeLast(newCount.coerceAtMost(parsed.rawEvents.size))
            seenRound = parsed.roundNumber
            seenEventTotal = total
            if (!sameRound) {
                // 新一局不重播上一局没播完的动画。
                flightQueue.clear()
                visualDeckCount = null
                pendingLands.clear()
                pendingMyDraws.clear()
            }
            val flights = flightsFromEvents(newEvents) { ++flightIdSeq }
            val drawFlights = flights.filter { it.kind == FlightKind.DRAW }
            if (drawFlights.isNotEmpty() && visualDeckCount == null) {
                visualDeckCount = if (sameRound) {
                    ui.drawPileCount
                } else {
                    parsed.drawPileCount + drawFlights.size
                }
            }
            drawFlights.forEach { flight ->
                pendingLands[flight.seat] = (pendingLands[flight.seat] ?: 0) + 1
            }
            val ownDrawPending = drawFlights.any { it.seat == mySeat } ||
                pendingMyDraws.isNotEmpty() ||
                flightQueue.any { it.kind == FlightKind.DRAW && it.seat == mySeat }
            val animationHand = guestAnimationHand(parsed, mySeat, ownDrawPending)
            if (sameRound && drawFlights.any { it.seat == mySeat }) {
                hideNewGuestDraws(ui.myHand, pendingMyDraws, animationHand)
            }
            flightQueue.addAll(flights)
            if (flightQueue.isEmpty() && currentFlights.isEmpty()) animating = false
            baseUi = parsed.copy(myHand = animationHand)
            compose()
        }

        /** 播一波飞牌（摸牌/出牌一张一波）：先起飞帧，再落地帧。 */
        fun advance() {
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
            compose()
            val draws = wave.filter { it.kind == FlightKind.DRAW }
            draws.forEach { flight ->
                val pending = pendingLands[flight.seat] ?: 0
                if (pending > 0) pendingLands[flight.seat] = pending - 1
                if (flight.seat == mySeat && pendingMyDraws.isNotEmpty()) {
                    pendingMyDraws.removeAt(0)
                }
            }
            if (draws.isNotEmpty()) compose()
        }

        /** 把队列播空并做收尾（对应 startFlightJob 循环退出后的清理）。 */
        fun drainAll() {
            while (flightQueue.isNotEmpty()) advance()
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
            compose()
        }

        /** 客人端 respondChallenge 的本地部分：收起挑战按钮 + 乐观锁住操作。 */
        fun respondChallengeLocally() {
            baseUi = baseUi.copy(challenge = null)
            animating = true
            compose()
        }

        private fun compose() {
            ui = renderGuestDisplay(
                base = baseUi,
                pendingLands = pendingLands,
                swapHiddenSeats = swapHiddenSeats,
                pendingMyDraws = pendingMyDraws,
                visualDeckCount = visualDeckCount,
                currentFlights = currentFlights,
                queueEmpty = flightQueue.isEmpty(),
                animating = animating,
                toast = null,
            )
        }

        fun countOf(seat: Int): Int = ui.players.first { it.seat == seat }.cardCount
    }

    @Test
    fun catchPenaltyDrawsNeverShowUnoButtonOnGuest() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 7L)
        e.startRound()
        val guest = 1
        // 客人被发到只剩一张且没喊 UNO：第一份快照后中央按钮出现。
        e.players[guest].hand.clear()
        e.players[guest].hand += UnoCard(e.currentColor, UnoType.NUMBER, 3)
        e.players[guest].calledUno = false
        val sim = GuestSim(e, guest)
        sim.onState()
        assertTrue(sim.ui.needsMyUnoCall)
        assertEquals(1, sim.countOf(guest))

        // 别人抢喊：引擎罚抽 2 张，快照原始状态（3 张）必须让按钮立刻消失。
        assertTrue(e.catchUno(2, guest).ok)
        assertEquals(3, e.players[guest].cardCount)
        sim.onState()
        // 旧实现读显示张数：这里 3 张里还有 2 张没落地，显示停在 1，按钮会闪现甚至卡住。
        assertEquals(1, sim.countOf(guest))
        assertFalse(sim.ui.needsMyUnoCall)

        // 逐张落地：显示张数 1 → 2 → 3，按钮全程不出现。
        sim.advance()
        assertEquals(2, sim.countOf(guest))
        assertFalse(sim.ui.needsMyUnoCall)
        sim.drainAll()
        assertEquals(3, sim.countOf(guest))
        assertFalse(sim.ui.needsMyUnoCall)
        assertEquals(3, sim.ui.myHand.size)
    }

    @Test
    fun guestUnoCallClearsButtonInNextSnapshot() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 8L)
        e.startRound()
        val guest = 1
        e.players[guest].hand.clear()
        e.players[guest].hand += UnoCard(e.currentColor, UnoType.NUMBER, 5)
        e.players[guest].calledUno = false
        val sim = GuestSim(e, guest)
        sim.onState()
        assertTrue(sim.ui.needsMyUnoCall)

        // 客人点中央按钮 → 房主结算 declareUno → 下一次广播按钮消失。
        assertTrue(e.declareUno(guest).ok)
        sim.onState()
        assertFalse(sim.ui.needsMyUnoCall)
        assertEquals(1, sim.countOf(guest))
    }

    @Test
    fun eliminationDrawAnimatesOnGuestWhileRoundContinues() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 13L)
        e.startRound()
        val guest = e.nextSeat(e.currentSeat)
        e.debugFillHand(guest, 23)
        e.debugForcePenalty(guest, 10)
        val sim = GuestSim(e, guest)
        sim.onState()
        assertEquals(23, sim.ui.myHand.size)

        // 接罚抽链：摸 2 张到 25 张被淘汰（还剩 3 人，回合继续）。
        assertTrue(e.drawCard(guest).ok)
        assertTrue(e.players[guest].out)
        assertEquals(25, e.players[guest].outHand.size)
        assertFalse(e.phase == RoundPhase.ROUND_OVER)
        sim.onState()
        // 快照里 hand 已清空、只有本人带 outHand：动画期间大手牌以 outHand 为基线逐张补。
        assertFalse(sim.ui.roundOver)
        assertEquals(23, sim.ui.myHand.size)
        assertEquals(0, sim.countOf(guest))
        sim.advance()
        assertEquals(24, sim.ui.myHand.size)
        sim.advance()
        assertEquals(25, sim.ui.myHand.size)
        sim.drainAll()
        // 播空收尾：被淘汰的大手牌收走，只留头像上的淘汰标记。
        assertTrue(sim.ui.myHand.isEmpty())
        assertEquals(0, sim.countOf(guest))
        assertFalse(sim.ui.roundOver)
    }

    @Test
    fun challengeFailPenaltyDrawsAnimateOnGuest() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 9L)
        e.startRound()
        val guest = 1
        // 房主端：+4 打向客人，进入挑战待决（sourceHadMatchingColor=false → 挑战失败）。
        assertTrue(e.debugForceDrawFourChallenge(targetSeat = guest, sourceHadMatchingColor = false))
        val sim = GuestSim(e, guest)
        sim.onState()
        assertEquals(guest, sim.ui.challenge?.targetSeat)

        // 客人点「挑战」：本地收起按钮并乐观锁住，等房主结算快照。
        sim.respondChallengeLocally()
        assertEquals(null, sim.ui.challenge)

        // 房主结算：挑战失败 → 目标抽 4+2=6 张，回合给下家。
        val handBefore = e.players[guest].cardCount
        assertTrue(e.respondChallenge(guest, challengeIt = true).ok)
        assertEquals(handBefore + 6, e.players[guest].cardCount)
        sim.onState()
        // 摸牌动画期间：显示张数先停在摸牌前，逐张落地后补齐，乐观锁随动画播完解除。
        assertEquals(handBefore, sim.countOf(guest))
        assertFalse(sim.ui.needsMyUnoCall)
        sim.drainAll()
        assertEquals(handBefore + 6, sim.countOf(guest))
        assertEquals(handBefore + 6, sim.ui.myHand.size)
        assertFalse(sim.ui.animating)
        assertFalse(sim.ui.roundOver)
        // 回合已经移到下家，客人解锁后可以正常等待自己的回合。
        assertEquals(e.nextSeat(guest), sim.ui.currentSeat)
    }

    @Test
    fun guestFlightPaceAcceleratesWithBacklog() {
        assertEquals(1f, guestFlightPace(0), 0f)
        assertEquals(1f, guestFlightPace(2), 0f)
        assertEquals(0.55f, guestFlightPace(3), 0f)
        assertEquals(0.55f, guestFlightPace(5), 0f)
        assertEquals(0.3f, guestFlightPace(6), 0f)
        assertEquals(0.3f, guestFlightPace(9), 0f)
        assertEquals(0.14f, guestFlightPace(10), 0f)
        assertEquals(0.14f, guestFlightPace(40), 0f)
        // 积压越多速度倍率越小（单调不增），保证队列一定能追平。
        (1..40).forEach { backlog ->
            assertTrue(guestFlightPace(backlog) <= guestFlightPace(backlog - 1))
        }
        assertTrue(guestFlightPace(40) > 0f)
    }

    @Test
    fun roundOverPanelWaitsForFlightsOnGuest() {
        val e = UnoEngine(UnoConfig(playerCount = 2, mode = GameMode.NO_MERCY), seed = 13L)
        e.startRound()
        val guest = e.nextSeat(e.currentSeat)
        e.debugFillHand(guest, 23)
        e.debugForcePenalty(guest, 10)
        val sim = GuestSim(e, guest)
        sim.onState()

        // 2 人局：罚抽淘汰后只剩房主一人，回合立刻结束。
        assertTrue(e.drawCard(guest).ok)
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        sim.onState()
        // 快照已是 roundOver，但 2 张摸牌飞牌还在队列里：结算面板被压住，先播淘汰动画。
        assertTrue(sim.baseUi.roundOver)
        assertFalse(sim.ui.roundOver)
        assertEquals(23, sim.ui.myHand.size)
        sim.advance()
        // 动画开跑：animating 置位，面板仍被压住。
        assertTrue(sim.ui.animating)
        assertFalse(sim.ui.roundOver)
        assertEquals(24, sim.ui.myHand.size)
        sim.drainAll()
        // 动画播完：面板出现，被淘汰的大手牌收走。
        assertTrue(sim.ui.roundOver)
        assertFalse(sim.ui.animating)
        assertTrue(sim.ui.myHand.isEmpty())
    }
}
