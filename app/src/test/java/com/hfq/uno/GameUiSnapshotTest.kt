package com.hfq.uno

import com.hfq.uno.engine.GameMode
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
import org.junit.Assert.assertTrue
import org.junit.Test

class GameUiSnapshotTest {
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
    fun snapshotCarriesPreviousTopForGuestPlayAnimation() {
        // 开局只有一张弃牌，下面没有牌，prevTop 为空不影响正常显示。
        val fresh = UnoEngine(UnoConfig(playerCount = 3), seed = 20L)
        fresh.startRound()
        assertEquals(null, gameUiFromSnapshot(fresh.snapshot(1), mySeat = 1).previousTopCard)

        // 打出一张万能牌后，快照必须带上打之前的顶牌（客人播飞牌时桌面用它）。
        val e = UnoEngine(UnoConfig(playerCount = 3), seed = 21L)
        e.startRound()
        val seat = e.currentSeat
        assertTrue(e.debugGiveWildCards(seat))
        val before = e.topCard
        val index = e.playableIndices(seat).first { e.players[seat].hand[it].isWild }
        assertTrue(e.playCard(seat, index, UnoColor.RED).ok)
        val ui = gameUiFromSnapshot(e.snapshot(seat), mySeat = seat, multiplayer = true, guest = true)
        assertEquals(before, ui.previousTopCard)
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
    fun unoButtonFollowsRawSnapshotState() {
        val e = UnoEngine(UnoConfig(playerCount = 3), seed = 21L)
        e.startRound()
        // 自己被发到只剩一张且没喊 UNO：按钮必须出现。
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(e.currentColor, UnoType.NUMBER, 3)
        e.players[1].calledUno = false
        val atOne = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertTrue(atOne.myUnoRequired)
        assertTrue(atOne.needsMyUnoCall)

        // 被抢喊罚抽两张后（calledUno 重置、张数回到 3）：快照原始状态必须让按钮立刻消失，
        // 即使摸牌动画期间显示张数会经过 1。
        e.catchUno(2, 1)
        assertEquals(3, e.players[1].cardCount)
        val caught = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertFalse(caught.myUnoRequired)
        assertFalse(caught.needsMyUnoCall)

        // 喊过 UNO（或 6.5 秒自动安全）后按钮不出现。
        e.players[1].hand.clear()
        e.players[1].hand += UnoCard(e.currentColor, UnoType.NUMBER, 3)
        e.players[1].calledUno = true
        val safe = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertFalse(safe.needsMyUnoCall)

        // 已淘汰玩家（count=0、out=true）永远不出现按钮。
        e.players[1].out = true
        val out = gameUiFromSnapshot(e.snapshot(1), mySeat = 1, multiplayer = true, guest = true)
        assertFalse(out.needsMyUnoCall)
    }

    @Test
    fun challengeLocksAllHandCards() {        val e = UnoEngine(UnoConfig(playerCount = 3), seed = 12L)
        e.startRound()
        e.players[0].hand.clear()
        e.players[0].hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        e.players[0].hand += UnoCard(e.currentColor, UnoType.NUMBER, 1)
        assertTrue(e.playCard(0, 0, UnoColor.BLUE).ok)
        assertEquals(1, e.challenge?.targetSeat)
        // 目标手里有和 +4 选色相同的牌（平时可出），挑战期间也必须全部不可选。
        val target = e.players[1]
        target.hand.clear()
        target.hand += UnoCard(UnoColor.BLUE, UnoType.NUMBER, 5)
        target.calledUno = false

        val obj = e.snapshot(1)
        assertTrue(snapshotPlayable(obj, 1).isEmpty())
        val ui = gameUiFromSnapshot(obj, mySeat = 1, multiplayer = true, guest = true)
        assertTrue(ui.playableIndices.isEmpty())
        assertFalse(ui.isMyTurn)
        assertTrue(ui.canRespondChallenge)

        // 旧快照没带 playable 字段时，也不能在挑战期间回退算出可出牌。
        val players = obj.getJSONArray("players")
        for (i in 0 until players.length()) {
            val p = players.getJSONObject(i)
            if (p.optInt("seat") == 1) p.remove("playable")
        }
        val fallback = gameUiFromSnapshot(obj, mySeat = 1, multiplayer = true, guest = true)
        assertTrue(fallback.playableIndices.isEmpty())

        // 挑战没结束前，即使有能打的手牌，引擎也拒绝出牌。
        assertFalse(e.playCard(1, 0).ok)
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
