package com.hfq.uno

import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 串行主循环的等待点推导与回合计时策略（纯函数）。 */
class GameFlowTest {

    private fun classicEngine(players: Int = 4): UnoEngine =
        UnoEngine(UnoConfig(playerCount = players, mode = GameMode.CLASSIC))

    private fun mercyEngine(players: Int = 4): UnoEngine =
        UnoEngine(UnoConfig(playerCount = players, mode = GameMode.NO_MERCY))

    @Test
    fun roundOverBeforeStartWaitsForNextRound() {
        val e = classicEngine()
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertEquals(WaitState.RoundOver, nextWaitState(e))
    }

    @Test
    fun humanSeatDerivesHumanWait() {
        val e = classicEngine()
        e.players[0].isHuman = true
        e.startRound()
        // startRound 的起手座位 = (roundNumber-1) % players.size = 0。
        assertEquals(0, e.currentSeat)
        assertEquals(WaitState.Human(0), nextWaitState(e))
    }

    @Test
    fun botSeatDerivesBotWait() {
        val e = classicEngine()
        e.startRound()
        assertEquals(0, e.currentSeat)
        assertEquals(WaitState.Bot(0), nextWaitState(e))
    }

    @Test
    fun challengePausesEveryoneElse() {
        val e = classicEngine()
        e.players.forEach { it.isHuman = true }
        e.startRound()
        assertTrue(e.debugForceDrawFourChallenge(targetSeat = 1))
        // 挑战期间牌局暂停：只等 +4 目标，不管 currentSeat 是谁。
        assertEquals(WaitState.Challenge(1), nextWaitState(e))
    }

    @Test
    fun mercySwapChoiceWinsOverCurrentSeat() {
        val e = mercyEngine()
        e.startRound()
        assertTrue(e.debugForceSwap(2))
        assertEquals(WaitState.Choice(2), nextWaitState(e))
    }

    @Test
    fun mercyRouletteChoiceWinsOverCurrentSeat() {
        val e = mercyEngine()
        e.startRound()
        assertTrue(e.debugForceRoulette(1))
        assertEquals(WaitState.Choice(1), nextWaitState(e))
    }

    @Test
    fun nextRoundStartsFromFullClock() {
        // 同一座位连续操作（摸牌后还是自己）恢复冻结前的剩余。
        val resumed = turnClockMs(
            round = 3,
            seat = 1,
            frozen = TurnClock(3, 1, 4_200L),
            turnSeconds = 10,
        )
        assertEquals(4_200L, resumed)
    }

    @Test
    fun differentSeatOrRoundGetsFullClock() {
        val full = 10_000L
        // 换人：满额。
        assertEquals(
            full,
            turnClockMs(3, 2, TurnClock(3, 1, 4_200L), 10),
        )
        // 下一局：满额。
        assertEquals(
            full,
            turnClockMs(4, 1, TurnClock(3, 1, 4_200L), 10),
        )
        // 冻结剩余被耗尽：满额，不能给 0 秒。
        assertEquals(
            full,
            turnClockMs(3, 1, TurnClock(3, 1, 0L), 10),
        )
        // 没有冻结记录：满额。
        assertEquals(full, turnClockMs(3, 1, null, 10))
    }

    @Test
    fun turnSecondsIsClamped() {
        assertEquals(5_000L, turnClockMs(1, 0, null, 1))
        assertEquals(60_000L, turnClockMs(1, 0, null, 999))
    }

    @Test
    fun timedSeatOnlyCountsHumanTurnsAndHumanChoices() {
        val e = mercyEngine()
        e.startRound()
        // 机器人回合不计时。
        assertEquals(-1, timedSeatFor(e))
        e.players[0].isHuman = true
        assertEquals(0, timedSeatFor(e))
        // 7 换牌/颜色轮盘：真人选择计时，机器人选择不计时。
        assertTrue(e.debugForceSwap(0))
        assertEquals(0, timedSeatFor(e))
        assertTrue(e.debugForceSwap(1))
        assertEquals(-1, timedSeatFor(e))
        assertTrue(e.debugForceRoulette(1))
        assertEquals(-1, timedSeatFor(e))
        e.players[1].isHuman = true
        assertEquals(1, timedSeatFor(e))
    }
}
