package com.hfq.uno

import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.FlightKind
import com.hfq.uno.ui.TableDisplay
import com.hfq.uno.ui.gameUiFromSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 房主/客人共享的显示投影单测：快照永远是最终态，动画期间张数/手牌/牌堆/换牌
 * 都由 TableDisplay 按队列进度投影，不再在最终态上二次增量修改。
 */
class TableDisplayTest {
    private fun snapshotUi(e: UnoEngine, seat: Int = 0) =
        gameUiFromSnapshot(e.snapshot(seat), seat, multiplayer = true, guest = false)

    @Test
    fun playProjectionRemovesCardOnceAndKeepsPreviousTopDuringFlight() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 1L)
        e.startRound()
        val played = UnoCard(e.currentColor, UnoType.NUMBER, 9)
        val kept = UnoCard(e.currentColor, UnoType.NUMBER, 8)
        e.players[0].hand.clear()
        e.players[0].hand += played
        e.players[0].hand += kept
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.updateBase { it.copy(log = listOf("before")) }
        display.render(false)
        assertEquals("before", display.ui.tableText.logLine)
        assertEquals(0, display.ui.tableText.currentSeat)
        assertTrue(display.ui.tableText.isMyTurn)
        val oldTop = display.ui.topCard
        assertEquals(2, display.ui.myHand.size)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)

        assertTrue(e.playCard(0, 0).ok)
        val parsed = snapshotUi(e)
        val delta = display.ingest(parsed)
        assertEquals(1, delta.flights.count { it.kind == FlightKind.PLAY })
        // B2/重复快照同一 eventTotal 不会重复造飞牌。
        assertEquals(0, display.ingest(parsed).flights.size)
        assertEquals(1, display.queuedFlightCount())
        display.updateBase { it.copy(log = listOf("before", "played")) }
        display.render(false)
        // 快照已经是最终态：出牌只移除一次，不能像旧 applyVisualPlay 那样再扣一次。
        assertEquals(listOf(kept), display.ui.myHand)
        assertEquals(1, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(oldTop, display.ui.previousTopCard)
        // 飞牌还在空中：桌面顶牌保持旧牌，落地瞬间才换成打出的牌。
        assertEquals(oldTop, display.ui.topCard)
        // 快照里 currentSeat 已经切到下一位（1），但出牌飞行完成前高亮框仍留在座位 0。
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)
        assertFalse(display.ui.players.first { it.seat == 1 }.isTurn)
        // 牌堆下方状态文字/日志也保持动画前快照，不提前切到下一回合。
        assertEquals("before", display.ui.tableText.logLine)
        assertEquals(0, display.ui.tableText.currentSeat)
        assertTrue(display.ui.tableText.isMyTurn)
        // 动画期间手牌也不发光、不可选。
        assertTrue(display.ui.playableIndices.isEmpty())

        val wave = display.nextWave()
        assertEquals(FlightKind.PLAY, wave.single().kind)
        display.onWaveStart(wave)
        display.render(true)
        assertTrue(display.ui.animating)
        assertEquals(1, display.ui.myHand.size)
        assertEquals(1, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(oldTop, display.ui.topCard)
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)
        assertFalse(display.ui.players.first { it.seat == 1 }.isTurn)
        assertEquals("before", display.ui.tableText.logLine)
        display.landWave(wave)
        display.render(true)
        assertTrue(display.ui.flights.isEmpty())
        assertEquals(played, display.ui.topCard)
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)
        assertEquals("before", display.ui.tableText.logLine)
        display.finishPlayback()
        display.render(false)
        assertFalse(display.ui.animating)
        assertEquals(played, display.ui.topCard)
        assertEquals(listOf(kept), display.ui.myHand)
        // 飞牌动画真正播完后，高亮框和牌堆下方文字才切到下一个座位/最新日志。
        assertFalse(display.ui.players.first { it.seat == 0 }.isTurn)
        assertTrue(display.ui.players.first { it.seat == 1 }.isTurn)
        assertEquals("played", display.ui.tableText.logLine)
        assertEquals(1, display.ui.tableText.currentSeat)
        assertFalse(display.ui.tableText.isMyTurn)
        assertEquals(setOf(0), display.ui.playableIndices)
    }

    @Test
    fun queuedNextPlayDoesNotJumpTopCardEarly() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 41L)
        e.startRound()
        val color = e.currentColor
        val skip1 = UnoCard(color, UnoType.SKIP_EVERYONE)
        val skip2 = UnoCard(color, UnoType.SKIP_EVERYONE)
        val third = UnoCard(color, UnoType.NUMBER, 5)
        e.players[0].hand.clear()
        e.players[0].hand += listOf(skip1, skip2, third)
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        val oldTop = display.ui.topCard

        // 连续两张跳过所有人：第二张牌的 B1 快照可能在第一张还在飞时已经到达客人端。
        assertTrue(e.playCard(0, 0).ok)
        val delta1 = display.ingest(snapshotUi(e))
        assertEquals(skip1, delta1.flights.single().card)
        display.render(false)
        assertEquals(oldTop, display.ui.topCard)

        assertTrue(e.playCard(0, 0).ok)
        val delta2 = display.ingest(snapshotUi(e))
        assertEquals(skip2, delta2.flights.single().card)
        display.render(false)
        // 基础快照里的顶牌已经是 skip2，但第一张还在飞，桌面仍必须是旧顶牌。
        assertEquals(oldTop, display.ui.topCard)

        val first = display.nextWave()
        assertEquals(skip1, first.single().card)
        display.onWaveStart(first)
        display.render(true)
        assertEquals(oldTop, display.ui.topCard)
        display.landWave(first)
        display.render(true)
        assertEquals(skip1, display.ui.topCard)

        val second = display.nextWave()
        assertEquals(skip2, second.single().card)
        display.onWaveStart(second)
        display.render(true)
        // 第二张飞行中桌面是第一张，不会提前跳到第二张。
        assertEquals(skip1, display.ui.topCard)
        display.landWave(second)
        display.render(true)
        assertEquals(skip2, display.ui.topCard)
        display.finishPlayback()
        display.render(false)
        assertEquals(skip2, display.ui.topCard)
    }

    @Test
    fun wildColorChangeWaitsForAnimation() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 21L)
        e.startRound()
        val oldColor = e.currentColor
        val chosen = UnoColor.playableColors.first { it != oldColor }
        val wild = UnoCard(UnoColor.WILD, UnoType.WILD)
        val kept = UnoCard(UnoColor.RED, UnoType.NUMBER, 8)
        e.players[0].hand.clear()
        e.players[0].hand += wild
        e.players[0].hand += kept
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(oldColor, display.ui.currentColor)

        assertTrue(e.playCard(0, 0, chosen).ok)
        val parsed = snapshotUi(e)
        assertEquals(chosen, parsed.currentColor)
        display.ingest(parsed)
        display.render(false)
        assertEquals(oldColor, display.ui.currentColor)
        val wave = display.nextWave()
        display.onWaveStart(wave)
        display.render(true)
        display.landWave(wave)
        display.render(true)
        assertEquals(oldColor, display.ui.currentColor)
        display.finishPlayback()
        display.render(false)
        assertEquals(chosen, display.ui.currentColor)
    }

    @Test
    fun rouletteColorChangeIsImmediateBeforeDrawAnimation() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 22L)
        e.startRound()
        assertTrue(e.debugForceRoulette(0))
        val oldColor = e.currentColor
        val chosen = UnoColor.playableColors.first { it != oldColor }
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(oldColor, display.ui.currentColor)

        assertTrue(e.chooseRouletteColor(0, chosen).ok)
        val parsed = snapshotUi(e)
        display.ingest(parsed)
        display.render(false)
        // 颜色轮盘选色是例外：翻出的牌还在队列里，颜色已经立即切换。
        assertEquals(chosen, display.ui.currentColor)
        while (display.hasQueuedFlights()) {
            val wave = display.nextWave()
            display.onWaveStart(wave)
            display.render(true)
            assertEquals(chosen, display.ui.currentColor)
            display.landWave(wave)
            display.render(true)
            assertEquals(chosen, display.ui.currentColor)
        }
        display.finishPlayback()
        display.render(false)
        assertEquals(chosen, display.ui.currentColor)
    }

    @Test
    fun reverseDirectionWaitsForCardAnimation() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 23L)
        e.startRound()
        val reverse = UnoCard(e.currentColor, UnoType.REVERSE)
        val kept = UnoCard(UnoColor.RED, UnoType.NUMBER, 8)
        e.players[0].hand.clear()
        e.players[0].hand += reverse
        e.players[0].hand += kept
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(1, display.ui.direction)

        assertTrue(e.playCard(0, 0).ok)
        assertEquals(-1, e.direction)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(1, display.ui.direction)
        val wave = display.nextWave()
        display.onWaveStart(wave)
        display.render(true)
        display.landWave(wave)
        display.render(true)
        assertEquals(1, display.ui.direction)
        display.finishPlayback()
        display.render(false)
        assertEquals(-1, display.ui.direction)
    }

    @Test
    fun winsBadgeWaitsForWinningPlayAnimationWithRoundOver() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 24L)
        e.startRound()
        val last = UnoCard(e.currentColor, UnoType.NUMBER, 9)
        e.players[0].hand.clear()
        e.players[0].hand += last
        e.players[0].calledUno = true
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(0, display.ui.players.first { it.seat == 0 }.roundWins)

        assertTrue(e.playCard(0, 0).ok)
        val parsed = snapshotUi(e)
        assertTrue(parsed.roundOver)
        assertEquals(1, parsed.players.first { it.seat == 0 }.roundWins)
        display.ingest(parsed)
        display.render(false)
        // 终局面板和获胜数徽章都等最后一张牌飞完再更新。
        assertFalse(display.ui.roundOver)
        assertEquals(0, display.ui.players.first { it.seat == 0 }.roundWins)
        val wave = display.nextWave()
        display.onWaveStart(wave)
        display.render(true)
        display.landWave(wave)
        display.render(true)
        assertFalse(display.ui.roundOver)
        assertEquals(0, display.ui.players.first { it.seat == 0 }.roundWins)
        display.finishPlayback()
        display.render(false)
        assertTrue(display.ui.roundOver)
        assertEquals(1, display.ui.players.first { it.seat == 0 }.roundWins)
    }

    @Test
    fun drawProjectionPreservesDuplicateCardOrderAndDeckCount() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 2L)
        e.startRound()
        val red5 = UnoCard(UnoColor.RED, UnoType.NUMBER, 5)
        val blue5 = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        e.players[0].hand.clear()
        e.players[0].hand += red5
        e.players[0].hand += blue5
        e.drawPile.clear()
        e.drawPile += red5
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(1, display.ui.drawPileCount)

        assertTrue(e.drawCard(0).ok)
        val parsed = snapshotUi(e)
        val delta = display.ingest(parsed)
        assertEquals(1, delta.flights.count { it.kind == FlightKind.DRAW })
        display.render(false)
        // 摸到的是红5，手牌里已有一张红5：动画期间必须保持旧顺序 [红5, 蓝5]。
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(1, display.ui.drawPileCount)

        val wave = display.nextWave()
        display.onWaveStart(wave)
        display.render(true)
        assertEquals(0, display.ui.drawPileCount)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        display.landWave(wave)
        display.render(true)
        assertEquals(listOf(red5, blue5, red5), display.ui.myHand)
        assertEquals(3, display.ui.players.first { it.seat == 0 }.cardCount)
        display.finishPlayback()
        display.render(false)
        assertEquals(0, display.ui.drawPileCount)
        assertEquals(listOf(red5, blue5, red5), display.ui.myHand)
    }

    @Test
    fun oneSnapshotFlightsShareBatchAndLaterSnapshotStartsNewBatch() {
        val e = UnoEngine(UnoConfig(playerCount = 4), seed = 3L)
        e.startRound()
        e.debugForcePenalty(0, 4)
        assertTrue(e.drawCard(0).ok)
        val display = TableDisplay(0)
        val parsed = snapshotUi(e)
        val delta = display.ingest(parsed)
        assertEquals(4, delta.flights.count { it.kind == FlightKind.DRAW })
        assertTrue(delta.flights.all { it.batchId != 0L })
        assertEquals(1, delta.flights.map { it.batchId }.distinct().size)

        val firstWave = display.nextWave()
        val firstBatch = firstWave.single().batchId
        // 队列里剩下的是同一批的 3 张罚抽，不是掉队。
        assertFalse(display.hasQueuedBatchOtherThan(firstBatch))

        val secondParsed = parsed.copy(
            rawEvents = parsed.rawEvents + UnoEvent.Drew(seat = 0, count = 1),
            eventTotal = parsed.eventTotal + 1,
        )
        val second = display.ingest(secondParsed)
        assertEquals(1, second.flights.size)
        assertTrue(second.flights.single().batchId != firstBatch)
        // 下一份快照的飞牌排进来后才算真正掉队。
        assertTrue(display.hasQueuedBatchOtherThan(firstBatch))
    }

    @Test
    fun hostSelfEliminationUsesOutHandForAnimationThenClearsIt() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 13L)
        e.startRound()
        e.debugFillHand(0, 23)
        e.debugForcePenalty(0, 10)
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(23, display.ui.myHand.size)
        assertEquals(23, display.ui.players.first { it.seat == 0 }.cardCount)

        assertTrue(e.drawCard(0).ok)
        assertTrue(e.players[0].out)
        assertEquals(25, e.players[0].outHand.size)
        val delta = display.ingest(snapshotUi(e))
        assertEquals(2, delta.flights.count { it.kind == FlightKind.DRAW })
        display.render(false)
        assertFalse(display.ui.roundOver)
        assertEquals(23, display.ui.myHand.size)
        // 淘汰印章要在整段动画播完后才出现；张数随摸牌落地从 23 涨到 25。
        assertEquals(23, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)

        val first = display.nextWave()
        display.onWaveStart(first)
        display.render(true)
        display.landWave(first)
        display.render(true)
        assertEquals(24, display.ui.myHand.size)
        assertEquals(24, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        val second = display.nextWave()
        display.onWaveStart(second)
        display.render(true)
        display.landWave(second)
        display.render(true)
        assertEquals(25, display.ui.myHand.size)
        assertEquals(25, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        display.finishPlayback()
        display.render(false)
        assertTrue(display.ui.myHand.isEmpty())
        assertEquals(0, display.ui.players.first { it.seat == 0 }.cardCount)
        assertTrue(display.ui.players.first { it.seat == 0 }.out)
        assertFalse(display.ui.roundOver)
    }

    @Test
    fun roundOverPanelWaitsForHostFlightsThenAppears() {
        val e = UnoEngine(UnoConfig(playerCount = 2, mode = GameMode.NO_MERCY), seed = 13L)
        e.startRound()
        e.debugFillHand(0, 23)
        e.debugForcePenalty(0, 10)
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)

        assertTrue(e.drawCard(0).ok)
        val parsed = snapshotUi(e)
        assertTrue(parsed.roundOver)
        display.ingest(parsed)
        display.render(false)
        // 终局快照已到，但淘汰摸牌飞牌还在队列：面板和淘汰印章都必须等播完再出现。
        assertFalse(display.ui.roundOver)
        assertEquals(23, display.ui.myHand.size)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        val first = display.nextWave()
        display.onWaveStart(first)
        display.render(true)
        assertFalse(display.ui.roundOver)
        assertTrue(display.ui.animating)
        display.landWave(first)
        display.render(true)
        assertEquals(24, display.ui.myHand.size)
        assertFalse(display.ui.roundOver)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        val second = display.nextWave()
        display.onWaveStart(second)
        display.render(true)
        display.landWave(second)
        display.render(true)
        display.finishPlayback()
        display.render(false)
        assertTrue(display.ui.roundOver)
        assertTrue(display.ui.players.first { it.seat == 0 }.out)
        assertFalse(display.ui.animating)
        assertTrue(display.ui.myHand.isEmpty())
    }

    @Test
    fun eliminatedPlayerCountGrowsForOtherViewersToo() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 13L)
        e.startRound()
        e.debugFillHand(0, 23)
        e.debugForcePenalty(0, 10)
        val display = TableDisplay(2)
        display.ingest(snapshotUi(e, seat = 2))
        display.render(false)
        assertEquals(23, display.ui.players.first { it.seat == 0 }.cardCount)

        assertTrue(e.drawCard(0).ok)
        assertTrue(e.players[0].out)
        display.ingest(snapshotUi(e, seat = 2))
        display.render(false)
        assertEquals(23, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        val first = display.nextWave()
        display.onWaveStart(first)
        display.render(true)
        display.landWave(first)
        display.render(true)
        assertEquals(24, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        val second = display.nextWave()
        display.onWaveStart(second)
        display.render(true)
        display.landWave(second)
        display.render(true)
        assertEquals(25, display.ui.players.first { it.seat == 0 }.cardCount)
        assertFalse(display.ui.players.first { it.seat == 0 }.out)
        display.finishPlayback()
        display.render(false)
        assertEquals(0, display.ui.players.first { it.seat == 0 }.cardCount)
        assertTrue(display.ui.players.first { it.seat == 0 }.out)
    }

    @Test
    fun discardAllKeepsMatchedCardsUntilCardAnimationCompletes() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 31L)
        e.startRound()
        val color = e.currentColor
        val discardAll = UnoCard(color, UnoType.DISCARD_ALL)
        val matched1 = UnoCard(color, UnoType.NUMBER, 1)
        val matched2 = UnoCard(color, UnoType.NUMBER, 2)
        val otherColor = UnoColor.playableColors.first { it != color }
        val other = UnoCard(otherColor, UnoType.NUMBER, 3)
        e.players[0].hand.clear()
        e.players[0].hand += listOf(discardAll, matched1, matched2, other)
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        val oldTop = display.ui.topCard

        assertTrue(e.playCard(0, 0).ok)
        val parsed = snapshotUi(e)
        assertEquals(1, parsed.players.first { it.seat == 0 }.cardCount)
        // 引擎会把同色副牌压在弃同色牌下面，所以快照 prevTop 是被弃掉的副牌而不是原顶牌；
        // 顶牌投影不能读 prevTop，必须保留动画前桌面顶牌。
        assertEquals(matched2, parsed.previousTopCard)
        val delta = display.ingest(parsed)
        assertEquals(1, delta.flights.count { it.kind == FlightKind.PLAY })
        display.render(false)
        // 功能牌在飞时只移出打出的那张，同色被弃掉的牌等牌落地才一起消失。
        assertEquals(listOf(matched1, matched2, other), display.ui.myHand)
        assertEquals(3, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(oldTop, display.ui.topCard)
        val wave = display.nextWave()
        display.onWaveStart(wave)
        display.render(true)
        assertEquals(oldTop, display.ui.topCard)
        display.landWave(wave)
        display.render(true)
        assertEquals(discardAll, display.ui.topCard)
        assertEquals(listOf(matched1, matched2, other), display.ui.myHand)
        display.finishPlayback()
        display.render(false)
        assertEquals(discardAll, display.ui.topCard)
        assertEquals(listOf(other), display.ui.myHand)
        assertEquals(1, display.ui.players.first { it.seat == 0 }.cardCount)
    }

    @Test
    fun zeroPassKeepsPreSwapHandsUntilSwapWaveLands() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 5L)
        e.startRound()
        val zero = UnoCard(e.currentColor, UnoType.NUMBER, 0)
        val red5 = UnoCard(UnoColor.RED, UnoType.NUMBER, 5)
        val blue5 = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        val green1 = UnoCard(UnoColor.GREEN, UnoType.NUMBER, 1)
        val green2 = UnoCard(UnoColor.GREEN, UnoType.NUMBER, 2)
        val yellow3 = UnoCard(UnoColor.YELLOW, UnoType.NUMBER, 3)
        val yellow4 = UnoCard(UnoColor.YELLOW, UnoType.NUMBER, 4)
        val red9 = UnoCard(UnoColor.RED, UnoType.NUMBER, 9)
        val blue9 = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 9)
        val green9 = UnoCard(UnoColor.GREEN, UnoType.NUMBER, 9)
        e.players[0].hand.clear(); e.players[0].hand += listOf(zero, red5, blue5)
        e.players[1].hand.clear(); e.players[1].hand += listOf(green1, green2)
        e.players[2].hand.clear(); e.players[2].hand += listOf(yellow3, yellow4)
        e.players[3].hand.clear(); e.players[3].hand += listOf(red9, blue9, green9)
        e.players.forEach { it.calledUno = false }
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        val oldTop = display.ui.topCard

        assertTrue(e.playCard(0, 0).ok)
        val parsed = snapshotUi(e)
        val delta = display.ingest(parsed)
        assertEquals(1, delta.flights.count { it.kind == FlightKind.PLAY })
        assertEquals(4, delta.flights.count { it.kind == FlightKind.SWAP })
        display.render(false)
        // 0 牌还在飞：打出后剩下的旧手牌/旧张数保持到换牌落地；0 已移出手牌。
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(3, display.ui.players.first { it.seat == 3 }.cardCount)
        assertEquals(oldTop, display.ui.previousTopCard)

        // 第一波：0 牌飞向牌桌。
        val playWave = display.nextWave()
        assertEquals(FlightKind.PLAY, playWave.single().kind)
        display.onWaveStart(playWave)
        display.render(true)
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        display.landWave(playWave)
        display.render(true)
        // 0 已落桌，但换牌还没起飞：仍是换牌前张数/手牌。
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(3, display.ui.players.first { it.seat == 3 }.cardCount)

        // 第二波：所有未淘汰玩家同时换牌，源座位迷你手牌清空。
        val swapWave = display.nextWave()
        assertEquals(4, swapWave.size)
        assertTrue(swapWave.all { it.kind == FlightKind.SWAP })
        display.onWaveStart(swapWave)
        display.render(true)
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        // 0 传牌整段动画（0 牌飞行 + 换牌飞行）期间高亮框一直留在出牌者座位 0。
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)
        assertFalse(display.ui.players.first { it.seat == 1 }.isTurn)
        e.players.forEach { p ->
            assertEquals(0, display.ui.players.first { it.seat == p.seat }.cardCount)
        }
        display.landWave(swapWave)
        display.render(true)
        // 落地后切到快照最终态：自己收到 3 号位的手牌，3 号位收到 2 张。
        assertEquals(listOf(red9, blue9, green9), display.ui.myHand)
        assertEquals(3, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(2, display.ui.players.first { it.seat == 3 }.cardCount)
        assertTrue(display.ui.players.first { it.seat == 0 }.isTurn)
        display.finishPlayback()
        display.render(false)
        assertEquals(listOf(red9, blue9, green9), display.ui.myHand)
        assertFalse(display.ui.players.first { it.seat == 0 }.isTurn)
        assertTrue(display.ui.players.first { it.seat == 1 }.isTurn)
    }

    @Test
    fun sevenSwapHoldsOldHandAndSurvivesMidSwapUnoPenalty() {
        val e = UnoEngine(UnoConfig(playerCount = 4, mode = GameMode.NO_MERCY), seed = 9L)
        e.startRound()
        val red5 = UnoCard(UnoColor.RED, UnoType.NUMBER, 5)
        val blue5 = UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        val yellow7 = UnoCard(UnoColor.YELLOW, UnoType.NUMBER, 7)
        e.players[0].hand.clear(); e.players[0].hand += listOf(red5, blue5)
        e.players[1].hand.clear(); e.players[1].hand += listOf(yellow7)
        e.players[1].calledUno = false
        assertTrue(e.debugForceSwap(0))
        val display = TableDisplay(0)
        display.ingest(snapshotUi(e))
        display.render(false)
        assertEquals(listOf(red5, blue5), display.ui.myHand)

        assertTrue(e.chooseSwapTarget(0, 1).ok)
        val swapParsed = snapshotUi(e)
        val swapDelta = display.ingest(swapParsed)
        assertEquals(2, swapDelta.flights.count { it.kind == FlightKind.SWAP })
        display.render(false)
        // 7 换牌选择完：面板收起，但换牌没落地前仍显示旧手牌/旧张数。
        assertEquals(-1, display.ui.pendingSwapSeat)
        assertEquals(listOf(red5, blue5), display.ui.myHand)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(1, display.ui.players.first { it.seat == 1 }.cardCount)

        // 换牌飞行途中自己被抢 UNO：罚抽 2 张（追加在 SWAP 波后面）。
        assertTrue(e.catchUno(2, 0).ok)
        val penaltyParsed = snapshotUi(e)
        val penaltyDelta = display.ingest(penaltyParsed)
        assertEquals(2, penaltyDelta.flights.count { it.kind == FlightKind.DRAW })
        display.render(false)
        assertEquals(listOf(red5, blue5), display.ui.myHand)

        val swapWave = display.nextWave()
        assertEquals(2, swapWave.size)
        assertTrue(swapWave.all { it.kind == FlightKind.SWAP })
        display.onWaveStart(swapWave)
        display.render(true)
        assertEquals(0, display.ui.players.first { it.seat == 0 }.cardCount)
        assertEquals(0, display.ui.players.first { it.seat == 1 }.cardCount)
        display.landWave(swapWave)
        display.render(true)
        // 换牌落地：先看到换来的 1 张手牌（罚抽的 2 张还没落地，不一起误露出来）。
        assertEquals(listOf(yellow7), display.ui.myHand)
        assertEquals(1, display.ui.players.first { it.seat == 0 }.cardCount)

        val firstDraw = display.nextWave()
        display.onWaveStart(firstDraw)
        display.render(true)
        display.landWave(firstDraw)
        display.render(true)
        assertEquals(2, display.ui.myHand.size)
        assertEquals(2, display.ui.players.first { it.seat == 0 }.cardCount)
        val secondDraw = display.nextWave()
        display.onWaveStart(secondDraw)
        display.render(true)
        display.landWave(secondDraw)
        display.render(true)
        assertEquals(3, display.ui.myHand.size)
        assertEquals(3, display.ui.players.first { it.seat == 0 }.cardCount)
        display.finishPlayback()
        display.render(false)
        assertEquals(listOf(yellow7) + e.players[0].hand.drop(1), display.ui.myHand)
        assertFalse(display.ui.animating)
    }
}
