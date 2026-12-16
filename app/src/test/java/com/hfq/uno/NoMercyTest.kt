package com.hfq.uno

import com.hfq.uno.engine.BotAction
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoBot
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.engine.buildNoMercyDeck
import com.hfq.uno.ui.gameUiFromSnapshot
import com.hfq.uno.engine.isNoMercyPenaltyCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import kotlin.random.Random

/** Show'em No Mercy：牌堆构成、罚抽链、跳过所有人、弃同色、7/0 与 25 张淘汰。 */
class NoMercyTest {
    private fun engine(count: Int = 4, seed: Long = 13L): UnoEngine =
        UnoEngine(UnoConfig(playerCount = count, mode = GameMode.NO_MERCY), seed)
            .also { it.startRound() }

    private fun snapshotPlayable(obj: JSONObject, seat: Int): List<Int> {
        val players = obj.getJSONArray("players")
        for (i in 0 until players.length()) {
            val p = players.getJSONObject(i)
            if (p.optInt("seat") == seat) {
                val arr = p.optJSONArray("playable") ?: return emptyList()
                return (0 until arr.length()).map { arr.getInt(it) }
            }
        }
        return emptyList()
    }

    private fun UnoEngine.give(seat: Int, vararg cards: UnoCard) {
        players[seat].hand.clear()
        players[seat].hand += cards
        players[seat].calledUno = false
    }

    @Test
    fun deckHas168CardsWithNoMercyComposition() {
        val deck = buildNoMercyDeck()
        assertEquals(168, deck.size)
        assertEquals(80, deck.count { it.type == UnoType.NUMBER })
        assertEquals(12, deck.count { it.type == UnoType.SKIP })
        assertEquals(12, deck.count { it.type == UnoType.REVERSE })
        assertEquals(12, deck.count { it.type == UnoType.DRAW_TWO })
        assertEquals(12, deck.count { it.type == UnoType.DISCARD_ALL })
        assertEquals(8, deck.count { it.type == UnoType.DRAW_FOUR })
        assertEquals(8, deck.count { it.type == UnoType.SKIP_EVERYONE })
        assertEquals(8, deck.count { it.type == UnoType.WILD_REVERSE_DRAW_FOUR })
        assertEquals(8, deck.count { it.type == UnoType.WILD_COLOR_ROULETTE })
        assertEquals(4, deck.count { it.type == UnoType.WILD_DRAW_SIX })
        assertEquals(4, deck.count { it.type == UnoType.WILD_DRAW_TEN })
        assertEquals(0, deck.count { it.type == UnoType.WILD })
    }

