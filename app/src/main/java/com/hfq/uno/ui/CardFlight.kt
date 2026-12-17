package com.hfq.uno.ui

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoEvent

enum class FlightKind { PLAY, DRAW, SWAP }

/**
 * 一张牌从某个座位飞向桌子中央（出牌），从牌堆飞向某个座位（摸牌/罚抽），
 * 或整手牌从某个座位飞向另一个座位（0 传牌 / 7 换牌）。
 * UI 可以同时展示多个 flight（0 传牌时所有玩家一起飞）；ViewModel 按波次播放。
 */
data class CardFlightUi(
    val id: Long,
    val kind: FlightKind,
    val seat: Int,
    val card: UnoCard? = null,
    val count: Int = 1,
    val cardIndex: Int = -1,
    /** 换牌动画的目标座位；其他类型为 -1。 */
    val toSeat: Int = -1,
    /** 连续摸多张时每张用更短的飞行时间。 */
    val quick: Boolean = false,
)

/**
 * 摸牌过程中牌堆显示值的下一步。
 * - 牌堆还有牌：直接 -1；
 * - 显示已经是 0、但这次仍然摸出了牌：说明中途发生了洗牌，
 *   直接跳到洗牌后的新牌堆数（最终牌堆数 + 后面还要摸的张数）。
 */
fun nextDeckCount(current: Int, finalDeck: Int, drawsAfter: Int): Int =
    if (current > 0) {
        (current - 1).coerceAtLeast(0)
    } else {
        (finalDeck + drawsAfter).coerceAtLeast(0)
    }

/**
 * 引擎手牌顺序里还没显示到界面上的牌（保持引擎顺序，也就是摸牌顺序）。
 * 已显示的牌按显示顺序逐张消耗引擎手牌里的同值牌，剩下的就是待补的新牌。
 * 不能用「第一张数量缺口」的扫法：手里有重复牌时会拿旧牌顶数，
 * 导致动画期间逐张补牌的顺序和动画结束后引擎手牌的最终顺序对不上。
 */
fun pendingDrawCards(engineHand: List<UnoCard>, displayed: List<UnoCard>): List<UnoCard> {
    val remaining = engineHand.toMutableList()
    displayed.forEach { shown ->
        val at = remaining.indexOf(shown)
        if (at >= 0) remaining.removeAt(at)
    }
    return remaining
}

object CardFlightTiming {
    const val PLAY_MS = 620L
    const val DRAW_MS = 520L
    const val DRAW_CHAIN_MS = 240L
    const val SWAP_MS = 860L

    fun durationMs(flight: CardFlightUi): Long = when (flight.kind) {
        FlightKind.PLAY -> PLAY_MS
        FlightKind.DRAW -> if (flight.quick) DRAW_CHAIN_MS else DRAW_MS
        FlightKind.SWAP -> SWAP_MS
    }
}

/**
 * 连续的 SWAP 合成一波同时播放（0 传牌时所有玩家一起飞）；出牌/摸牌仍然一张一张排队。
 */
fun flightWaves(flights: List<CardFlightUi>): List<List<CardFlightUi>> {
    val waves = mutableListOf<List<CardFlightUi>>()
    var index = 0
    while (index < flights.size) {
        if (flights[index].kind == FlightKind.SWAP) {
            val wave = mutableListOf<CardFlightUi>()
            while (index < flights.size && flights[index].kind == FlightKind.SWAP) {
                wave += flights[index++]
            }
            waves += wave
        } else {
            waves += listOf(flights[index++])
        }
    }
    return waves
}

/**
 * 从新产生的引擎事件推导飞行动画。出牌飞向中央，摸牌/罚抽从牌堆飞向目标座位，
 * 0/7 则是整手牌（迷你牌背）从一个座位飞向另一个座位。
 * 一次摸多张时拆成多个 flight，排队后就会一张张飞过去。
 */
fun flightsFromEvents(events: List<UnoEvent>, nextId: () -> Long): List<CardFlightUi> = buildList {
    fun addDraws(seat: Int, count: Int) {
        val total = count.coerceAtLeast(1)
        repeat(total) {
            add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.DRAW,
                    seat = seat,
                    count = 1,
                    quick = total > 1,
                ),
            )
        }
    }

    fun addSwaps(moves: List<UnoEvent.HandMove>) {
        moves.filter { it.count > 0 }.forEach { move ->
            add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.SWAP,
                    seat = move.source,
                    count = move.count,
                    toSeat = move.target,
                ),
            )
        }
    }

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

            is UnoEvent.Drew -> addDraws(event.seat, event.count)

            is UnoEvent.UnoCaught -> addDraws(event.target, event.penalty)

            is UnoEvent.RouletteResult -> addDraws(event.seat, event.count)

            is UnoEvent.HandsPassed -> addSwaps(event.moves)

            is UnoEvent.HandsSwapped -> addSwaps(event.moves)

            else -> Unit
        }
    }
}
