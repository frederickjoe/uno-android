package com.hfq.uno

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.CardFlightTiming
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.flightWaves
import com.hfq.uno.ui.flightsFromEvents
import com.hfq.uno.ui.guestWaveDurationMs
import com.hfq.uno.ui.hidePendingDraws
import com.hfq.uno.ui.nextDeckCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardFlightTest {
    @Test
    fun playedAndDrawnEventsBecomeDirectionalFlights() {
        var id = 0L
        val card = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        val flights = flightsFromEvents(
            listOf(
                UnoEvent.Played(seat = 3, card = card, cardIndex = 2),
                UnoEvent.Drew(seat = 1, count = 2, penalty = true),
                UnoEvent.UnoCaught(catcher = 0, target = 1, penalty = 2),
            ),
        ) { ++id }
        // 1 张出牌 + 2 张摸牌 + 2 张抢喊罚抽，多张摸牌拆成一张一个 flight。
        assertEquals(5, flights.size)
        assertEquals(FlightKind.PLAY, flights[0].kind)
        assertEquals(3, flights[0].seat)
        assertEquals(card, flights[0].card)
        assertEquals(2, flights[0].cardIndex)
        assertEquals(FlightKind.DRAW, flights[1].kind)
        assertEquals(1, flights[1].seat)
        assertEquals(1, flights[1].count)
        assertTrue(flights[1].quick)
        assertEquals(FlightKind.DRAW, flights[2].kind)
        assertEquals(1, flights[2].seat)
        assertTrue(flights[2].quick)
        assertEquals(FlightKind.DRAW, flights[3].kind)
        assertEquals(1, flights[3].seat)
        assertTrue(flights[3].quick)
        assertEquals(FlightKind.DRAW, flights[4].kind)
        assertTrue(flights[4].quick)
        assertEquals(CardFlightTiming.PLAY_MS, CardFlightTiming.durationMs(flights[0]))
        assertEquals(CardFlightTiming.DRAW_CHAIN_MS, CardFlightTiming.durationMs(flights[2]))
    }

    @Test
    fun singleDrawUsesNormalDurationAndRouletteSplits() {
        var id = 0L
        val flights = flightsFromEvents(
            listOf(
                UnoEvent.Drew(seat = 2, count = 1),
                UnoEvent.RouletteResult(seat = 2, color = UnoColor.RED, count = 3),
            ),
        ) { ++id }
        assertEquals(4, flights.size)
        assertEquals(false, flights[0].quick)
        assertEquals(CardFlightTiming.DRAW_MS, CardFlightTiming.durationMs(flights[0]))
        assertTrue(flights.drop(1).all { it.quick })
        assertTrue(flights.drop(1).all { it.seat == 2 })
    }

    @Test
    fun handsPassedAndSwappedBecomeSeatToSeatFlights() {
        var id = 0L
        val pass = UnoEvent.HandsPassed(
            seat = 0,
            moves = listOf(
                UnoEvent.HandMove(source = 0, target = 1, count = 3),
                UnoEvent.HandMove(source = 1, target = 2, count = 4),
                UnoEvent.HandMove(source = 2, target = 0, count = 5),
            ),
        )
        val swap = UnoEvent.HandsSwapped(
            source = 1,
            target = 2,
            moves = listOf(
                UnoEvent.HandMove(source = 1, target = 2, count = 2),
                UnoEvent.HandMove(source = 2, target = 1, count = 6),
            ),
        )
        val flights = flightsFromEvents(listOf(pass, swap)) { ++id }

        assertEquals(5, flights.size)
        assertEquals(FlightKind.SWAP, flights[0].kind)
        assertEquals(0, flights[0].seat)
        assertEquals(1, flights[0].toSeat)
        assertEquals(3, flights[0].count)
        assertTrue(!flights[0].quick)
        assertEquals(CardFlightTiming.SWAP_MS, CardFlightTiming.durationMs(flights[0]))
        assertEquals(1, flights[3].seat)
        assertEquals(2, flights[3].toSeat)
        assertEquals(2, flights[3].count)
        assertEquals(CardFlightTiming.SWAP_MS, CardFlightTiming.durationMs(flights[3]))
    }

    @Test
    fun consecutiveSwapsPlayInOneWaveAndDrawsStaySequential() {
        var id = 0L
        fun swap(source: Int, target: Int, count: Int) = UnoEvent.HandsPassed(
            seat = 0,
            moves = listOf(UnoEvent.HandMove(source, target, count)),
        )
        val flights = flightsFromEvents(
            listOf(
                UnoEvent.Played(0, UnoCard(UnoColor.RED, UnoType.NUMBER, 0), cardIndex = 0),
                swap(0, 1, 4),
                swap(1, 2, 5),
                swap(2, 0, 6),
                UnoEvent.Drew(seat = 0, count = 2),
            ),
        ) { ++id }
        val waves = flightWaves(flights)

        // 出牌一波，三个玩家的换牌合成一波同时飞，最后两张摸牌各占一波。
        assertEquals(4, waves.size)
        assertEquals(1, waves[0].size)
        assertEquals(3, waves[1].size)
        assertTrue(waves[1].all { it.kind == FlightKind.SWAP })
        assertEquals(1, waves[2].size)
        assertEquals(1, waves[3].size)
    }

    @Test
    fun handMoveEventsSurviveJsonRoundTrip() {
        val pass = UnoEvent.HandsPassed(
            seat = 2,
            moves = listOf(UnoEvent.HandMove(source = 2, target = 3, count = 7)),
        )
        val decodedPass = UnoEvent.fromJson(pass.toJson()) as UnoEvent.HandsPassed
        assertEquals(pass.moves, decodedPass.moves)

        val swap = UnoEvent.HandsSwapped(
            source = 1,
            target = 2,
            moves = listOf(
                UnoEvent.HandMove(source = 1, target = 2, count = 3),
                UnoEvent.HandMove(source = 2, target = 1, count = 5),
            ),
        )
        val decodedSwap = UnoEvent.fromJson(swap.toJson()) as UnoEvent.HandsSwapped
        assertEquals(swap.moves, decodedSwap.moves)
    }

    @Test
    fun playedEventJsonKeepsCardIndex() {
        val card = UnoCard(UnoColor.RED, UnoType.DRAW_TWO)
        val event = UnoEvent.Played(4, card, chosenColor = null, cardIndex = 6)
        val decoded = UnoEvent.fromJson(event.toJson()) as UnoEvent.Played
        assertEquals(6, decoded.cardIndex)
        assertEquals(card, decoded.card)
    }

    @Test
    fun pacedFlightOverrideAndBatchAwareWaveDuration() {
        var id = 0L
        val quickDraws = flightsFromEvents(listOf(UnoEvent.Drew(seat = 2, count = 3))) { ++id }
        assertEquals(3, quickDraws.size)
        assertEquals(CardFlightTiming.DRAW_CHAIN_MS, CardFlightTiming.durationMs(quickDraws[0]))
        // 同一批 3 张罚抽不是掉队：即使队列里还有 2 张同批飞牌也不加速。
        assertEquals(
            CardFlightTiming.DRAW_CHAIN_MS,
            guestWaveDurationMs(listOf(quickDraws[0]), queuedFlightsAfterWave = 2, behind = false),
        )
        // 真正排进了下一份快照的飞牌才按 backlog 压缩；动画本身也拿同一个时长，
        // 不会出现 delay 已结束但卡片才飞到一半被清掉。
        assertEquals(72L, guestWaveDurationMs(listOf(quickDraws[0]), queuedFlightsAfterWave = 5, behind = true))
        val paced = quickDraws[0].copy(durationMs = 72L)
        assertEquals(72L, CardFlightTiming.durationMs(paced))
        assertEquals(CardFlightTiming.DRAW_CHAIN_MS, CardFlightTiming.durationMs(quickDraws[0]))
    }

    @Test
    fun deckCountDropsPerCardAndJumpsAfterReshuffle() {
        // 普通摸牌：每张 -1。
        assertEquals(4, nextDeckCount(5, 80, 12))
        assertEquals(0, nextDeckCount(1, 80, 12))
        // 已经显示 0 却还能摸出牌：说明洗过牌，跳到新牌堆数再继续减。
        assertEquals(92, nextDeckCount(0, 80, 12))
        assertEquals(80, nextDeckCount(0, 80, 0))
    }

    @Test
    fun hidePendingDrawsKeepsOrderWithDuplicates() {
        val red5 = UnoCard(UnoColor.RED, UnoType.NUMBER, 5)
        val blue5 = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        val green7 = UnoCard(UnoColor.GREEN, UnoType.NUMBER, 7)
        // 手里已有 [红5, 蓝5]，又摸到红5：最终手牌 [红5, 蓝5, 红5]，
        // 动画期间藏起新摸的那张必须从尾部移除，显示顺序仍是 [红5, 蓝5]。
        val hand = listOf(red5, blue5, red5)
        assertEquals(listOf(red5, blue5), hidePendingDraws(hand, listOf(red5)))
        // 连续摸多张按逆序从尾部移除同值牌，恢复出摸牌前的旧手牌。
        assertEquals(
            listOf(red5, blue5),
            hidePendingDraws(listOf(red5, blue5, blue5, red5), listOf(blue5, red5)),
        )
        // 落地后逐张恢复，最终与引擎顺序一致。
        assertEquals(listOf(red5, blue5, red5), hidePendingDraws(hand, emptyList()))
        // 界面上藏着引擎里已经不存在的牌（例如刚摸到就被打出）时忽略，不影响其他牌。
        assertEquals(listOf(blue5), hidePendingDraws(listOf(blue5), listOf(green7)))
    }
}