    @Test
    fun penaltyCardMustBeEqualOrHigher() {
        val plus2 = UnoCard(UnoColor.RED, UnoType.DRAW_TWO)
        val plus4 = UnoCard(UnoColor.BLUE, UnoType.DRAW_FOUR)
        val plus10 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_TEN)
        assertFalse(isNoMercyPenaltyCard(plus2, minValue = 4))
        assertTrue(isNoMercyPenaltyCard(plus4, minValue = 4))
        assertTrue(isNoMercyPenaltyCard(plus10, minValue = 6))
        assertFalse(isNoMercyPenaltyCard(UnoCard(UnoColor.RED, UnoType.SKIP), minValue = 2))
    }

    @Test
    fun drawTwoThenDrawFourStacksTotal() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(seat, UnoCard(color, UnoType.DRAW_TWO), UnoCard(color, UnoType.NUMBER, 1))
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(2, e.pendingDraw)
        assertEquals(2, e.pendingDrawValue)
        assertEquals(target, e.currentSeat)

        e.give(target, UnoCard(color, UnoType.DRAW_FOUR), UnoCard(UnoColor.GREEN, UnoType.NUMBER, 2))
        val playable = e.playableIndices(target)
        assertTrue(playable.contains(0))
        assertTrue(e.playCard(target, 0).ok)
        assertEquals(6, e.pendingDraw)
        assertEquals(4, e.pendingDrawValue)
        assertEquals(e.nextSeat(target), e.currentSeat)
    }

    @Test
    fun coloredDrawFourCannotStackOnDifferentColorDrawTwo() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        val other = UnoColor.playableColors.first { it != color }
        e.give(seat, UnoCard(color, UnoType.DRAW_TWO), UnoCard(color, UnoType.NUMBER, 1))
        assertTrue(e.playCard(seat, 0).ok)

        e.give(target, UnoCard(other, UnoType.DRAW_FOUR), UnoCard(other, UnoType.NUMBER, 2))
        val plusFour = e.players[target].hand[0]
        assertFalse(e.playableIndices(target).contains(0))
        assertFalse(e.canPlay(target, plusFour))
        assertFalse(e.playCard(target, 0).ok)
        assertEquals(2, e.pendingDraw)
    }

    @Test
    fun wildDrawSixStillStacksOnDifferentColorDrawTwo() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(seat, UnoCard(color, UnoType.DRAW_TWO), UnoCard(color, UnoType.NUMBER, 1))
        assertTrue(e.playCard(seat, 0).ok)

        e.give(target, UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_SIX), UnoCard(color, UnoType.NUMBER, 2))
        assertTrue(e.playableIndices(target).contains(0))
        assertTrue(e.playCard(target, 0, UnoColor.BLUE).ok)
        assertEquals(8, e.pendingDraw)
        assertEquals(6, e.pendingDrawValue)
    }

    @Test
    fun coloredDrawFourCanStackOnSameTypeInAnotherColor() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        val other = UnoColor.playableColors.first { it != color }
        e.give(seat, UnoCard(color, UnoType.DRAW_FOUR), UnoCard(color, UnoType.NUMBER, 1))
        assertTrue(e.playCard(seat, 0).ok)

        e.give(target, UnoCard(other, UnoType.DRAW_FOUR), UnoCard(other, UnoType.NUMBER, 2))
        assertTrue(e.playableIndices(target).contains(0))
        assertTrue(e.playCard(target, 0).ok)
        assertEquals(8, e.pendingDraw)
    }

    @Test
    fun skipEveryoneKeepsCurrentPlayer() {
        val e = engine(4)
        val seat = e.currentSeat
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(color, UnoType.SKIP_EVERYONE),
            UnoCard(color, UnoType.NUMBER, 1),
            UnoCard(color, UnoType.NUMBER, 2),
        )
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(seat, e.currentSeat)
        assertTrue(e.events.any { it is UnoEvent.SkippedEveryone })
    }

    @Test
    fun discardAllDropsMatchingColor() {
        val e = engine(4)
        val seat = e.currentSeat
        val color = e.currentColor
        val other = UnoColor.playableColors.first { it != color }
        e.give(
            seat,
            UnoCard(color, UnoType.DISCARD_ALL),
            UnoCard(color, UnoType.NUMBER, 1),
            UnoCard(color, UnoType.NUMBER, 2),
            UnoCard(other, UnoType.NUMBER, 3),
            UnoCard(other, UnoType.NUMBER, 4),
        )
        assertTrue(e.playCard(seat, 0).ok)
        val hand = e.players[seat].hand
        assertEquals(2, hand.size)
        assertTrue(hand.all { it.color == other })
        val event = e.events.filterIsInstance<UnoEvent.DiscardedAll>().last()
        assertEquals(2, event.count)
    }

    @Test
    fun sevenAsLastCardWinsWithoutSwap() {
        val e = engine(3)
        val seat = e.currentSeat
        val color = e.currentColor
        // 7 是最后一张：出完立即获胜，强制换牌不再执行。
        e.give(seat, UnoCard(color, UnoType.NUMBER, 7))
        e.players[seat].calledUno = true
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertEquals(seat, e.winnerSeat)
        assertEquals(-1, e.pendingSwapSeat)
        assertNull(e.events.filterIsInstance<UnoEvent.SwapPending>().lastOrNull())
        assertTrue(e.chooseSwapTarget(seat, e.nextSeat(seat)).ok.not())
    }

    @Test
    fun sevenSwapsHands() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(color, UnoType.NUMBER, 7),
            UnoCard(color, UnoType.NUMBER, 1),
            UnoCard(color, UnoType.NUMBER, 2),
        )
        e.give(target, UnoCard(color, UnoType.NUMBER, 9))
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(seat, e.pendingSwapSeat)
        assertTrue(e.chooseSwapTarget(seat, target).ok)
        assertEquals(-1, e.pendingSwapSeat)
        assertEquals(1, e.players[seat].hand.size)
        assertEquals(2, e.players[target].hand.size)
        assertEquals(target, e.currentSeat)
        val event = e.events.filterIsInstance<UnoEvent.HandsSwapped>().last()
        assertEquals(
            listOf(
                UnoEvent.HandMove(seat, target, 2),
                UnoEvent.HandMove(target, seat, 1),
            ),
            event.moves,
        )
    }

    @Test
    fun zeroPassEmitsHandMovesWithCounts() {
        val e = engine(3)
        val seat = e.currentSeat
        val color = e.currentColor
        val next = e.nextSeat(seat)
        val last = e.nextSeat(next)
        e.give(
            seat,
            UnoCard(color, UnoType.NUMBER, 0),
            UnoCard(color, UnoType.NUMBER, 1),
            UnoCard(color, UnoType.NUMBER, 2),
        )
        e.give(
            next,
            UnoCard(color, UnoType.NUMBER, 3),
            UnoCard(color, UnoType.NUMBER, 4),
            UnoCard(color, UnoType.NUMBER, 5),
            UnoCard(color, UnoType.NUMBER, 6),
        )
        e.give(
            last,
            UnoCard(color, UnoType.NUMBER, 7),
            UnoCard(color, UnoType.NUMBER, 8),
            UnoCard(color, UnoType.NUMBER, 9),
            UnoCard(color, UnoType.NUMBER, 1),
            UnoCard(color, UnoType.NUMBER, 2),
        )
        assertTrue(e.playCard(seat, 0).ok)
        val event = e.events.filterIsInstance<UnoEvent.HandsPassed>().last()
        assertEquals(
            listOf(
                UnoEvent.HandMove(seat, next, 2),
                UnoEvent.HandMove(next, last, 4),
                UnoEvent.HandMove(last, seat, 5),
            ),
            event.moves,
        )
    }

    @Test
    fun colorRouletteDrawsUntilTargetColor() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE),
            UnoCard(color, UnoType.NUMBER, 1),
        )
        // 出牌者不需要选色，颜色由下家决定。
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(color, e.currentColor)
        assertEquals(target, e.rouletteSeat)
        assertEquals(seat, e.rouletteSourceSeat)
        val played = e.events.filterIsInstance<UnoEvent.Played>().last()
        assertNull(played.chosenColor)
        val before = e.players[target].hand.size
        assertTrue(e.chooseRouletteColor(target, UnoColor.RED).ok)
        assertEquals(UnoColor.RED, e.currentColor)
        assertEquals(-1, e.rouletteSeat)
        val event = e.events.filterIsInstance<UnoEvent.RouletteResult>().last()
        assertTrue(event.count >= 1)
        assertEquals(before + event.count, e.players[target].hand.size)
    }

    @Test
    fun wildReverseDrawFourComesBackToSelfWithTwoPlayers() {
        val e = engine(2)
        val seat = e.currentSeat
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR),
            UnoCard(color, UnoType.NUMBER, 1),
        )
        assertTrue(e.playCard(seat, 0, UnoColor.GREEN).ok)
        assertEquals(4, e.pendingDraw)
        assertEquals(seat, e.currentSeat)
        // 仍可以叠一张 +4 推回给对手。
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR),
            UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_SIX),
        )
        assertTrue(e.playCard(seat, 1, UnoColor.RED).ok)
        assertEquals(10, e.pendingDraw)
        assertEquals(e.nextSeat(seat), e.currentSeat)
    }



    @Test
    fun botAvoidsZeroWhenTheIncomingHandIsBigger() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        e.give(seat, UnoCard(color, UnoType.NUMBER, 0), UnoCard(color, UnoType.NUMBER, 1))
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        val action = UnoBot(Difficulty.NORMAL, Random(5)).decide(e, seat)
        assertTrue(action is BotAction.Play)
        assertTrue((action as BotAction.Play).index != 0)
    }

    @Test
    fun botAvoidsBadSevenSwapWhenEveryoneHasMoreCards() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        e.give(seat, UnoCard(color, UnoType.NUMBER, 7), UnoCard(color, UnoType.NUMBER, 1))
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        val action = UnoBot(Difficulty.NORMAL, Random(3)).decide(e, seat)
        assertTrue(action is BotAction.Play)
        assertTrue((action as BotAction.Play).index != 0)
    }

    @Test
    fun botDrawsInsteadOfBadSevenWhenItIsTheOnlyPlayable() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        val otherColor = UnoColor.playableColors.first { it != color }
        e.give(seat, UnoCard(color, UnoType.NUMBER, 7), UnoCard(otherColor, UnoType.SKIP))
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        val action = UnoBot(Difficulty.NORMAL, Random(3)).decide(e, seat)
        assertEquals(BotAction.Draw, action)
    }

    @Test
    fun botAvoidsTwoPlayerReverseDrawFourWithoutEscape() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        val otherColor = UnoColor.playableColors.first { it != color }
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR),
            UnoCard(otherColor, UnoType.SKIP),
        )
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        val action = UnoBot(Difficulty.NORMAL, Random(4)).decide(e, seat)
        assertEquals(BotAction.Draw, action)
    }

    @Test
    fun botAvoidsReverseDrawFourWhenOnlyColoredEscapeDoesNotMatch() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        val escapeColor = UnoColor.playableColors.first { it != color }
        val decoyColor = UnoColor.playableColors.first { it != color && it != escapeColor }
        e.discardPile.clear()
        e.discardPile += UnoCard(color, UnoType.NUMBER, 5)
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR),
            UnoCard(escapeColor, UnoType.DRAW_FOUR),
            UnoCard(decoyColor, UnoType.NUMBER, 8),
            UnoCard(decoyColor, UnoType.NUMBER, 9),
            UnoCard(decoyColor, UnoType.NUMBER, 8),
        )
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        // 机器人会选 decoyColor，手里的 escapeColor +4 接不回去，所以不该打反转 +4。
        val action = UnoBot(Difficulty.NORMAL, Random(6)).decide(e, seat)
        assertEquals(BotAction.Draw, action)
    }

    @Test
    fun botPlaysReverseDrawFourWhenColoredEscapeMatchesChosenColor() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        val escapeColor = UnoColor.playableColors.first { it != color }
        e.discardPile.clear()
        e.discardPile += UnoCard(color, UnoType.NUMBER, 5)
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR),
            UnoCard(escapeColor, UnoType.DRAW_FOUR),
            UnoCard(escapeColor, UnoType.NUMBER, 8),
            UnoCard(escapeColor, UnoType.NUMBER, 9),
            UnoCard(escapeColor, UnoType.NUMBER, 8),
        )
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        val action = UnoBot(Difficulty.NORMAL, Random(7)).decide(e, seat)
        assertTrue(action is BotAction.Play)
        val play = action as BotAction.Play
        assertEquals(0, play.index)
        assertEquals(escapeColor, play.color)
    }

    @Test
    fun botAlwaysStacksBackSelfInflictedReversePenalty() {
        val e = engine(2)
        val seat = e.currentSeat
        val other = e.nextSeat(seat)
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR),
            UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_SIX),
            UnoCard(color, UnoType.NUMBER, 1),
        )
        e.players[other].hand.clear()
        repeat(5) { e.players[other].hand += UnoCard(UnoColor.RED, UnoType.NUMBER, 2) }

        assertTrue(e.playCard(seat, 0, UnoColor.RED).ok)
        assertEquals(4, e.pendingDraw)
        assertEquals(seat, e.currentSeat)

        val action = UnoBot(Difficulty.NORMAL, Random(9)).decide(e, seat)
        assertTrue(action is BotAction.Play)
        val index = (action as BotAction.Play).index
        assertEquals(UnoType.WILD_DRAW_SIX, e.players[seat].hand[index].type)
    }

    @Test
    fun eliminatedHandIsSetAsideUntilReshuffle() {
        val e = engine(3)
        val victim = e.nextSeat(e.currentSeat)
        assertTrue(e.debugFillHand(victim, 6))
        assertTrue(e.debugEliminate(victim))
        assertEquals(6, e.setAsidePile.size)
        assertTrue(e.players[victim].hand.isEmpty())

        e.drawPile.clear()
        val top = e.topCard!!
        e.reshuffleDiscardIntoDraw()
        // 弃牌堆顶牌留在桌上，淘汰扣下的 6 张洗回新牌堆。
        assertEquals(top, e.topCard)
        assertEquals(1, e.discardPile.size)
        assertEquals(6, e.drawPile.size)
        assertTrue(e.setAsidePile.isEmpty())
    }

    @Test
    fun reshuffleKeepsTopDiscardAndRecyclesTheRest() {
        val e = engine(3)
        e.drawPile.clear()
        val extra = listOf(
            UnoCard(UnoColor.RED, UnoType.NUMBER, 2),
            UnoCard(UnoColor.BLUE, UnoType.NUMBER, 3),
            UnoCard(UnoColor.GREEN, UnoType.NUMBER, 4),
        )
        e.discardPile.addAll(extra)
        // 弃牌堆最上面那张必须留在桌上，其余才洗回牌堆。
        val top = e.topCard!!

        e.reshuffleDiscardIntoDraw()

        assertEquals(top, e.topCard)
        assertEquals(1, e.discardPile.size)
        // 原来的顶牌 + 两张新加的弃牌都洗回牌堆，共 3 张。
        assertEquals(extra.size, e.drawPile.size)
        assertTrue(e.drawPile.containsAll(extra.filter { it != top }))
    }

    @Test
    fun penaltyDrawStopsImmediatelyAt25Cards() {
        val e = engine(4)
        val loser = e.nextSeat(e.currentSeat)
        assertTrue(e.debugFillHand(loser, 23))
        assertTrue(e.debugForcePenalty(loser, 10))
        val deckBefore = e.drawCount
        val eventsBefore = e.events.size
        assertTrue(e.drawCard(loser).ok)
        assertTrue(e.players[loser].out)
        assertTrue(e.players[loser].hand.isEmpty())
        // 只摸到第 25 张就立刻淘汰，剩下的 8 张罚抽不再摸。
        assertEquals(deckBefore - 2, e.drawCount)
        assertEquals(25, e.players[loser].outHand.size)
        assertEquals(25, e.setAsidePile.size)
        val drawn = e.events.drop(eventsBefore).filterIsInstance<UnoEvent.Drew>().last()
        assertEquals(2, drawn.count)
        assertTrue(drawn.penalty)
        assertEquals(
            25,
            e.snapshot(loser).getJSONArray("players").let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .first { it.optInt("seat") == loser }
                    .getJSONArray("outHand").length()
            },
        )
    }

    @Test
    fun rouletteStopsImmediatelyAt25Cards() {
        val e = engine(4)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE),
            UnoCard(color, UnoType.NUMBER, 1),
        )
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(target, e.rouletteSeat)
        assertTrue(e.debugFillHand(target, 23))

        val avoid = UnoColor.playableColors.first { it != UnoColor.RED }
        e.drawPile.clear()
        e.drawPile += UnoCard(avoid, UnoType.NUMBER, 1)
        e.drawPile += UnoCard(avoid, UnoType.NUMBER, 2)
        val eventsBefore = e.events.size
        assertTrue(e.chooseRouletteColor(target, UnoColor.RED).ok)
        assertTrue(e.players[target].out)
        assertTrue(e.players[target].hand.isEmpty())
        assertEquals(25, e.players[target].outHand.size)
        assertEquals(25, e.setAsidePile.size)
        assertTrue(e.drawPile.isEmpty())
        val revealed = e.events.drop(eventsBefore)
            .filterIsInstance<UnoEvent.RouletteResult>()
            .last()
        assertEquals(2, revealed.count)
        val out = e.events.drop(eventsBefore).filterIsInstance<UnoEvent.PlayerOut>()
        assertEquals(1, out.size)
    }

    @Test
    fun eliminatedSelfSnapshotKeepsOutHandForDrawAnimation() {
        val e = engine(4)
        val loser = e.nextSeat(e.currentSeat)
        assertTrue(e.debugFillHand(loser, 23))
        assertTrue(e.debugForcePenalty(loser, 2))
        assertTrue(e.drawCard(loser).ok)
        assertTrue(e.players[loser].out)
        assertTrue(e.players[loser].hand.isEmpty())

        val own = e.snapshot(loser)
        val ownPlayer = (0 until own.getJSONArray("players").length())
            .map { own.getJSONArray("players").getJSONObject(it) }
            .first { it.optInt("seat") == loser }
        assertEquals(0, ownPlayer.getJSONArray("hand").length())
        assertEquals(25, ownPlayer.getJSONArray("outHand").length())
        assertTrue(snapshotPlayable(own, loser).isEmpty())

        val ui = gameUiFromSnapshot(own, mySeat = loser, multiplayer = true, guest = true)
        assertTrue(ui.myHand.isEmpty())
        assertEquals(25, ui.outHand.size)

        // 其他人的视角不能拿到对方被淘汰时扣下的手牌。
        val viewer = e.players.first { it.seat != loser }.seat
        val other = e.snapshot(viewer)
        val otherPlayers = (0 until other.getJSONArray("players").length())
            .map { other.getJSONArray("players").getJSONObject(it) }
        val seen = otherPlayers.first { it.optInt("seat") == loser }
        assertEquals(0, seen.optInt("count"))
        assertFalse(seen.has("hand"))
        assertFalse(seen.has("outHand"))
    }

    @Test
    fun reaching25CardsEliminatesAndEndsTwoPlayerRound() {
        val e = engine(2)
        val loser = e.nextSeat(e.currentSeat)
        val winner = e.players.first { it.seat != loser }.seat
        assertTrue(e.debugFillHand(loser, 23))
        assertTrue(e.debugForcePenalty(loser, 2))
        assertTrue(e.drawCard(loser).ok)
        assertTrue(e.players[loser].out)
        assertTrue(e.players[loser].hand.isEmpty())
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertEquals(winner, e.winnerSeat)
        assertNotNull(e.events.filterIsInstance<UnoEvent.PlayerOut>().lastOrNull())
    }

    @Test
    fun pendingSwapAndRouletteLockHandCardsInSnapshot() {
        val e = engine(3)
        val seat = e.currentSeat
        val target = e.nextSeat(seat)
        val color = e.currentColor
        e.give(
            seat,
            UnoCard(color, UnoType.NUMBER, 7),
            UnoCard(color, UnoType.NUMBER, 1),
        )
        e.give(target, UnoCard(color, UnoType.NUMBER, 9))
        assertTrue(e.playCard(seat, 0).ok)
        assertEquals(seat, e.pendingSwapSeat)
        // 换牌选择期间，连出 7 的本人手牌也全部不可选。
        assertTrue(snapshotPlayable(e.snapshot(seat), seat).isEmpty())
        assertTrue(snapshotPlayable(e.snapshot(target), target).isEmpty())
        assertTrue(e.chooseSwapTarget(seat, target).ok)

        val rouletteSeat = e.currentSeat
        val rouletteTarget = e.nextSeat(rouletteSeat)
        e.give(
            rouletteSeat,
            UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE),
            UnoCard(e.currentColor, UnoType.NUMBER, 1),
        )
        assertTrue(e.playCard(rouletteSeat, 0).ok)
        assertEquals(rouletteTarget, e.rouletteSeat)
        assertTrue(snapshotPlayable(e.snapshot(rouletteTarget), rouletteTarget).isEmpty())
    }
}
