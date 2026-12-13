package com.hfq.uno.ui

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoEvent

enum class FlightKind { PLAY, DRAW, SWAP }

/**
 * 一张牌从某个座位飞向桌子中央（出牌），从牌堆飞向某个座位（摸牌/罚抽），
 * 或整手牌从某个座位飞向另一个座位（0 传牌 / 7 换牌）。
 * UI 只同时展示一个 flight；ViewModel 按顺序排队并等待动画时长。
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
    /** 换牌时原样展示的手牌；null 表示这张是牌背。空列表表示按 count 生成牌背。 */
    val cards: List<UnoCard?> = emptyList(),
    /** 连续摸多张 / 多人传牌时每张用更短的飞行时间。 */
    val quick: Boolean = false,
)

object CardFlightTiming {
    const val PLAY_MS = 620L
    const val DRAW_MS = 520L
    const val DRAW_CHAIN_MS = 240L
    const val SWAP_MS = 360L
    const val SWAP_CHAIN_MS = 200L

    fun durationMs(flight: CardFlightUi): Long = when (flight.kind) {
        FlightKind.PLAY -> PLAY_MS
        FlightKind.DRAW -> if (flight.quick) DRAW_CHAIN_MS else DRAW_MS
        FlightKind.SWAP -> if (flight.quick) SWAP_CHAIN_MS else SWAP_MS
    }
}

/**
 * 从新产生的引擎事件推导飞行动画。出牌飞向中央，摸牌/罚抽从牌堆飞向目标座位，
 * 0/7 则是整手牌从一个座位飞向另一个座位。
 * 一次摸多张时拆成多个 flight，排队后就会一张张飞过去。
 *
 * [handBefore] / [handAfter] 只用于把“自己”的手牌原样画出来；其他人的手牌仍是牌背，
 * 不会把隐藏信息带进 UI 层。
 */
fun flightsFromEvents(
    events: List<UnoEvent>,
    mySeat: Int = -1,
    handBefore: List<UnoCard> = emptyList(),
    handAfter: List<UnoCard> = emptyList(),
    nextId: () -> Long,
): List<CardFlightUi> = buildList {
    // 0 传牌和出牌在同一个事件批次里：先把刚打出的牌从旧手牌里移除，再飞剩下的整手牌。
    val outgoing = handBefore.toMutableList()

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

    fun addSwaps(moves: List<UnoEvent.HandMove>, quick: Boolean) {
        moves.filter { it.count > 0 }.forEach { move ->
            val known = when {
                move.source == mySeat && outgoing.size == move.count -> outgoing.toList()
                move.target == mySeat && handAfter.size == move.count -> handAfter.toList()
                else -> emptyList()
            }
            add(
                CardFlightUi(
                    id = nextId(),
                    kind = FlightKind.SWAP,
                    seat = move.source,
                    count = move.count,
                    toSeat = move.target,
                    cards = known.ifEmpty { List(move.count) { null } },
                    quick = quick,
                ),
            )
        }
    }

    events.forEach { event ->
        when (event) {
            is UnoEvent.Played -> {
                if (event.seat == mySeat) outgoing.removePlayed(event)
                add(
                    CardFlightUi(
                        id = nextId(),
                        kind = FlightKind.PLAY,
                        seat = event.seat,
                        card = event.card,
                        cardIndex = event.cardIndex,
                    ),
                )
            }

            is UnoEvent.Drew -> addDraws(event.seat, event.count)

            is UnoEvent.UnoCaught -> addDraws(event.target, event.penalty)

            is UnoEvent.RouletteResult -> addDraws(event.seat, event.count)

            is UnoEvent.HandsPassed -> addSwaps(event.moves, quick = event.moves.size > 2)

            is UnoEvent.HandsSwapped -> addSwaps(event.moves, quick = false)

            else -> Unit
        }
    }
}

private fun MutableList<UnoCard>.removePlayed(event: UnoEvent.Played) {
    val index = event.cardIndex
    if (index in indices && this[index] == event.card) {
        removeAt(index)
        return
    }
    val fallback = indexOf(event.card)
    if (fallback >= 0) removeAt(fallback)
}
