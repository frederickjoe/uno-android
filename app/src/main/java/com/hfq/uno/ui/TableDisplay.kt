package com.hfq.uno.ui

import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent

/** No Mercy 手牌达到这个数量即淘汰。 */
private const val NO_MERCY_ELIMINATION_COUNT = 25

/**
 * 房主（单机）和客人共用的牌桌显示合成：
 *
 * - [base] 永远是最新一份快照（引擎权威最终态）；
 * - 引擎动作产生的事件按 `eventTotal` 增量重放出飞牌队列；
 * - [ui] 是「base + 动画进度投影」的结果：摸牌逐张落地、换牌起飞前/飞行中/落地、
 *   自己摸到的牌逐张露出、回洗跳变、终局面板等动画播完再出现。
 *
 * 这样 host 不再在最终状态上二次做 `applyVisual*` 增量修改，guest 也不再用另一套
 * 规则模拟同样的过程。
 */
class TableDisplay(var mySeat: Int = 0) {
    var base: GameUi = GameUi()
        private set
    var ui: GameUi = GameUi()
        private set

    private val queue = ArrayDeque<CardFlightUi>()
    private val pendingLands = mutableMapOf<Int, Int>()
    private val pendingMyDraws = mutableListOf<UnoCard>()
    // 尚未落地的换牌（含正在飞的那一波）：用于显示换牌前张数/手牌并处理源座位清空。
    private val pendingSwaps = mutableListOf<CardFlightUi>()
    private var heldMyHand: List<UnoCard>? = null
    // 动作起飞后快照里的 currentSeat 已经切到下一位；动画播完前高亮仍留在出牌者身上。
    private var heldTurnSeat: Int? = null
    // 牌堆下方的状态文字和最新日志：动画播放期间保持上一帧快照，播完才切到最新状态。
    private var heldTableText: TableTextUi? = null
    // 其他界面状态也整段动画播完再提交：淘汰状态、获胜数、方向、当前颜色（轮盘选色例外，立即生效）。
    private var heldOutSeats: Set<Int>? = null
    private var heldRoundWins: Map<Int, Int>? = null
    private var heldDirection: Int? = null
    private var heldCurrentColor: UnoColor? = null
    // 桌面顶牌按 PLAY 波次逐张落地投影：后续快照已经带着更后面的顶牌，
    // 飞行中也不能让桌面提前跳到未来那张，否则会出现顶牌跳变。
    private var heldTopCard: UnoCard? = null
    private var hasHeldTop = false
    // 弃同色：功能牌飞出期间，被同色弃掉的牌暂时还留在手牌/张数里，播完再一起消失。
    private var heldDiscardAllSeat: Int? = null
    private var heldDiscardAllCount: Int = 0
    // 摸牌动画期间的临时显示：牌堆数字随着起飞逐张减少，迷你手牌等落地才逐个增加。
    private var visualDeckCount: Int? = null
    private var currentFlights: List<CardFlightUi> = emptyList()
    private var seenRound = -1
    private var seenEventTotal = 0
    private var flightIdSeq = 0L
    private var flightBatchSeq = 0L

    fun isSameRound(round: Int): Boolean = round == seenRound

    fun hasQueuedFlights(): Boolean = queue.isNotEmpty()

    fun queuedFlightCount(): Int = queue.size

    /** 队列里是否还有别的快照批次的飞牌；同一批多张摸牌/0 换牌不是掉队。 */
    fun hasQueuedBatchOtherThan(batchId: Long): Boolean = queue.any { it.batchId != batchId }

    /** 清空全部动画与快照进度；新开一局/离开牌桌时调用。 */
    fun reset(initial: GameUi = GameUi(), seat: Int = mySeat) {
        mySeat = seat
        queue.clear()
        pendingLands.clear()
        pendingMyDraws.clear()
        pendingSwaps.clear()
        heldMyHand = null
        heldTurnSeat = null
        heldTableText = null
        heldOutSeats = null
        heldRoundWins = null
        heldDirection = null
        heldCurrentColor = null
        heldTopCard = null
        hasHeldTop = false
        heldDiscardAllSeat = null
        heldDiscardAllCount = 0
        visualDeckCount = null
        currentFlights = emptyList()
        seenRound = -1
        seenEventTotal = 0
        base = initial
        ui = initial
    }

