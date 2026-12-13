package com.hfq.uno

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.CardFlightTiming
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.flightsFromEvents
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
        assertTrue(flights[0].quick)
        assertEquals(CardFlightTiming.SWAP_CHAIN_MS, CardFlightTiming.durationMs(flights[0]))
        assertEquals(1, flights[3].seat)
        assertEquals(2, flights[3].toSeat)
        assertEquals(2, flights[3].count)
        assertEquals(CardFlightTiming.SWAP_MS, CardFlightTiming.durationMs(flights[3]))
    }

    @Test
    fun swapFlightsCarryMyRealHandButHideOtherSeats() {
        var id = 0L
        fun number(value: Int) = UnoCard(UnoColor.RED, UnoType.NUMBER, value)
        val myHand = listOf(number(1), number(2), number(3))
        val incoming = listOf(number(4), number(5))
        val flights = flightsFromEvents(
            events = listOf(
                UnoEvent.HandsPassed(
                    seat = 0,
                    moves = listOf(
                        UnoEvent.HandMove(source = 0, target = 1, count = 3),
                        UnoEvent.HandMove(source = 1, target = 0, count = 2),
                        UnoEvent.HandMove(source = 2, target = 1, count = 4),
                    ),
                ),
            ),
            mySeat = 0,
            handBefore = myHand,
            handAfter = incoming,
            nextId = { ++id },
        )

        assertEquals(myHand, flights[0].cards)
        assertEquals(incoming, flights[1].cards)
        // 别人的手牌只有张数，不能把正面信息带进 UI。
        assertEquals(List(4) { null }, flights[2].cards)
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
}
