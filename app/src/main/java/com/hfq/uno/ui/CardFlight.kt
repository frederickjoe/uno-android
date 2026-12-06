package com.hfq.uno.ui

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoEvent

enum class FlightKind { PLAY, DRAW }

/**
 * 一张牌从某个座位飞向桌子中央（出牌），或从牌堆飞向某个座位（摸牌/罚抽）。
 * UI 只同时展示一个 flight；ViewModel 按顺序排队并等待动画时长。
 */
data class CardFlightUi(
    val id: Long,
    val kind: FlightKind,
    val seat: Int,
    val card: UnoCard? = null,
    val count: Int = 1,
    val cardIndex: Int = -1,
)

object CardFlightTiming {
    const val PLAY_MS = 620L
    const val DRAW_MS = 520L

    fun durationMs(flight: CardFlightUi): Long = when (flight.kind) {
        FlightKind.PLAY -> PLAY_MS
        FlightKind.DRAW -> DRAW_MS + (flight.count.coerceAtLeast(1) - 1).coerceAtMost(5) * 45L
    }
}

/**
 * 从新产生的引擎事件推导飞行动画。出牌飞向中央，摸牌/罚抽从牌堆飞向目标座位。
 */
fun flightsFromEvents(events: List<UnoEvent>, nextId: () -> Long): List<CardFlightUi> = buildList {
    events.forEach { event ->
        when (event) {
            is UnoEvent.Played -> add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.PLAY,
                    seat = event.seat,
                    card = event.card,
                    cardIndex = event.cardIndex,
                ),
            )

            is UnoEvent.Drew -> add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.DRAW,
                    seat = event.seat,
                    count = event.count.coerceAtLeast(1),
                ),
            )

            is UnoEvent.UnoCaught -> add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.DRAW,
                    seat = event.target,
                    count = event.penalty.coerceAtLeast(1),
                ),
            )

            else -> Unit
        }
    }
}