    /** 摄取一份新快照：更新权威基线、把增量事件转成飞牌入队，但不立即渲染。 */
    fun ingest(parsed: GameUi): SnapshotDelta {
        val firstSnapshot = seenRound < 0
        val sameRound = parsed.roundNumber == seenRound
        val total = maxOf(parsed.eventTotal, parsed.rawEvents.size)
        val newCount = if (sameRound) (total - seenEventTotal).coerceAtLeast(0) else total
        val newEvents = parsed.rawEvents.takeLast(newCount.coerceAtMost(parsed.rawEvents.size))
        if (!sameRound) {
            // 新一局不重播上一局没播完的动画，避免牌数和牌堆显示错位。
            queue.clear()
            pendingLands.clear()
            pendingMyDraws.clear()
            pendingSwaps.clear()
            heldMyHand = null
            heldTurnSeat = null
            heldTableText = null
            heldOutSeats = null
            heldRoundWins = null
            heldDirection = null
            heldCurrentColor = null
            heldTopCard = null
            hasHeldTop = false
            heldDiscardAllSeat = null
            heldDiscardAllCount = 0
            visualDeckCount = null
            currentFlights = emptyList()
        }
        val previousDeck = ui.drawPileCount
        val previousBaseHand = base.myHand
        val previousDisplayedHand = ui.myHand
        val rawFlights = flightsFromEvents(newEvents) { ++flightIdSeq }
        val flights = if (rawFlights.isEmpty()) {
            rawFlights
        } else {
            val batchId = ++flightBatchSeq
            rawFlights.map { it.copy(batchId = batchId) }
        }
        val immediateRouletteColor = newEvents.any { it is UnoEvent.RouletteResult }
        val discardAllEvent = newEvents.filterIsInstance<UnoEvent.DiscardedAll>().lastOrNull()
        if (sameRound && flights.isNotEmpty() && heldTurnSeat == null) {
            heldTurnSeat = ui.currentSeat
            heldOutSeats = ui.players.filter { it.out }.map { it.seat }.toSet()
            heldRoundWins = ui.players.associate { it.seat to it.roundWins }
            heldDirection = ui.direction
            heldTopCard = ui.topCard
            hasHeldTop = true
            // 颜色轮盘选色是例外：颜色在抽牌动画开始前立即切过去。
            heldCurrentColor = if (immediateRouletteColor) null else ui.currentColor
            if (discardAllEvent != null && discardAllEvent.count > 0) {
                heldDiscardAllSeat = discardAllEvent.seat
                heldDiscardAllCount = discardAllEvent.count
            }
        } else if (immediateRouletteColor && heldTurnSeat != null) {
            heldCurrentColor = parsed.currentColor
        }
        val drawFlights = flights.filter { it.kind == FlightKind.DRAW }
        if (drawFlights.isNotEmpty() && visualDeckCount == null) {
            // 快照给的是摸完后的牌堆数，这里先回到起飞前的数字，再逐张往下减。
            visualDeckCount = if (sameRound) {
                previousDeck
            } else {
                parsed.drawPileCount + drawFlights.size
            }
        }
        drawFlights.forEach { flight ->
            pendingLands[flight.seat] = (pendingLands[flight.seat] ?: 0) + 1
        }

        val swapFlights = flights.filter { it.kind == FlightKind.SWAP }
        pendingSwaps.addAll(swapFlights)
        val myPlayer = parsed.players.firstOrNull { it.seat == mySeat }
        val mySwapAdded = swapFlights.any { it.seat == mySeat || it.toSeat == mySeat }
        val myDiscardAll = discardAllEvent?.seat == mySeat && (discardAllEvent.count > 0)
        if (sameRound && (mySwapAdded || myDiscardAll) && heldMyHand == null && myPlayer?.out != true) {
            // 换牌落地前保留自己的旧手牌，避免 0 牌还在飞时手牌已经换完。
            // 同一份快照里打出的牌（例如触发 0 传牌的那张 0）已经在起飞瞬间移出手牌。
            val held = previousDisplayedHand.toMutableList()
            newEvents.forEach { event ->
                if (event is UnoEvent.Played && event.seat == mySeat) {
                    val index = event.cardIndex
                    if (index in held.indices && held[index] == event.card) {
                        held.removeAt(index)
                    } else if (index < 0) {
                        val at = held.lastIndexOf(event.card)
                        if (at >= 0) held.removeAt(at)
                    }
                }
            }
            heldMyHand = held
        }

        // No Mercy 摸到 25 张被淘汰时，快照里的 hand 已经清空（扣进了 setAsidePile），
        // 本人视角的 outHand 带着被扣下的整手牌；摸牌动画期间用它当大手牌基线，
        // 否则大手牌会一直停在摸牌前，等动画播完又突然清空。
        val ownDrawPending = drawFlights.any { it.seat == mySeat } ||
            pendingMyDraws.isNotEmpty() ||
            currentFlights.any { it.kind == FlightKind.DRAW && it.seat == mySeat } ||
            queue.any { it.kind == FlightKind.DRAW && it.seat == mySeat }
        val animationHand = displayAnimationHand(parsed, mySeat, ownDrawPending)
        val newMyDrawCount = drawFlights.count { it.seat == mySeat }
        if (sameRound && newMyDrawCount > 0) {
            if (mySwapAdded) {
                // 同一份快照既有自己的换牌又有自己的摸牌：换来的手牌和旧手牌没有
                // 公共前缀，直接取最终手牌尾部新增的张数，别把换来的整手牌误藏。
                pendingMyDraws += animationHand.takeLast(newMyDrawCount)
            } else {
                hideNewDraws(previousBaseHand, pendingMyDraws, animationHand)
            }
        }

        seenRound = parsed.roundNumber
        seenEventTotal = total
        base = parsed.copy(myHand = animationHand)
        queue.addAll(flights)
        return SnapshotDelta(
            sameRound = sameRound,
            firstSnapshot = firstSnapshot,
            newEvents = newEvents,
            flights = flights,
        )
    }

