package com.hfq.uno.engine

import kotlin.random.Random

sealed interface BotAction {
    data class Play(val index: Int, val color: UnoColor? = null) : BotAction
    data object Draw : BotAction
    data object Pass : BotAction
}

/**
 * 机器人决策。难度只影响出牌偏好、抢喊概率和 +4 挑战概率，
 * 不读取任何不该知道的隐藏信息。
 */
class UnoBot(
    private val difficulty: Difficulty,
    private val random: Random = Random.Default,
) {
    fun decide(engine: UnoEngine, seat: Int): BotAction {
        val hand = engine.players.getOrNull(seat)?.hand ?: return BotAction.Draw
        // 罚抽链：能接 +2/+4 就大概率接，接不住或不想接就摸走累计罚抽。
        if (engine.pendingDraw > 0) {
            val options = engine.playableIndices(seat).toList()
            if (options.isEmpty()) return BotAction.Draw
            val chance = when (difficulty) {
                Difficulty.EASY -> 0.55
                Difficulty.NORMAL -> 0.85
                Difficulty.HARD -> 0.97
            }
            if (random.nextDouble() > chance) return BotAction.Draw
            // 优先用面值最小的抽牌牌接，把大牌留到关键时候。
            val index = options.minByOrNull { i -> hand[i].type.drawValue } ?: return BotAction.Draw
            return BotAction.Play(index, colorFor(hand, index, engine.currentColor))
        }
        // 抽牌后只能出刚抽到的那张，或选择不出。
        if (engine.afterDrawSeat == seat) {
            val index = engine.afterDrawCardIndex
            if (index in hand.indices && isCardPlayable(hand[index], engine.topCard, engine.currentColor)) {
                if (engine.noMercy || random.nextDouble() < drawPlayThreshold) {
                    return BotAction.Play(index, colorFor(hand, index, engine.currentColor))
                }
            }
            return BotAction.Pass
        }

        val playable = engine.playableIndices(seat).toList()
        if (playable.isEmpty()) return BotAction.Draw

        if (difficulty == Difficulty.EASY) {
            val index = playable.random(random)
            return BotAction.Play(index, colorFor(hand, index, engine.currentColor))
        }

        val next = engine.nextSeat(seat)
        val nextCount = engine.players.getOrNull(next)?.cardCount ?: 99
        val dangerous = nextCount <= 2
        val scored = playable.sortedByDescending { index ->
            scoreCard(hand[index], dangerous, hand)
        }
        val index = scored.first()
        return BotAction.Play(index, colorFor(hand, index, engine.currentColor))
    }

    fun chooseColor(hand: List<UnoCard>, excludedIndex: Int = -1, fallback: UnoColor): UnoColor {
        val counts = UnoColor.playableColors.associateWith { color ->
            hand.indices.count { i -> i != excludedIndex && hand[i].color == color }
        }
        val best = counts.maxByOrNull { it.value }
        return if (best != null && best.value > 0) best.key else fallback
    }

    /** 机器人动作间隔：标准 0.5s ± 0.2s，高手更快。 */
    fun thinkDelayMs(): Long {
        val (base, spread) = when (difficulty) {
            Difficulty.EASY -> 500L to 200L
            Difficulty.NORMAL -> 500L to 200L
            Difficulty.HARD -> 400L to 150L
        }
        return (base + random.nextLong(-spread, spread + 1)).coerceAtLeast(80L)
    }

    fun shouldCallUno(): Boolean = when (difficulty) {
        Difficulty.EASY -> random.nextDouble() < 0.72
        Difficulty.NORMAL -> random.nextDouble() < 0.90
        Difficulty.HARD -> random.nextDouble() < 0.97
    }

    fun shouldCatchUno(): Boolean = when (difficulty) {
        Difficulty.EASY -> random.nextDouble() < 0.22
        Difficulty.NORMAL -> random.nextDouble() < 0.48
        Difficulty.HARD -> random.nextDouble() < 0.78
    }

    fun shouldChallengeDrawFour(): Boolean = when (difficulty) {
        Difficulty.EASY -> random.nextDouble() < 0.18
        Difficulty.NORMAL -> random.nextDouble() < 0.36
        Difficulty.HARD -> random.nextDouble() < 0.55
    }

    private fun colorFor(hand: List<UnoCard>, index: Int, fallback: UnoColor): UnoColor? {
        val card = hand.getOrNull(index) ?: return null
        if (!card.isWild) return null
        return chooseColor(hand, index, fallback)
    }

    private fun scoreCard(card: UnoCard, dangerous: Boolean, hand: List<UnoCard>): Int {
        var score = 0
        if (card.isWild) score -= 30
        when (card.type) {
            UnoType.WILD_DRAW_TEN -> score += if (dangerous) 130 else 15
            UnoType.WILD_DRAW_SIX -> score += if (dangerous) 120 else 14
            UnoType.WILD_REVERSE_DRAW_FOUR -> score += if (dangerous) 100 else 12
            UnoType.WILD_DRAW_FOUR -> score += if (dangerous) 90 else 10
            UnoType.DRAW_FOUR -> score += if (dangerous) 88 else 10
            UnoType.DRAW_TWO -> score += if (dangerous) 80 else 25
            UnoType.SKIP_EVERYONE -> score += if (dangerous) 75 else 30
            UnoType.SKIP -> score += if (dangerous) 70 else 22
            UnoType.REVERSE -> score += if (dangerous) 60 else 18
            UnoType.DISCARD_ALL -> score += if (dangerous) 55 else 20
            UnoType.WILD_COLOR_ROULETTE -> score += if (dangerous) 50 else 8
            UnoType.WILD -> score += 5
            UnoType.NUMBER -> score += when {
                dangerous -> 30
                card.number in 0..3 -> 18
                else -> 10
            }
        }
        // 多留一点同色牌，方便后面接着出。
        score += hand.count { it.color == card.color } * 2
        return score
    }

    private val drawPlayThreshold: Double
        get() = when (difficulty) {
            Difficulty.EASY -> 0.30
            Difficulty.NORMAL -> 0.70
            Difficulty.HARD -> 0.92
        }
}
