package com.hfq.uno

import com.hfq.uno.engine.BotAction
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.PlayError
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoBot
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.gameUiFromSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 联机场景下的引擎正确性：所有座位都是真人（模拟房主 + 远端客人），
 * 验证越权操作被拒、每个视角的快照互相隔离、No Mercy 7 换牌 / 颜色轮盘、
 * 经典 +4 挑战、罚抽链、UNO 抢喊、断线机器人接管和下一局重置。
 */
class MultiplayerEngineTest {
    private fun engine(
        count: Int = 4,
        seed: Long = 21L,
        mode: GameMode = GameMode.CLASSIC,
        difficulty: Difficulty = Difficulty.NORMAL,
    ): UnoEngine = UnoEngine(
        UnoConfig(playerCount = count, mode = mode, difficulty = difficulty),
        seed,
    ).also { it.startRound() }

    private fun otherColor(color: UnoColor): UnoColor =
        UnoColor.playableColors.first { it != color }

    private fun nonMatchingNumber(e: UnoEngine): Int =
        ((e.topCard?.number ?: 0) + 1) % 10

    private fun UnoEngine.give(seat: Int, vararg cards: UnoCard) {
        players[seat].hand.clear()
        players[seat].hand += cards
        players[seat].calledUno = false
    }

    private fun snapshotPlayer(obj: JSONObject, seat: Int): JSONObject {
        val arr = obj.getJSONArray("players")
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            if (p.getInt("seat") == seat) return p
        }
        error("missing seat $seat")
    }

    private fun snapshotPlayable(obj: JSONObject, seat: Int): Set<Int> {
        val arr = snapshotPlayer(obj, seat).optJSONArray("playable") ?: return emptySet()
        return (0 until arr.length()).map { arr.getInt(it) }.toSet()
    }

    @Test
    fun remoteHumansCannotActOutOfTurn() {
        val e = engine(4)
        assertEquals(0, e.currentSeat)
        val color = e.currentColor

        // 1..3 号远端玩家的越权操作全部被房主引擎拒绝。
        for (seat in 1..3) {
            assertEquals(PlayError.NOT_YOUR_TURN, e.playCard(seat, 0).error)
            assertEquals(PlayError.NOT_YOUR_TURN, e.drawCard(seat).error)
            assertEquals(PlayError.NOT_YOUR_TURN, e.passAfterDraw(seat).error)
            assertEquals(PlayError.CHOICE_PENDING, e.chooseSwapTarget(seat, 0).error)
            assertEquals(PlayError.CHOICE_PENDING, e.chooseRouletteColor(seat, UnoColor.RED).error)
            assertEquals(PlayError.INVALID_CARD, e.respondChallenge(seat, true).error)
        }

        // 当前座位也不能打非法下标。
        e.give(0, UnoCard(color, UnoType.NUMBER, 1), UnoCard(color, UnoType.NUMBER, 2))
        assertEquals(PlayError.INVALID_CARD, e.playCard(0, 9).error)
        assertTrue(e.playCard(0, 0).ok)

        // 轮到 1 号后，刚出完牌的 0 号不能替 1 号操作。
        assertEquals(1, e.currentSeat)
        assertEquals(PlayError.NOT_YOUR_TURN, e.playCard(0, 0).error)
        assertEquals(PlayError.NOT_YOUR_TURN, e.drawCard(0).error)
        assertEquals(PlayError.NOT_YOUR_TURN, e.passAfterDraw(0).error)
    }

    @Test
    fun snapshotsStayIsolatedPerViewerBetweenRemoteHumans() {
        val e = engine(3)
        val color = e.currentColor
        e.give(0, UnoCard(color, UnoType.NUMBER, 1), UnoCard(otherColor(color), UnoType.NUMBER, 9))
        e.give(1, UnoCard(color, UnoType.NUMBER, 5), UnoCard(otherColor(color), UnoType.SKIP))
        e.give(2, UnoCard(otherColor(color), UnoType.NUMBER, 3), UnoCard(color, UnoType.NUMBER, 7))
        assertTrue(e.playCard(0, 0).ok)

        for (viewer in 0..2) {
            val obj = e.snapshot(viewer)
            assertFalse(obj.has("drawPile"))
            for (seat in 0..2) {
                val p = snapshotPlayer(obj, seat)
                if (seat == viewer) {
                    assertTrue(p.has("hand"))
                    assertEquals(e.players[seat].cardCount, p.getJSONArray("hand").length())
                } else {
                    // 其他真人玩家只下发张数，不带手牌。
                    assertFalse(p.has("hand"))
                    assertEquals(e.players[seat].cardCount, p.getInt("count"))
                }
            }
            assertEquals(e.playableIndices(viewer), snapshotPlayable(obj, viewer))

            // 客人端映射后手牌、座位数、可出牌与房主视角一致。
            val ui = gameUiFromSnapshot(obj, mySeat = viewer, multiplayer = true, guest = true)
            assertEquals(e.players[viewer].hand, ui.myHand)
            assertEquals(e.playableIndices(viewer), ui.playableIndices)
            assertEquals(3, ui.players.size)
        }
    }

    @Test
    fun sevenSwapOnlyResolvedByChooserAcrossRemoteHumans() {
        val e = engine(3, mode = GameMode.NO_MERCY)
        val color = e.currentColor
        val other = otherColor(color)
        e.give(0, UnoCard(color, UnoType.NUMBER, 7), UnoCard(other, UnoType.NUMBER, 3))
        e.give(
            1,
            UnoCard(other, UnoType.NUMBER, 2),
            UnoCard(other, UnoType.NUMBER, 4),
            UnoCard(other, UnoType.NUMBER, 5),
        )
        e.give(2, UnoCard(other, UnoType.NUMBER, 6))

        assertTrue(e.playCard(0, 0).ok)
        assertEquals(0, e.pendingSwapSeat)
        assertEquals(0, e.currentSeat)

        // 其他人不能出牌、摸牌或替 0 号选目标；0 号也不能选自己。
        for (seat in 1..2) {
            assertEquals(PlayError.CHOICE_PENDING, e.playCard(seat, 0).error)
            assertEquals(PlayError.CHOICE_PENDING, e.drawCard(seat).error)
            assertEquals(PlayError.CHOICE_PENDING, e.chooseSwapTarget(seat, 0).error)
        }
        assertEquals(PlayError.INVALID_CARD, e.chooseSwapTarget(0, 0).error)

        // 待选期间所有视角都能看到 pendingSwapSeat，且手牌全部锁定。
        for (viewer in 0..2) {
            val obj = e.snapshot(viewer)
            assertEquals(0, obj.getInt("pendingSwapSeat"))
            assertTrue(snapshotPlayable(obj, viewer).isEmpty())
        }

        assertTrue(e.chooseSwapTarget(0, 1).ok)
        assertEquals(-1, e.pendingSwapSeat)
        assertEquals(1, e.currentSeat)
        // 交换后：0 号拿到 1 号原来的 3 张，1 号拿到 0 号剩下的 1 张。
        assertEquals(3, e.players[0].cardCount)
        assertEquals(1, e.players[1].cardCount)
        val ui0 = gameUiFromSnapshot(e.snapshot(0), 0, multiplayer = true, guest = true)
        val ui1 = gameUiFromSnapshot(e.snapshot(1), 1, multiplayer = true, guest = true)
        assertEquals(e.players[0].hand, ui0.myHand)
        assertEquals(e.players[1].hand, ui1.myHand)
        assertEquals(3, ui0.players.first { it.seat == 0 }.cardCount)
        assertEquals(1, ui0.players.first { it.seat == 1 }.cardCount)
    }

    @Test
    fun rouletteColorChoiceOnlyByTargetAcrossRemoteHumans() {
        val e = engine(3, mode = GameMode.NO_MERCY)
        val color = e.currentColor
        e.give(0, UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE), UnoCard(color, UnoType.NUMBER, 1))

        assertTrue(e.playCard(0, 0).ok)
        assertEquals(1, e.rouletteSeat)
        assertEquals(1, e.currentSeat)

        // 出牌者和其他人都不能替 1 号选色，也不能出牌 / 摸牌。
        assertEquals(PlayError.CHOICE_PENDING, e.chooseRouletteColor(0, UnoColor.RED).error)
        assertEquals(PlayError.CHOICE_PENDING, e.chooseRouletteColor(2, UnoColor.BLUE).error)
        assertEquals(PlayError.CHOICE_PENDING, e.playCard(1, 0).error)
        assertEquals(PlayError.CHOICE_PENDING, e.drawCard(1).error)
        for (viewer in 0..2) {
            val obj = e.snapshot(viewer)
            assertEquals(1, obj.getInt("rouletteSeat"))
            assertTrue(snapshotPlayable(obj, viewer).isEmpty())
        }

        val before = e.players[1].cardCount
        assertTrue(e.chooseRouletteColor(1, UnoColor.RED).ok)
        assertEquals(-1, e.rouletteSeat)
        assertEquals(UnoColor.RED, e.currentColor)
        assertEquals(2, e.currentSeat)
        assertTrue(e.players[1].cardCount > before)
        // 翻牌在最后一张非万能红牌处停下。
        val drawn = e.players[1].hand.takeLast(e.players[1].cardCount - before)
        assertEquals(UnoColor.RED, drawn.last().color)
        assertFalse(drawn.last().isWild)

        val ui1 = gameUiFromSnapshot(e.snapshot(1), 1, multiplayer = true, guest = true)
        assertEquals(e.players[1].hand, ui1.myHand)
        assertEquals(e.currentColor, ui1.currentColor)
    }

    @Test
    fun drawFourChallengeOnlyAnsweredByTargetInMultiplayer() {
        val e = engine(4)
        e.give(
            0,
            UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR),
            UnoCard(e.currentColor, UnoType.NUMBER, nonMatchingNumber(e)),
        )
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val c = e.challenge
        assertNotNull(c)
        assertEquals(0, c!!.sourceSeat)
        assertEquals(1, c.targetSeat)

        // 只有目标 1 号能接受 / 挑战；出牌者和其他远端玩家都不行。
        for (seat in listOf(0, 2, 3)) {
            assertEquals(PlayError.NOT_YOUR_TURN, e.respondChallenge(seat, true).error)
        }
        // 挑战期间所有人都不能出牌 / 摸牌。
        assertEquals(PlayError.CHALLENGE_PENDING, e.drawCard(1).error)
        assertEquals(PlayError.CHALLENGE_PENDING, e.playCard(1, 0, UnoColor.RED).error)

        // 每个视角的快照都不泄露 sourceHadMatchingColor，且手牌锁定。
        for (viewer in 0..3) {
            val obj = e.snapshot(viewer)
            val challenge = obj.getJSONObject("challenge")
            assertFalse(challenge.has("sourceHadMatchingColor"))
            assertEquals(0, challenge.getInt("source"))
            assertEquals(1, challenge.getInt("target"))
            assertTrue(snapshotPlayable(obj, viewer).isEmpty())
        }

        val before = e.players[1].cardCount
        assertTrue(e.respondChallenge(1, challengeIt = false).ok)
        assertNull(e.challenge)
        assertEquals(before + 4, e.players[1].cardCount)
        assertEquals(2, e.currentSeat)

        // 超时按接受处理，同样只结算给目标。
        val e2 = engine(3)
        assertTrue(e2.debugForceDrawFourChallenge(1))
        val before2 = e2.players[1].cardCount
        assertTrue(e2.resolveChallengeTimeout().ok)
        assertNull(e2.challenge)
        assertEquals(before2 + 4, e2.players[1].cardCount)
        assertEquals(2, e2.currentSeat)
    }

    @Test
    fun penaltyChainRestrictsPlayableCardsForRemoteHumans() {
        val e = engine(3)
        val color = e.currentColor
        val other = otherColor(color)
        e.give(0, UnoCard(color, UnoType.DRAW_TWO), UnoCard(other, UnoType.NUMBER, nonMatchingNumber(e)))
        e.give(1, UnoCard(other, UnoType.NUMBER, nonMatchingNumber(e)), UnoCard(other, UnoType.DRAW_TWO))
        e.give(2, UnoCard(other, UnoType.NUMBER, nonMatchingNumber(e)))

        assertTrue(e.playCard(0, 0).ok)
        assertEquals(2, e.pendingDraw)
        assertEquals(1, e.currentSeat)

        // 1 号只能接第 2 张 +2，普通数字牌不可出；2 号越权被拒。
        assertEquals(setOf(1), e.playableIndices(1))
        assertEquals(setOf(1), snapshotPlayable(e.snapshot(1), 1))
        assertEquals(PlayError.NOT_YOUR_TURN, e.drawCard(2).error)
        assertEquals(PlayError.NOT_YOUR_TURN, e.playCard(0, 0).error)

        val before = e.players[1].cardCount
        assertTrue(e.drawCard(1).ok)
        assertEquals(0, e.pendingDraw)
        assertEquals(before + 2, e.players[1].cardCount)
        // 接不住罚抽的 1 号被跳过，轮到 2 号。
        assertEquals(2, e.currentSeat)
        assertEquals(e.playableIndices(2), snapshotPlayable(e.snapshot(2), 2))
    }

    @Test
    fun unoCatchAndDeclareAcrossRemoteHumans() {
        val e = engine(3)
        val color = e.currentColor
        e.give(0, UnoCard(color, UnoType.NUMBER, 1), UnoCard(color, UnoType.NUMBER, 2))
        assertTrue(e.playCard(0, 0).ok)
        assertTrue(e.players[0].needsUnoCall)

        // 1 号远端抢喊成功，0 号抽 2；之后 2 号再抢无效。
        assertTrue(e.catchUno(1, 0).ok)
        assertEquals(3, e.players[0].cardCount)
        assertFalse(e.catchUno(2, 0).ok)

        // 自己喊过 UNO 后不能被抢。
        val e2 = engine(3)
        val c2 = e2.currentColor
        e2.give(0, UnoCard(c2, UnoType.NUMBER, 1), UnoCard(c2, UnoType.NUMBER, 2))
        assertTrue(e2.playCard(0, 0).ok)
        assertTrue(e2.declareUno(0).ok)
        assertFalse(e2.catchUno(1, 0).ok)
        assertEquals(1, e2.players[0].cardCount)
        // 手牌不是 1 张的玩家不能被抢喊。
        assertFalse(e2.catchUno(1, 2).ok)
    }

    @Test
    fun disconnectedRemoteSeatIsTakenOverByBot() {
        val e = UnoEngine(UnoConfig(playerCount = 4, difficulty = Difficulty.HARD), seed = 77L)
        assertTrue(e.startRound())

        // 房主收到断线通知（GameViewModel.remoteLeft）：标记离线并交给机器人接管。
        e.players[1].connected = false
        e.players[1].isHuman = false
        val p1 = snapshotPlayer(e.snapshot(0), 1)
        assertFalse(p1.getBoolean("connected"))
        assertFalse(p1.getBoolean("isHuman"))

        val bot = UnoBot(Difficulty.HARD, Random(77))
        var actedForDisconnected = false
        var guard = 0
        while (e.phase == RoundPhase.PLAYING && guard++ < 1500) {
            val c = e.challenge
            if (c != null) {
                assertTrue(e.respondChallenge(c.targetSeat, bot.shouldChallengeDrawFour()).ok)
                continue
            }
            val seat = e.currentSeat
            if (seat == 1) actedForDisconnected = true
            if (e.players[seat].needsUnoCall) e.declareUno(seat)
            when (val action = bot.decide(e, seat)) {
                is BotAction.Play -> assertTrue(e.playCard(seat, action.index, action.color).ok)
                BotAction.Draw -> assertTrue(e.drawCard(seat).ok)
                BotAction.Pass -> assertTrue(e.passAfterDraw(seat).ok)
            }
        }
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertTrue(actedForDisconnected)
        assertTrue(e.winnerSeat in 0 until e.players.size)
    }

    @Test
    fun nextRoundRotatesStarterAndResetsPendingState() {
        val e = engine(3)
        assertTrue(e.debugFinishRound(2))
        assertEquals(RoundPhase.ROUND_OVER, e.phase)
        assertEquals(2, e.winnerSeat)
        assertEquals(1, e.players[2].roundWins)
        val over = e.snapshot(0)
        assertEquals(RoundPhase.ROUND_OVER.name, over.getString("phase"))
        assertTrue(snapshotPlayable(over, 0).isEmpty())

        assertTrue(e.startRound())
        assertEquals(2, e.roundNumber)
        assertEquals(RoundPhase.PLAYING, e.phase)
        // 第二局从 1 号开始（起始座位按局数轮换）。
        assertEquals(1, e.currentSeat)
        assertEquals(-1, e.winnerSeat)
        assertNull(e.challenge)
        assertEquals(-1, e.pendingSwapSeat)
        assertEquals(-1, e.rouletteSeat)
        e.players.forEach { assertEquals(7, it.cardCount) }
        // 上一局的胜场保留（跨局统计）。
        assertEquals(1, e.players[2].roundWins)
    }
}