    /** 在 ingest 之后补上 VM 持有的日志/特效/toast 等装饰字段。 */
    fun updateBase(transform: (GameUi) -> GameUi) {
        base = transform(base)
    }

    fun render(animating: Boolean, toast: String? = base.toast) {
        val animatingNow = animating || currentFlights.isNotEmpty() || queue.isNotEmpty()
        if (animatingNow && heldTableText == null) {
            heldTableText = ui.tableText
        } else if (!animatingNow) {
            heldTableText = null
        }
        val text = heldTableText ?: TableTextUi.from(base)
        ui = renderTableDisplay(
            base = base,
            pendingLands = pendingLands,
            pendingMyDraws = pendingMyDraws,
            pendingSwaps = pendingSwaps,
            heldMyHand = heldMyHand,
            heldTurnSeat = heldTurnSeat,
            heldOutSeats = heldOutSeats,
            heldRoundWins = heldRoundWins,
            heldDirection = heldDirection,
            heldCurrentColor = heldCurrentColor,
            topCardOverride = if (hasHeldTop) heldTopCard else base.topCard,
            heldDiscardAllSeat = heldDiscardAllSeat,
            heldDiscardAllCount = heldDiscardAllCount,
            visualDeckCount = visualDeckCount,
            currentFlights = currentFlights,
            queueEmpty = queue.isEmpty(),
            animating = animating,
            toast = toast,
            tableText = text,
        )
    }

    /** 取出下一波动画：连续的换牌合成一波同时飞；出牌/摸牌各自一波。 */
    fun nextWave(): List<CardFlightUi> {
        if (queue.isEmpty()) return emptyList()
        val wave = mutableListOf(queue.removeFirst())
        if (wave[0].kind == FlightKind.SWAP) {
            while (queue.isNotEmpty() && queue.first().kind == FlightKind.SWAP) {
                wave += queue.removeFirst()
            }
        }
        return wave
    }

    /** 一波牌起飞时的显示状态：牌堆先减 1；显示到 0 还有牌飞说明中途回洗。 */
    fun onWaveStart(wave: List<CardFlightUi>) {
        currentFlights = wave
        if (wave.any { it.kind == FlightKind.DRAW }) {
            val drawsAfter = queue.count { it.kind == FlightKind.DRAW }
            visualDeckCount = nextDeckCount(
                current = visualDeckCount ?: base.drawPileCount,
                finalDeck = base.drawPileCount,
                drawsAfter = drawsAfter,
            )
        }
    }

    /** 一波落地：迷你手牌/大手牌逐张补齐，换牌落地切到最终手牌。 */
    fun landWave(wave: List<CardFlightUi>) {
        val ids = wave.map { it.id }.toSet()
        pendingSwaps.removeAll { it.id in ids }
        if (wave.any { it.kind == FlightKind.SWAP && (it.seat == mySeat || it.toSeat == mySeat) }) {
            heldMyHand = null
        }
        wave.forEach { flight ->
            if (flight.kind == FlightKind.PLAY) {
                flight.card?.let {
                    heldTopCard = it
                    hasHeldTop = true
                }
            }
            if (flight.kind == FlightKind.DRAW) {
                val left = (pendingLands[flight.seat] ?: 0) - 1
                if (left > 0) pendingLands[flight.seat] = left else pendingLands.remove(flight.seat)
                if (flight.seat == mySeat && pendingMyDraws.isNotEmpty()) {
                    pendingMyDraws.removeAt(0)
                }
            }
        }
        currentFlights = emptyList()
    }

