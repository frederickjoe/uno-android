package com.hfq.uno

import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.engine.UnoType
import com.hfq.uno.ui.gameUiFromSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameUiSnapshotTest {
    @Test
    fun guestUiOnlyContainsOwnHand() {
        val e = UnoEngine(UnoConfig(playerCount = 3), seed = 11L)
        e.startRound()
        val obj = e.snapshot(2)
        val ui = gameUiFromSnapshot(obj, mySeat = 2, multiplayer = true, guest = true)
        assertEquals(3, ui.players.size)
        assertEquals(7, ui.myHand.size)
        assertEquals(2, ui.mySeat)
        assertTrue(ui.players.first { it.seat == 0 }.isBot)
        assertFalse(ui.players.first { it.seat == 0 }.isMe)
        assertEquals(ui.myHand.size, ui.players.first { it.seat == 2 }.cardCount)
        assertEquals(ui.currentColor, e.currentColor)
        assertEquals(e.topCard, ui.topCard)
    }

    @Test
    fun snapshotCarriesTurnTimerAndConfig() {
        val e = UnoEngine(UnoConfig(playerCount = 3, turnSeconds = 15), seed = 14L)
        e.startRound()
        val withTimer = gameUiFromSnapshot(
            e.snapshot(1, turnRemainingMs = 4321L),
            mySeat = 1,
            multiplayer = true,
            guest = true,
        )
        assertEquals(15, withTimer.config.turnSeconds)
        assertEquals(4321L, withTimer.turnRemainingMs)
        val noTimer = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertEquals(-1L, noTimer.turnRemainingMs)
    }

    @Test
    fun fallbackPlayableRejectsDifferentColorPlusFourOnPenaltyChain() {
        val e = UnoEngine(UnoConfig(playerCount = 3, mode = GameMode.NO_MERCY), seed = 15L)
        e.startRound()
        val seat = e.currentSeat
        val color = e.currentColor
        val other = UnoColor.playableColors.first { it != color }
        e.players[seat].hand.clear()
        e.players[seat].hand += UnoCard(color, UnoType.DRAW_TWO)
        e.players[seat].hand += UnoCard(color, UnoType.NUMBER, 1)
        assertTrue(e.playCard(seat, 0).ok)

        val target = e.currentSeat
        e.players[target].hand.clear()
        e.players[target].hand += UnoCard(other, UnoType.DRAW_FOUR)
        e.players[target].hand += UnoCard(other, UnoType.NUMBER, 2)

        // 模拟没有下发 playable 字段的旧快照，让 UI 用本地规则回退计算。
        val obj = e.snapshot(target)
        val players = obj.getJSONArray("players")
        for (i in 0 until players.length()) {
            val p = players.getJSONObject(i)
            if (p.optInt("seat") == target) p.remove("playable")
        }
        val ui = gameUiFromSnapshot(obj, mySeat = target, multiplayer = true, guest = true)
        assertFalse(ui.playableIndices.contains(0))
        assertFalse(ui.playableIndices.contains(1))
    }

    @Test
    fun guestUiMapsChallengeAndAfterDraw() {
        val e = UnoEngine(UnoConfig(playerCount = 3), seed = 12L)
        e.startRound()
        val d4 = UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[0].hand.clear()
        e.players[0].hand += d4
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, 1)
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        val challengeUi = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertNotNull(challengeUi.challenge)
        assertEquals(0, challengeUi.challenge?.sourceSeat)
        assertEquals(1, challengeUi.challenge?.targetSeat)
        assertTrue(challengeUi.canRespondChallenge)
        assertFalse(challengeUi.isMyTurn)

        val e2 = UnoEngine(UnoConfig(playerCount = 2), seed = 13L)
        e2.startRound()
        e2.players[0].hand.clear()
        e2.drawPile.clear()
        e2.drawPile += UnoCard(e2.currentColor, UnoType.NUMBER, 1)
        assertTrue(e2.drawCard(0).ok)
        val drawUi = gameUiFromSnapshot(e2.snapshot(0), mySeat = 0, multiplayer = true, guest = true)
        assertTrue(drawUi.isMyTurn)
        assertTrue(drawUi.canPass)
        assertFalse(drawUi.canDraw)
        assertEquals(0, drawUi.afterDrawCardIndex)
    }
}
