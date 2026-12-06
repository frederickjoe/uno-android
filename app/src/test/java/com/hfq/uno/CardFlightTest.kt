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
        assertEquals(3, flights.size)
        assertEquals(FlightKind.PLAY, flights[0].kind)
        assertEquals(3, flights[0].seat)
        assertEquals(card, flights[0].card)
        assertEquals(2, flights[0].cardIndex)
        assertEquals(FlightKind.DRAW, flights[1].kind)
        assertEquals(1, flights[1].seat)
        assertEquals(2, flights[1].count)
        assertEquals(FlightKind.DRAW, flights[2].kind)
        assertEquals(1, flights[2].seat)
        assertTrue(CardFlightTiming.durationMs(flights[0]) > 0)
        assertTrue(CardFlightTiming.durationMs(flights[2]) >= CardFlightTiming.DRAW_MS)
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