    /** 队列全部播完后的收尾：清掉投影临时态，淘汰玩家的大手牌收走。 */
    fun finishPlayback() {
        currentFlights = emptyList()
        pendingLands.clear()
        pendingMyDraws.clear()
        pendingSwaps.clear()
        heldMyHand = null
        heldTurnSeat = null
        heldTableText = null
        heldOutSeats = null
        heldRoundWins = null
        heldDirection = null
        heldCurrentColor = null
        heldTopCard = null
        hasHeldTop = false
        heldDiscardAllSeat = null
        heldDiscardAllCount = 0
        visualDeckCount = null
        if (base.players.firstOrNull { it.seat == mySeat }?.out == true) {
            base = base.copy(myHand = emptyList())
        }
    }
}

data class SnapshotDelta(
    val sameRound: Boolean,
    val firstSnapshot: Boolean,
    val newEvents: List<UnoEvent>,
    val flights: List<CardFlightUi>,
)

/**
 * 摸牌动画期间自己被淘汰（No Mercy 25 张）时，快照里的 hand 已清空、
 * 只有本人视角带 outHand：大手牌以 outHand 为基线逐张补，否则用快照手牌。
 */
fun displayAnimationHand(parsed: GameUi, mySeat: Int, ownDrawPending: Boolean): List<UnoCard> {
    val ownOut = parsed.players.firstOrNull { it.seat == mySeat }?.out == true
    return if (ownOut && ownDrawPending && parsed.outHand.isNotEmpty()) parsed.outHand else parsed.myHand
}

/** 只藏起自己这次新摸到的牌；已经显示的和已经在等待队列里的都不重复藏。 */
fun hideNewDraws(
    previousBaseHand: List<UnoCard>,
    hidden: MutableList<UnoCard>,
    animationHand: List<UnoCard>,
) {
    val known = previousBaseHand.toMutableList()
    animationHand.forEach { card ->
        val at = known.indexOf(card)
        if (at >= 0) known.removeAt(at) else hidden += card
    }
}

/**
 * 从最终手牌里藏起还没落地的摸牌。引擎把摸到的牌追加在手牌末尾，
 * 所以从末尾往前移除同值牌，重复牌也不会把旧牌顺序打乱。
 */
fun hidePendingDraws(hand: List<UnoCard>, hidden: List<UnoCard>): List<UnoCard> {
    if (hidden.isEmpty()) return hand
    val result = hand.toMutableList()
    for (i in hidden.indices.reversed()) {
        val at = result.lastIndexOf(hidden[i])
        if (at >= 0) result.removeAt(at)
    }
    return result
}

/**
 * 被积压的飞牌越多，每波播得越快，保证客人端的动画总能追上牌桌节奏。
 * 否则队列只增不减（牌桌动作节奏略快于动画时长）：座位张数被 pendingLands
 * 扣成 0、animating 永远为 true、轮到客人时积压还没播完，超时代打又产生
 * 新飞牌，客人端就永远卡住。返回播放时长倍率（越小越快）。
 */
fun guestFlightPace(backlog: Int): Float = when {
    backlog <= 2 -> 1f
    backlog <= 5 -> 0.55f
    backlog <= 9 -> 0.3f
    else -> 0.14f
}

/**
 * 客人端一波飞牌的播放/动画时长：只有队列里已经排进下一份快照（真正掉队）时
 * 才按积压加速；同一份快照里的多张摸牌/0 换牌必须保持房主同速。
 */
fun guestWaveDurationMs(
    wave: List<CardFlightUi>,
    queuedFlightsAfterWave: Int,
    behind: Boolean,
): Long {
    if (wave.isEmpty()) return 0L
    val pace = if (behind) guestFlightPace(queuedFlightsAfterWave + wave.size) else 1f
    val base = wave.maxOf { CardFlightTiming.baseDurationMs(it) }
    return (base * pace).toLong().coerceAtLeast(60L)
}

/**
 * 牌桌渲染投影：在最新快照 base 上叠加动画进度。
 * 中央 UNO 按钮读的 myUnoRequired 来自快照原始状态，这里绝不能用调整后的
 * cardCount 反推按钮显隐——被抢喊/罚抽后显示张数经过 1 时按钮会闪现甚至卡住。
 */
