package com.hfq.uno

import com.hfq.uno.engine.BotAction
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.PlayError
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoBot
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoType
import com.hfq.uno.engine.buildUnoDeck
import com.hfq.uno.engine.isCardPlayable
import com.hfq.uno.engine.playableIndices
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class UnoEngineTest {
    private fun engine(count: Int = 4, seed: Long = 7L): UnoEngine =
        UnoEngine(UnoConfig(playerCount = count), seed).also { it.startRound() }

    private fun otherColor(color: UnoColor): UnoColor =
        UnoColor.playableColors.first { it != color }

    private fun nonMatchingNumber(e: UnoEngine): Int =
        ((e.topCard?.number ?: 0) + 1) % 10

    @Test
    fun deckHas108CardsWithStandardDistribution() {
        val deck = buildUnoDeck()
        assertEquals(108, deck.size)
        assertEquals(4, deck.count { it.type == UnoType.WILD })
        assertEquals(4, deck.count { it.type == UnoType.WILD_DRAW_FOUR })
        UnoColor.playableColors.forEach { color ->
            assertEquals(1, deck.count { it.color == color && it.type == UnoType.NUMBER && it.number == 0 })
            (1..9).forEach { number ->
                assertEquals(2, deck.count { it.color == color && it.type == UnoType.NUMBER && it.number == number })
            }
            assertEquals(2, deck.count { it.color == color && it.type == UnoType.SKIP })
            assertEquals(2, deck.count { it.color == color && it.type == UnoType.REVERSE })
            assertEquals(2, deck.count { it.color == color && it.type == UnoType.DRAW_TWO })
        }
        assertEquals(100, deck.count { it.color in UnoColor.playableColors })
        assertEquals(8, deck.count { it.color == UnoColor.WILD })
    }

    @Test
    fun matchingRules() {
        val top = UnoCard(UnoColor.RED, UnoType.NUMBER, 5)
        assertTrue(isCardPlayable(UnoCard(UnoColor.RED, UnoType.NUMBER, 9), top, UnoColor.RED))
        assertTrue(isCardPlayable(UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5), top, UnoColor.RED))
        assertFalse(isCardPlayable(UnoCard(UnoColor.BLUE, UnoType.NUMBER, 6), top, UnoColor.RED))
        assertTrue(isCardPlayable(UnoCard(UnoColor.WILD, UnoType.WILD), top, UnoColor.RED))
        assertTrue(isCardPlayable(UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR), top, UnoColor.RED))

        val skipTop = UnoCard(UnoColor.GREEN, UnoType.SKIP)
        assertTrue(isCardPlayable(UnoCard(UnoColor.BLUE, UnoType.SKIP), skipTop, UnoColor.GREEN))
        assertFalse(isCardPlayable(UnoCard(UnoColor.BLUE, UnoType.NUMBER, 2), skipTop, UnoColor.GREEN))
    }

    @Test
    fun playableIndicesFiltersHand() {
        val top = UnoCard(UnoColor.RED, UnoType.NUMBER, 4)
        val hand = listOf(
            UnoCard(UnoColor.RED, UnoType.NUMBER, 1),
            UnoCard(UnoColor.BLUE, UnoType.NUMBER, 2),
            UnoCard(UnoColor.BLUE, UnoType.NUMBER, 4),
            UnoCard(UnoColor.WILD, UnoType.WILD),
        )
        assertEquals(setOf(0, 2, 3), playableIndices(hand, top, UnoColor.RED))
    }

    @Test
    fun startRoundDealsSevenAndTopIsNumber() {
        val e = engine(4)
        e.players.forEach { assertEquals(7, it.cardCount) }
        assertTrue(e.topCard?.type == UnoType.NUMBER)
        assertEquals(108 - 7 * 4 - 1, e.drawCount)
        assertEquals(RoundPhase.PLAYING, e.phase)
    }

    @Test
    fun drawTwoStartsPenaltyChainAndTargetDraws() {
        val e = engine(4)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        val targetBefore = e.players[1].cardCount
        assertEquals(0, e.currentSeat)
        assertTrue(e.playCard(0, 0).ok)
        // +2 先不结算，交给 1 决定接不接。
        assertEquals(2, e.pendingDraw)
        assertEquals(1, e.currentSeat)
        assertEquals(targetBefore, e.players[1].cardCount)
        assertTrue(e.drawCard(1).ok)
        assertEquals(targetBefore + 2, e.players[1].cardCount)
        assertEquals(0, e.pendingDraw)
        // 1 接不住被跳过，轮到 2。
        assertEquals(2, e.currentSeat)
    }

    @Test
    fun drawTwoCanBeStackedAndPenaltyAccumulates() {
        val e = engine(4)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        // 不同颜色的 +2 也能接。
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(otherColor(color), UnoType.DRAW_TWO)
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(1, e.currentSeat)
        assertTrue(e.playCard(1, 0).ok)
        assertEquals(4, e.pendingDraw)
        assertEquals(2, e.currentSeat)
        val before = e.players[2].cardCount
        assertTrue(e.drawCard(2).ok)
        assertEquals(before + 4, e.players[2].cardCount)
        assertEquals(3, e.currentSeat)
    }

    @Test
    fun drawFourCanStackOnDrawTwoAndChallengeUsesTotal() {
        val e = engine(4)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertTrue(e.playCard(1, 0, UnoColor.BLUE).ok)
        assertEquals(0, e.pendingDraw)
        assertEquals(6, e.challenge?.penalty)
        assertEquals(2, e.challenge?.targetSeat)
        val before = e.players[2].cardCount
        assertTrue(e.respondChallenge(2, challengeIt = false).ok)
        assertEquals(before + 6, e.players[2].cardCount)
        assertEquals(3, e.currentSeat)
    }

    @Test
    fun stackedDrawFourSuccessfulChallengeMakesSourceDrawTotal() {
        val e = engine(4)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertTrue(e.playCard(1, 0, UnoColor.BLUE).ok)
        val sourceBefore = e.players[1].cardCount
        val targetBefore = e.players[2].cardCount
        assertTrue(e.respondChallenge(2, challengeIt = true).ok)
        assertEquals(sourceBefore + 6, e.players[1].cardCount)
        assertEquals(targetBefore, e.players[2].cardCount)
        assertEquals(2, e.currentSeat)
    }

    @Test
    fun normalCardCannotBePlayedDuringPenaltyChain() {
        val e = engine(4)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, (nonMatchingNumber(e) + 1) % 10)
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(PlayError.INVALID_CARD, e.playCard(1, 0).error)
        assertTrue(e.drawCard(1).ok)
        assertEquals(0, e.pendingDraw)
    }

    @Test
    fun botStacksPenaltyWhenItCan() {
        val e = engine(2)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(otherColor(color), UnoType.DRAW_TWO)
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        val bot = UnoBot(Difficulty.HARD, Random(3))
        val action = bot.decide(e, 1)
        assertTrue(action is BotAction.Play)
    }

    @Test
    fun botPaysPenaltyWhenItHasNoStackCard() {
        val e = engine(2)
        val color = e.currentColor
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[0].hand += UnoCard(otherColor(color), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(color, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[1].hand += UnoCard(UnoColor.WILD, UnoType.WILD)
        assertTrue(e.playCard(0, 0).ok)
        val bot = UnoBot(Difficulty.HARD, Random(3))
        assertEquals(BotAction.Draw, bot.decide(e, 1))
    }

    @Test
    fun skipAndReverseWork() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.SKIP)
        e.players[0].hand += UnoCard(otherColor(e.currentColor), UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(2, e.currentSeat)

        val e2 = engine(4)
        e2.players[0].hand.clear()
        e2.players[0].hand += UnoCard(e2.currentColor, UnoType.REVERSE)
        e2.players[0].hand += UnoCard(otherColor(e2.currentColor), UnoType.NUMBER, nonMatchingNumber(e2))
        assertTrue(e2.playCard(0, 0).ok)
        assertEquals(-1, e2.direction)
        assertEquals(3, e2.currentSeat)
    }

    @Test
    fun reverseActsAsSkipWithTwoPlayers() {
        val e = engine(2)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.REVERSE)
        e.players[0].hand += UnoCard(otherColor(e.currentColor), UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(0, e.currentSeat)
        assertEquals(-1, e.direction)
    }

    @Test
    fun wildNeedsChosenColorAndSetsTableColor() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(UnoColor.WILD, UnoType.WILD)
        e.players[0].hand += UnoCard(otherColor(e.currentColor), UnoType.NUMBER, nonMatchingNumber(e))
        assertEquals(PlayError.NEED_COLOR, e.playCard(0, 0).error)
        assertTrue(e.playCard(0, 0, UnoColor.GREEN).ok)
        assertEquals(UnoColor.GREEN, e.currentColor)
        assertEquals(1, e.currentSeat)
    }

    @Test
    fun unoCatchBeforeCallPenalizesTarget() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(1, e.players[0].cardCount)
        assertTrue(e.players[0].needsUnoCall)
        assertTrue(e.catchUno(1, 0).ok)
        assertEquals(3, e.players[0].cardCount)
        assertFalse(e.players[0].needsUnoCall)
        // 被抢后即使房主的 catchableSeats 还没清理，快照也必须立刻不再显示红框。
        val caught = e.snapshot(1, catchableSeats = setOf(0))
        val caughtP0 = caught.getJSONArray("players").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getInt("seat") == 0 }
        }
        assertFalse(caughtP0.getBoolean("catchable"))
    }

    @Test
    fun hostControlsWhenUnoAvatarBecomesCatchable() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(1, e.players[0].cardCount)

        // 保护期内：本人已经有 UNO 按钮，但别人还看不到红色抢喊框。
        val pending = e.snapshot(1, catchableSeats = emptySet())
        val pendingP0 = pending.getJSONArray("players").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getInt("seat") == 0 }
        }
        assertFalse(pendingP0.getBoolean("catchable"))
        val ownUi = com.hfq.uno.ui.gameUiFromSnapshot(pending, mySeat = 0)
        assertTrue(ownUi.needsMyUnoCall)
        assertFalse(ownUi.myPlayer!!.catchable)

        // 100ms 后房主把座位放进 catchableSeats，快照才允许别人抢喊。
        val armed = e.snapshot(1, catchableSeats = setOf(0))
        val armedP0 = armed.getJSONArray("players").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getInt("seat") == 0 }
        }
        assertTrue(armedP0.getBoolean("catchable"))

        // 已喊 UNO 后即使 catchableSeats 还没清理，也不再显示红框。
        assertTrue(e.declareUno(0).ok)
        val called = e.snapshot(1, catchableSeats = setOf(0))
        val calledP0 = called.getJSONArray("players").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getInt("seat") == 0 }
        }
        assertFalse(calledP0.getBoolean("catchable"))
    }

    @Test
    fun declaringUnoIsRequiredBeforePlayingLastCard() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertEquals(PlayError.MUST_CALL_UNO, e.playCard(0, 0).error)
        assertTrue(e.declareUno(0).ok)
        assertTrue(e.playCard(0, 0).ok)
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertEquals(0, e.winnerSeat)
    }

    @Test
    fun catchAfterCallDoesNothing() {
        val e = engine(4)
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0).ok)
        assertTrue(e.declareUno(0).ok)
        assertFalse(e.catchUno(1, 0).ok)
        assertEquals(1, e.players[0].cardCount)
    }

    @Test
    fun drawFourSuccessfulChallengePunishesSource() {
        val e = engine(4)
        val prev = e.currentColor
        val matching = UnoCard(prev, UnoType.NUMBER, nonMatchingNumber(e))
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[0].hand.clear()
        e.players[0].hand += matching
        e.players[0].hand += d4
        assertTrue(e.playCard(0, 1, UnoColor.BLUE).ok)
        assertNotNull(e.challenge)
        assertEquals(1, e.challenge?.targetSeat)
        val targetBefore = e.players[1].cardCount
        assertTrue(e.respondChallenge(1, challengeIt = true).ok)
        // 挑战成功：出 +4 的人抽 4；目标不抽，并获得行动权。
        assertEquals(5, e.players[0].cardCount)
        assertEquals(targetBefore, e.players[1].cardCount)
        assertEquals(1, e.currentSeat)
        assertEquals(prev, e.currentColor)
    }

    @Test
    fun drawFourFailedChallengePunishesTargetWithSix() {
        val e = engine(4)
        val prev = e.currentColor
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        val offColor = UnoCard(otherColor(prev), UnoType.NUMBER, nonMatchingNumber(e))
        e.players[0].hand.clear()
        e.players[0].hand += d4
        e.players[0].hand += offColor
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val targetBefore = e.players[1].cardCount
        assertTrue(e.respondChallenge(1, challengeIt = true).ok)
        assertEquals(targetBefore + 6, e.players[1].cardCount)
        assertEquals(1, e.players[0].cardCount)
        // 目标被跳过。
        assertEquals(2, e.currentSeat)
        assertEquals(UnoColor.BLUE, e.currentColor)
    }

    @Test
    fun acceptingDrawFourDrawsFourAndSkipsTarget() {
        val e = engine(4)
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        val matching = UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        e.players[0].hand.clear()
        e.players[0].hand += d4
        e.players[0].hand += matching
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val targetBefore = e.players[1].cardCount
        assertTrue(e.respondChallenge(1, challengeIt = false).ok)
        assertEquals(targetBefore + 4, e.players[1].cardCount)
        assertEquals(1, e.players[0].cardCount)
        assertEquals(2, e.currentSeat)
        assertEquals(UnoColor.BLUE, e.currentColor)
    }

    @Test
    fun challengeTimeoutAccepts() {
        val e = engine(4)
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[0].hand.clear()
        e.players[0].hand += d4
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val targetBefore = e.players[1].cardCount
        assertTrue(e.resolveChallengeTimeout().ok)
        assertEquals(targetBefore + 4, e.players[1].cardCount)
    }

    @Test
    fun drawingPlayableCardAllowsPlayingOnlyThatCardOrPass() {
        val e = engine(2)
        // 手牌清空，牌堆顶换成一定可出的红色数字牌。
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(otherColor(e.currentColor), UnoType.NUMBER, nonMatchingNumber(e))
        e.drawPile.clear()
        e.drawPile += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.drawCard(0).ok)
        assertEquals(0, e.currentSeat)
        assertEquals(0, e.afterDrawSeat)
        assertEquals(PlayError.NOT_DRAWN_CARD, e.playCard(0, 0).error)
        assertTrue(e.passAfterDraw(0).ok)
        assertEquals(1, e.currentSeat)
    }

    @Test
    fun drawingUnplayableCardPassesTurnAutomatically() {
        val e = engine(2)
        e.players[0].hand.clear()
        e.drawPile.clear()
        e.drawPile += UnoCard(otherColor(e.currentColor), UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.drawCard(0).ok)
        assertEquals(1, e.currentSeat)
        assertEquals(1, e.players[0].cardCount)
    }

    @Test
    fun snapshotRedactsOtherHandsAndChallengeSecret() {
        val e = engine(4)
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[0].hand.clear()
        e.players[0].hand += d4
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e))
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val viewer1 = e.snapshot(1)
        val players = viewer1.getJSONArray("players")
        val p0 = (0 until players.length()).map { players.getJSONObject(it) }
            .first { it.getInt("seat") == 0 }
        val p1 = (0 until players.length()).map { players.getJSONObject(it) }
            .first { it.getInt("seat") == 1 }
        assertFalse(p0.has("hand"))
        assertTrue(p1.has("hand"))
        assertFalse(viewer1.getJSONObject("challenge").has("sourceHadMatchingColor"))
        assertFalse(viewer1.has("drawPile"))
    }

    @Test
    fun botsCanFinishGamesWithoutIllegalActions() {
        repeat(40) { seed ->
            val e = UnoEngine(UnoConfig(playerCount = 4 + seed % 3, difficulty = Difficulty.HARD), seed.toLong())
            e.startRound()
            val bot = UnoBot(Difficulty.HARD, Random(seed))
            var guard = 0
            while (e.phase == RoundPhase.PLAYING && guard++ < 1500) {
                val c = e.challenge
                if (c != null) {
                    e.respondChallenge(c.targetSeat, bot.shouldChallengeDrawFour())
                    continue
                }
                val seat = e.currentSeat
                if (e.players[seat].needsUnoCall) e.declareUno(seat)
                when (val action = bot.decide(e, seat)) {
                    is BotAction.Play -> assertTrue(e.playCard(seat, action.index, action.color).ok)
                    BotAction.Draw -> assertTrue(e.drawCard(seat).ok)
                    BotAction.Pass -> assertTrue(e.passAfterDraw(seat).ok)
                }
            }
            assertEquals(RoundPhase.ROUND_OVER, e.phase)
            assertTrue(e.winnerSeat in 0 until e.players.size)
        }
    }


    @Test
    fun twelvePlayersCanStartAndPlayToTheEnd() {
        val e = UnoEngine(UnoConfig(playerCount = 12, difficulty = Difficulty.HARD), seed = 99L)
        assertTrue(e.startRound())
        assertEquals(12, e.players.size)
        e.players.forEach { assertEquals(7, it.cardCount) }
        assertEquals(108 - 12 * 7 - 1, e.drawCount)
        val bot = UnoBot(Difficulty.HARD, Random(99))
        var guard = 0
        while (e.phase == RoundPhase.PLAYING && guard++ < 4000) {
            val c = e.challenge
            if (c != null) {
                e.respondChallenge(c.targetSeat, bot.shouldChallengeDrawFour())
                continue
            }
            val seat = e.currentSeat
            if (e.players[seat].needsUnoCall) e.declareUno(seat)
            when (val action = bot.decide(e, seat)) {
                is BotAction.Play -> assertTrue(e.playCard(seat, action.index, action.color).ok)
                BotAction.Draw -> assertTrue(e.drawCard(seat).ok)
                BotAction.Pass -> assertTrue(e.passAfterDraw(seat).ok)
            }
        }
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertTrue(e.winnerSeat in 0 until 12)
        val ui = com.hfq.uno.ui.gameUiFromSnapshot(e.snapshot(0), 0)
        assertEquals(12, ui.players.size)
    }

    @Test
    fun snapshotCanRoundTripEventsAndCards() {
        val e = engine(2)
        val snapshot = e.snapshot(0)
        assertEquals(1, snapshot.getInt("round"))
        assertEquals(UnoColor.fromName(snapshot.getString("currentColor")), e.currentColor)
        val topJson = snapshot.getJSONObject("top")
        assertEquals(e.topCard, UnoCard.fromJson(topJson))
        val obj = JSONObject(snapshot.toString())
        assertNotNull(obj.getJSONArray("events"))
    }

    @Test
    fun drawPileCountRecoversAfterReshuffle() {
        val e = engine(2)
        e.drawPile.clear()
        e.discardPile += listOf(
            UnoCard(UnoColor.RED, UnoType.NUMBER, 1),
            UnoCard(UnoColor.BLUE, UnoType.NUMBER, 2),
            UnoCard(UnoColor.GREEN, UnoType.NUMBER, 3),
        )
        val lastTop = e.topCard!!
        assertEquals(0, e.drawCount)

        assertTrue(e.drawCard(e.currentSeat).ok)

        // 弃牌堆除顶牌外的 3 张洗回牌堆，摸走 1 张后仍有 2 张，计数不会停在 0。
        assertEquals(2, e.drawCount)
        assertEquals(lastTop, e.topCard)
    }
}
