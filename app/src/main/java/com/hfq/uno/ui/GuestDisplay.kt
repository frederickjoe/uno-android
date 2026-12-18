package com.hfq.uno.ui

import com.hfq.uno.engine.UnoCard

/**
 * 客人端显示合成的纯函数：GuestViewModel 和联机模拟测试（GuestMultiplayerSimTest）
 * 共用同一份规则，保证单测覆盖的就是线上逻辑。
 */

/**
 * 摸牌动画期间自己被淘汰（No Mercy 25 张）时，快照里的 hand 已清空、
 * 只有本人视角带 outHand：大手牌以 outHand 为基线逐张补，否则用快照手牌。
 */
fun guestAnimationHand(parsed: GameUi, mySeat: Int, ownDrawPending: Boolean): List<UnoCard> {
    val ownOut = parsed.players.firstOrNull { it.seat == mySeat }?.out == true
    return if (ownOut && ownDrawPending && parsed.outHand.isNotEmpty()) parsed.outHand else parsed.myHand
}

/** 只藏起自己这次新摸到的牌；已经显示的和已经在等待队列里的都不重复藏。 */
fun hideNewGuestDraws(previousHand: List<UnoCard>, hidden: MutableList<UnoCard>, animationHand: List<UnoCard>) {
    val known = (previousHand + hidden).toMutableList()
    animationHand.forEach { card ->
        val at = known.indexOf(card)
        if (at >= 0) known.removeAt(at) else hidden += card
    }
}

/**
 * 客人端 render：在快照解析结果 base 上叠加摸牌/换牌动画的临时显示状态。
 * 中央 UNO 按钮读的 myUnoRequired 来自快照原始状态，这里绝不能用调整后的
 * cardCount 反推按钮显隐——被抢喊/罚抽后显示张数经过 1 时按钮会闪现甚至卡住。
 */
fun renderGuestDisplay(
    base: GameUi,
    pendingLands: Map<Int, Int>,
    swapHiddenSeats: Set<Int>,
    pendingMyDraws: List<UnoCard>,
    visualDeckCount: Int?,
    currentFlights: List<CardFlightUi>,
    queueEmpty: Boolean,
    animating: Boolean,
    toast: String?,
): GameUi {
    var players = base.players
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
    var hand = base.myHand
    if (pendingMyDraws.isNotEmpty()) {
        val remove = pendingMyDraws.toMutableList()
        val kept = ArrayList<UnoCard>(base.myHand.size)
        base.myHand.forEach { card ->
            val at = remove.indexOf(card)
            if (at >= 0) remove.removeAt(at) else kept += card
        }
        hand = kept
    }
    return base.copy(
        myHand = hand,
        players = players,
        drawPileCount = visualDeckCount ?: base.drawPileCount,
        // 回合结束时（最后一人被淘汰/有人打空手牌）快照里的 roundOver 立即为真，
        // 但摸牌/出牌动画还在排队：面板等动画播完再出现，否则全屏结算会盖住收尾动画。
        roundOver = base.roundOver && queueEmpty && currentFlights.isEmpty(),
        toast = toast,
        animating = animating,
        flights = currentFlights,
    )
}