fun renderTableDisplay(
    base: GameUi,
    pendingLands: Map<Int, Int>,
    pendingMyDraws: List<UnoCard>,
    pendingSwaps: List<CardFlightUi>,
    heldMyHand: List<UnoCard>?,
    heldTurnSeat: Int?,
    heldOutSeats: Set<Int>?,
    heldRoundWins: Map<Int, Int>?,
    heldDirection: Int?,
    heldCurrentColor: UnoColor?,
    topCardOverride: UnoCard?,
    heldDiscardAllSeat: Int?,
    heldDiscardAllCount: Int,
    visualDeckCount: Int?,
    currentFlights: List<CardFlightUi>,
    queueEmpty: Boolean,
    animating: Boolean,
    toast: String?,
    tableText: TableTextUi,
): GameUi {
    // 正在飞的换牌：源座位迷你手牌清空（空槽由 CardCountStack 保留高度）。
    val swapHiddenSeats = currentFlights
        .filter { it.kind == FlightKind.SWAP }
        .map { it.seat }
        .toSet()
    // 还没落地的换牌：起飞前先显示这次要传出的旧张数；落地后移除，
    // 露出的才是快照里的最终张数。
    val pendingSwapCounts = LinkedHashMap<Int, Int>()
    pendingSwaps.forEach { flight ->
        if (flight.kind == FlightKind.SWAP && flight.seat !in pendingSwapCounts) {
            pendingSwapCounts[flight.seat] = flight.count
        }
    }
    // 离场动作动画完成前，高亮框仍留在刚刚行动 / 正在行动的那个座位；
    // 快照里的 currentSeat 已经切到下一位，不能提前把高亮框挪走。
    val turnSeat = heldTurnSeat ?: base.currentSeat
    val players = base.players.map { p ->
        val baseOut = p.out
        // 本次动画期间刚达到 25 张被淘汰的玩家：印章先不出现，张数随着摸牌落地
        // 从旧张数逐张涨到 25；整段动画播完由 finishPlayback 清除投影后再盖印章。
        val hiddenNewOut = baseOut && heldOutSeats != null && p.seat !in heldOutSeats
        val pending = pendingLands[p.seat] ?: 0
        val count = when {
            hiddenNewOut -> {
                val limit = if (p.seat == base.mySeat && base.outHand.isNotEmpty()) {
                    base.outHand.size
                } else {
                    NO_MERCY_ELIMINATION_COUNT
                }
                (limit - pending).coerceAtLeast(0)
            }
            p.seat in swapHiddenSeats -> 0
            p.seat in pendingSwapCounts -> pendingSwapCounts.getValue(p.seat)
            pending > 0 -> (p.cardCount - pending).coerceAtLeast(0)
            else -> p.cardCount
        }
        val out = heldOutSeats?.contains(p.seat) ?: baseOut
        val isTurn = p.seat == turnSeat
        val roundWins = heldRoundWins?.get(p.seat) ?: p.roundWins
        val displayCount = if (p.seat == heldDiscardAllSeat && heldDiscardAllCount > 0 && !hiddenNewOut) {
            count + heldDiscardAllCount
        } else {
            count
        }
        if (displayCount != p.cardCount || out != p.out || isTurn != p.isTurn || roundWins != p.roundWins) {
            p.copy(
                cardCount = displayCount,
                out = out,
                isTurn = isTurn,
                roundWins = roundWins,
            )
        } else {
            p
        }
    }
    val hand = when {
        heldMyHand != null -> heldMyHand
        pendingMyDraws.isNotEmpty() -> hidePendingDraws(base.myHand, pendingMyDraws)
        else -> base.myHand
    }
    val animationActive = animating || !queueEmpty || currentFlights.isNotEmpty()
    return base.copy(
        myHand = hand,
        players = players,
        playableIndices = if (animationActive) emptySet() else base.playableIndices,
        currentColor = heldCurrentColor ?: base.currentColor,
        direction = heldDirection ?: base.direction,
        topCard = topCardOverride,
        drawPileCount = visualDeckCount ?: base.drawPileCount,
        // 回合结束时（最后一人被淘汰/有人打空手牌）快照里的 roundOver 立即为真，
        // 但动作动画还没收尾（heldTurnSeat 还在）：面板等整段动画播完再出现。
        roundOver = base.roundOver && queueEmpty && currentFlights.isEmpty() && heldTurnSeat == null,
        toast = toast,
        animating = animating,
        flights = currentFlights,
        tableText = tableText,
    )
}
