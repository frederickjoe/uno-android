package com.hfq.uno.engine

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

enum class RoundPhase { PLAYING, ROUND_OVER }

enum class Difficulty { EASY, NORMAL, HARD }

enum class PlayError {
    NONE,
    NOT_YOUR_TURN,
    INVALID_CARD,
    MUST_CALL_UNO,
    NEED_COLOR,
    CHALLENGE_PENDING,
    ROUND_OVER,
    ALREADY_DREW,
    NOT_DRAWN_CARD,
    CHOICE_PENDING,
    MUST_PLAY_DRAWN,
}

data class ActionResult(val ok: Boolean, val error: PlayError = PlayError.NONE) {
    companion object {
        val OK = ActionResult(true)
        fun fail(error: PlayError) = ActionResult(false, error)
    }
}

/** 一局游戏配置。玩家名字/头像在创建引擎后由大厅或房主覆盖。 */
data class UnoConfig(
    val playerCount: Int = 4,
    val startingHand: Int = 7,
    val difficulty: Difficulty = Difficulty.NORMAL,
    /** 联机回合倒计时秒数；单机模式不使用。 */
    val turnSeconds: Int = 10,
    /** 经典模式或 Show'em No Mercy。 */
    val mode: GameMode = GameMode.CLASSIC,
)

class UnoPlayer(
    val seat: Int,
    var name: String,
    var avatar: String,
    var isHuman: Boolean,
) {
    val hand: MutableList<UnoCard> = mutableListOf()
    var calledUno: Boolean = false
    var roundWins: Int = 0
    var connected: Boolean = true

    /** No Mercy：手牌达到 25 张被淘汰。 */
    var out: Boolean = false
    /** 被淘汰瞬间扣进 setAsidePile 的整手牌，仅用于给本人回放逐张摸牌动画。 */
    var outHand: List<UnoCard> = emptyList()

    val cardCount: Int get() = hand.size
    val needsUnoCall: Boolean get() = hand.size == 1 && !calledUno
    val saidOneCard: Boolean get() = hand.size == 1
}

/**
 * 挑战中的 +4。挑战窗口内游戏暂停，只有目标的决定能推进。
 * previousColor 是出 +4 之前桌面生效的颜色；sourceHadMatchingColor 是房主侧机密。
 */
data class ChallengeState(
    val sourceSeat: Int,
    val targetSeat: Int,
    val previousColor: UnoColor,
    val chosenColor: UnoColor,
    val sourceHadMatchingColor: Boolean,
    /** 接受时要抽的累计罚抽数（含这条链里的 +2 和最后这张 +4）。 */
    val penalty: Int = 4,
    val createdAtMs: Long = 0L,
)

sealed interface UnoEvent {
    /** 一次整手牌移动：source 的 count 张牌飞到 target。 */
    data class HandMove(val source: Int, val target: Int, val count: Int)

    data class Played(
        val seat: Int,
        val card: UnoCard,
        val chosenColor: UnoColor? = null,
        val cardIndex: Int = -1,
    ) : UnoEvent
    data class Drew(val seat: Int, val count: Int, val penalty: Boolean = false) : UnoEvent
    data class Skipped(val seat: Int) : UnoEvent
    data object Reversed : UnoEvent
    data class UnoCalled(val seat: Int) : UnoEvent
    data class UnoRisk(val seat: Int) : UnoEvent
    data class UnoCaught(val catcher: Int, val target: Int, val penalty: Int) : UnoEvent
    data class WildColor(val seat: Int, val color: UnoColor) : UnoEvent
    /** +2 罚抽转给下家；total 是这条链累计的罚抽数。 */
    data class PenaltyStacked(val source: Int, val target: Int, val total: Int) : UnoEvent
    data class DrawFourPlayed(val source: Int, val target: Int, val total: Int = 4) : UnoEvent
    data class ChallengeResult(val source: Int, val target: Int, val success: Boolean) : UnoEvent
    data class RoundWon(val seat: Int) : UnoEvent

    /** No Mercy：任何抽牌牌（+2/+4/+6/+10/万能反转 +4）接进罚抽链。 */
    data class PenaltyPlayed(
        val source: Int,
        val target: Int,
        val total: Int,
        val value: Int,
    ) : UnoEvent

    data class SkippedEveryone(val seat: Int) : UnoEvent
    data class DiscardedAll(val seat: Int, val color: UnoColor, val count: Int) : UnoEvent

    data class HandsPassed(
        val seat: Int,
        val moves: List<HandMove> = emptyList(),
    ) : UnoEvent

    data class SwapPending(val seat: Int) : UnoEvent
    data class HandsSwapped(
        val source: Int,
        val target: Int,
        val moves: List<HandMove> = emptyList(),
    ) : UnoEvent
    data class RoulettePending(val seat: Int) : UnoEvent
    data class RouletteResult(val seat: Int, val color: UnoColor, val count: Int) : UnoEvent
    data class PlayerOut(val seat: Int) : UnoEvent

    fun toJson(): JSONObject = when (this) {
        is Played -> JSONObject()
            .put("e", "played")
            .put("seat", seat)
            .put("card", card.toJson())
            .also { if (chosenColor != null) it.put("color", chosenColor.name) }
            .also { if (cardIndex >= 0) it.put("index", cardIndex) }

        is Drew -> JSONObject()
            .put("e", "drew")
            .put("seat", seat)
            .put("count", count)
            .put("penalty", penalty)

        is Skipped -> JSONObject().put("e", "skipped").put("seat", seat)
        Reversed -> JSONObject().put("e", "reversed")
        is UnoCalled -> JSONObject().put("e", "unoCalled").put("seat", seat)
        is UnoRisk -> JSONObject().put("e", "unoRisk").put("seat", seat)
        is UnoCaught -> JSONObject()
            .put("e", "unoCaught")
            .put("catcher", catcher)
            .put("target", target)
            .put("penalty", penalty)

        is WildColor -> JSONObject().put("e", "wildColor").put("seat", seat).put("color", color.name)
        is PenaltyStacked -> JSONObject()
            .put("e", "penaltyStacked")
            .put("source", source)
            .put("target", target)
            .put("total", total)

        is DrawFourPlayed -> JSONObject()
            .put("e", "drawFour")
            .put("source", source)
            .put("target", target)
            .put("total", total)
        is ChallengeResult -> JSONObject()
            .put("e", "challenge")
            .put("source", source)
            .put("target", target)
            .put("success", success)

        is RoundWon -> JSONObject().put("e", "roundWon").put("seat", seat)
        is PenaltyPlayed -> JSONObject()
            .put("e", "penaltyPlayed")
            .put("source", source)
            .put("target", target)
            .put("total", total)
            .put("value", value)

        is SkippedEveryone -> JSONObject().put("e", "skippedEveryone").put("seat", seat)
        is DiscardedAll -> JSONObject()
            .put("e", "discardedAll")
            .put("seat", seat)
            .put("color", color.name)
            .put("count", count)

        is HandsPassed -> JSONObject()
            .put("e", "handsPassed")
            .put("seat", seat)
            .put("moves", movesToJson(moves))

        is SwapPending -> JSONObject().put("e", "swapPending").put("seat", seat)

        is HandsSwapped -> JSONObject()
            .put("e", "handsSwapped")
            .put("source", source)
            .put("target", target)
            .put("moves", movesToJson(moves))

        is RoulettePending -> JSONObject().put("e", "roulettePending").put("seat", seat)
        is RouletteResult -> JSONObject()
            .put("e", "rouletteResult")
            .put("seat", seat)
            .put("color", color.name)
            .put("count", count)

        is PlayerOut -> JSONObject().put("e", "playerOut").put("seat", seat)
    }

    companion object {
        fun fromJson(obj: JSONObject): UnoEvent? = when (obj.optString("e")) {
            "played" -> UnoEvent.Played(
                obj.optInt("seat"),
                UnoCard.fromJson(obj.optJSONObject("card") ?: JSONObject()),
                obj.optString("color").takeIf { it.isNotEmpty() }?.let(UnoColor::fromName),
                obj.optInt("index", -1),
            )

            "drew" -> UnoEvent.Drew(
                obj.optInt("seat"),
                obj.optInt("count", 1),
                obj.optBoolean("penalty"),
            )

            "skipped" -> UnoEvent.Skipped(obj.optInt("seat"))
            "reversed" -> UnoEvent.Reversed
            "unoCalled" -> UnoEvent.UnoCalled(obj.optInt("seat"))
            "unoRisk" -> UnoEvent.UnoRisk(obj.optInt("seat"))
            "unoCaught" -> UnoEvent.UnoCaught(
                obj.optInt("catcher"),
                obj.optInt("target"),
                obj.optInt("penalty", 2),
            )

            "wildColor" -> UnoEvent.WildColor(obj.optInt("seat"), UnoColor.fromName(obj.optString("color")))
            "penaltyStacked" -> UnoEvent.PenaltyStacked(
                obj.optInt("source"),
                obj.optInt("target"),
                obj.optInt("total", 2),
            )

            "drawFour" -> UnoEvent.DrawFourPlayed(
                obj.optInt("source"),
                obj.optInt("target"),
                obj.optInt("total", 4),
            )
            "challenge" -> UnoEvent.ChallengeResult(
                obj.optInt("source"),
                obj.optInt("target"),
                obj.optBoolean("success"),
            )

            "roundWon" -> UnoEvent.RoundWon(obj.optInt("seat"))
            "penaltyPlayed" -> UnoEvent.PenaltyPlayed(
                obj.optInt("source"),
                obj.optInt("target"),
                obj.optInt("total", 2),
                obj.optInt("value", 2),
            )

            "skippedEveryone" -> UnoEvent.SkippedEveryone(obj.optInt("seat"))
            "discardedAll" -> UnoEvent.DiscardedAll(
                obj.optInt("seat"),
                UnoColor.fromName(obj.optString("color")),
                obj.optInt("count"),
            )

            "handsPassed" -> UnoEvent.HandsPassed(
                obj.optInt("seat"),
                movesFromJson(obj.optJSONArray("moves")),
            )

            "swapPending" -> UnoEvent.SwapPending(obj.optInt("seat"))
            "handsSwapped" -> UnoEvent.HandsSwapped(
                obj.optInt("source"),
                obj.optInt("target"),
                movesFromJson(obj.optJSONArray("moves")),
            )
            "roulettePending" -> UnoEvent.RoulettePending(obj.optInt("seat"))
            "rouletteResult" -> UnoEvent.RouletteResult(
                obj.optInt("seat"),
                UnoColor.fromName(obj.optString("color")),
                obj.optInt("count"),
            )

            "playerOut" -> UnoEvent.PlayerOut(obj.optInt("seat"))
            else -> null
        }
    }
}

private fun movesToJson(moves: List<UnoEvent.HandMove>): JSONArray =
    JSONArray().apply {
        moves.forEach { move ->
            put(
                JSONObject()
                    .put("s", move.source)
                    .put("t", move.target)
                    .put("n", move.count),
            )
        }
    }

private fun movesFromJson(arr: JSONArray?): List<UnoEvent.HandMove> = buildList {
    if (arr == null) return@buildList
    for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        add(UnoEvent.HandMove(obj.optInt("s"), obj.optInt("t"), obj.optInt("n")))
    }
}

/**
 * 纯 Kotlin UNO 引擎。房主/单机是权威端；客人只接收脱敏快照。
 *
 * 关键规则：
 * - 出牌必须与当前颜色、数字或功能牌类型匹配；万能牌可随时出。
 * - 剩一张牌时必须先喊 UNO，否则别人可以抢喊，目标罚抽 2 张。
 * - 万能 +4 打出后先进入挑战窗口：目标接受则抽 4，挑战成功让出牌者抽 4，
 *   挑战失败则目标抽 6。挑战判定只使用出 +4 之前的手牌和颜色。
 * - 牌堆用完时保留弃牌堆顶牌，其余弃牌和淘汰玩家扣下的手牌洗回牌堆。
 */
class UnoEngine(
    val config: UnoConfig,
    seed: Long = System.nanoTime(),
) {
    val players: MutableList<UnoPlayer> = mutableListOf()
    val drawPile: MutableList<UnoCard> = mutableListOf()
    val discardPile: MutableList<UnoCard> = mutableListOf()
    /** 淘汰玩家扣下的手牌：牌堆摸空时和弃牌一起洗回牌堆（官方 No Mercy 规则）。 */
    internal val setAsidePile: MutableList<UnoCard> = mutableListOf()
    val events: MutableList<UnoEvent> = mutableListOf()

    var currentColor: UnoColor = UnoColor.RED
        private set
    var currentSeat: Int = 0
        private set
    var direction: Int = 1
        private set
    var phase: RoundPhase = RoundPhase.ROUND_OVER
        private set
    var roundNumber: Int = 0
        private set
    var winnerSeat: Int = -1
        private set
    var challenge: ChallengeState? = null
        private set
    var afterDrawSeat: Int = -1
        private set
    var afterDrawCardIndex: Int = -1
        private set
    /** >0 表示当前处在罚抽链里，currentSeat 必须出匹配的抽牌牌，或者摸走全部罚抽。 */
    var pendingDraw: Int = 0
        private set
    /** No Mercy 罚抽链里上一张抽牌牌的面值：只能接面值不小于它的抽牌牌。 */
    var pendingDrawValue: Int = 0
        private set
    /** No Mercy 出 7 后等待出牌者选择换牌对象；-1 表示没有待处理换牌。 */
    var pendingSwapSeat: Int = -1
        private set
    /** No Mercy 颜色轮盘：等待这个座位选择要翻出的颜色；-1 表示没有。 */
    var rouletteSeat: Int = -1
        private set
    var rouletteSourceSeat: Int = -1
        private set
    /** 每次进入 +4 挑战自增；UI/计时器用它区分新旧挑战。 */
    var challengeId: Int = 0
        private set

    val noMercy: Boolean get() = config.mode == GameMode.NO_MERCY

    private val rng = Random(seed)

    init {
        val count = config.playerCount.coerceIn(2, 12)
        repeat(count) { i ->
            players += UnoPlayer(
                seat = i,
                name = "Player ${i + 1}",
                avatar = if (i == 0) "🙂" else "🤖",
                isHuman = false,
            )
        }
    }

    val topCard: UnoCard? get() = discardPile.lastOrNull()
    val drawCount: Int get() = drawPile.size
    val discardCount: Int get() = discardPile.size
    val active: Boolean get() = phase == RoundPhase.PLAYING
    val currentPlayer: UnoPlayer? get() = players.getOrNull(currentSeat)

    fun nextSeat(from: Int, steps: Int = 1): Int {
        val n = players.size
        if (n == 0) return 0
        // 只剩一个未淘汰玩家时，所有“下一位”都指向他自己。
        if (players.count { !it.out } <= 1) return from
        var s = from
        repeat(steps) {
            var guard = 0
            do {
                s = ((s + direction) % n + n) % n
                guard++
            } while (players[s].out && guard <= n)
        }
        return s
    }

    fun startRound(): Boolean {
        if (players.size < 2) return false
        roundNumber++
        winnerSeat = -1
        challenge = null
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        pendingDraw = 0
        pendingDrawValue = 0
        pendingSwapSeat = -1
        rouletteSeat = -1
        rouletteSourceSeat = -1
        direction = 1
        phase = RoundPhase.PLAYING
        discardPile.clear()
        players.forEach {
            it.hand.clear()
            it.calledUno = false
            it.out = false
            it.outHand = emptyList()
        }
        drawPile.clear()
        setAsidePile.clear()
        drawPile += buildDeck(config.mode)
        drawPile.shuffle(rng)
        repeat(config.startingHand) {
            players.forEach { p -> drawOne(p) }
        }
        // 起始弃牌必须是数字牌；功能牌放回牌堆底部再抽。
        var first = drawOneCard() ?: return false
        var guard = 0
        while (first.type != UnoType.NUMBER && guard++ < drawPile.size + 8) {
            drawPile.add(0, first)
            first = drawOneCard() ?: break
        }
        discardPile += first
        currentColor = first.color
        currentSeat = (roundNumber - 1) % players.size
        events.clear()
        return true
    }

    /** 当前视角下自己的可出牌下标。 */
    fun playableIndices(seat: Int): Set<Int> {
        val p = players.getOrNull(seat) ?: return emptySet()
        if (pendingDraw > 0) {
            return p.hand.indices.filterTo(LinkedHashSet()) { i ->
                if (noMercy) {
                    isNoMercyPenaltyStackable(p.hand[i], topCard, currentColor, pendingDrawValue)
                } else {
                    isPenaltyCard(p.hand[i])
                }
            }
        }
        return playableIndices(p.hand, topCard, currentColor)
    }

    fun canPlay(seat: Int, card: UnoCard): Boolean =
        if (pendingDraw > 0) {
            if (noMercy) {
                isNoMercyPenaltyStackable(card, topCard, currentColor, pendingDrawValue)
            } else {
                isPenaltyCard(card)
            }
        } else {
            isCardPlayable(card, topCard, currentColor)
        }

    fun mustCallUnoBeforePlaying(seat: Int): Boolean {
        val p = players.getOrNull(seat) ?: return false
        return p.hand.size == 1 && !p.calledUno
    }

    fun playCard(seat: Int, cardIndex: Int, chosenColor: UnoColor? = null): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (pendingSwapSeat >= 0 || rouletteSeat >= 0) return ActionResult.fail(PlayError.CHOICE_PENDING)
        if (seat != currentSeat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        val p = players[seat]
        if (p.out) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        if (cardIndex !in p.hand.indices) return ActionResult.fail(PlayError.INVALID_CARD)
        if (afterDrawSeat == seat && cardIndex != afterDrawCardIndex) {
            return ActionResult.fail(PlayError.NOT_DRAWN_CARD)
        }
        val card = p.hand[cardIndex]
        if (!canPlay(seat, card)) return ActionResult.fail(PlayError.INVALID_CARD)
        if (mustCallUnoBeforePlaying(seat)) return ActionResult.fail(PlayError.MUST_CALL_UNO)
        // 颜色轮盘由下家选色，出牌者不需要先选。
        val needsChosenColor = card.isWild && card.type != UnoType.WILD_COLOR_ROULETTE
        if (needsChosenColor && (chosenColor == null || chosenColor.isWild)) {
            return ActionResult.fail(PlayError.NEED_COLOR)
        }

        val previousColor = currentColor
        p.hand.removeAt(cardIndex)
        discardPile += card
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        currentColor = when {
            card.type == UnoType.WILD_COLOR_ROULETTE -> currentColor
            card.isWild -> chosenColor!!
            else -> card.color
        }
        events += UnoEvent.Played(seat, card, chosenColor.takeIf { needsChosenColor }, cardIndex)
        if (needsChosenColor) events += UnoEvent.WildColor(seat, currentColor)

        if (p.hand.size == 1) {
            p.calledUno = false
            events += UnoEvent.UnoRisk(seat)
        }

        when (card.type) {
            UnoType.NUMBER -> {
                if (noMercy && p.hand.isNotEmpty()) {
                    when (card.number) {
                        // 0：所有未淘汰玩家把整手牌传给下家。
                        0 -> {
                            val moves = passHands()
                            events += UnoEvent.HandsPassed(seat, moves)
                            if (phase == RoundPhase.PLAYING) advanceAfter(seat)
                        }
                        // 7：出牌者选择一名玩家交换手牌；最后一张 7 直接获胜，不再换牌。
                        7 -> {
                            if (p.hand.isNotEmpty()) {
                                pendingSwapSeat = seat
                                currentSeat = seat
                                events += UnoEvent.SwapPending(seat)
                            }
                        }
                        else -> advanceAfter(seat)
                    }
                } else {
                    advanceAfter(seat)
                }
            }

            UnoType.WILD -> advanceAfter(seat)

            UnoType.SKIP -> {
                val skipped = nextSeat(seat)
                events += UnoEvent.Skipped(skipped)
                advanceAfter(seat, steps = 2)
            }

            UnoType.REVERSE -> {
                direction = -direction
                events += UnoEvent.Reversed
                // 只剩两名未淘汰玩家时，反转按“禁止”处理：对手被跳过，自己继续出牌。
                val twoActive = players.count { !it.out } == 2
                advanceAfter(seat, steps = if (twoActive) 2 else 1)
            }

            UnoType.DRAW_TWO -> {
                if (noMercy) {
                    raiseNoMercyPenalty(seat, card)
                } else {
                    // 叠牌：先不结算，把罚抽累计后交给下家决定接不接。
                    val target = nextSeat(seat)
                    pendingDraw += 2
                    events += UnoEvent.PenaltyStacked(seat, target, pendingDraw)
                    currentSeat = target
                    afterDrawSeat = -1
                    afterDrawCardIndex = -1
                }
            }

            UnoType.DRAW_FOUR,
            UnoType.WILD_DRAW_SIX,
            UnoType.WILD_DRAW_TEN,
            -> raiseNoMercyPenalty(seat, card)

            UnoType.WILD_REVERSE_DRAW_FOUR -> {
                direction = -direction
                events += UnoEvent.Reversed
                // 反转后新方向的下家接 +4；两人局时这个“下家”就是自己，
                // 仍可以用叠牌把罚抽再推回去。
                val twoActive = players.count { !it.out } == 2
                if (twoActive) {
                    pendingDraw += card.type.drawValue
                    pendingDrawValue = card.type.drawValue
                    currentSeat = seat
                    afterDrawSeat = -1
                    afterDrawCardIndex = -1
                    events += UnoEvent.PenaltyPlayed(seat, seat, pendingDraw, card.type.drawValue)
                } else {
                    raiseNoMercyPenalty(seat, card)
                }
            }

            UnoType.WILD_DRAW_FOUR -> {
                if (noMercy) {
                    raiseNoMercyPenalty(seat, card)
                } else {
                    // 经典 +4 结束罚抽链：下家只能接受（抽走累计罚抽）或挑战。
                    val target = nextSeat(seat)
                    val total = pendingDraw + 4
                    pendingDraw = 0
                    pendingDrawValue = 0
                    challenge = ChallengeState(
                        sourceSeat = seat,
                        targetSeat = target,
                        previousColor = previousColor,
                        chosenColor = currentColor,
                        sourceHadMatchingColor = p.hand.any { it.color == previousColor },
                        penalty = total,
                        createdAtMs = System.currentTimeMillis(),
                    )
                    challengeId++
                    currentSeat = target
                    events += UnoEvent.DrawFourPlayed(seat, target, total)
                }
            }

            UnoType.SKIP_EVERYONE -> {
                events += UnoEvent.SkippedEveryone(seat)
                currentSeat = seat
                afterDrawSeat = -1
                afterDrawCardIndex = -1
            }

            UnoType.DISCARD_ALL -> {
                if (p.hand.isNotEmpty()) discardAllOfColor(seat, card.color)
                advanceAfter(seat)
            }

            UnoType.WILD_COLOR_ROULETTE -> {
                if (p.hand.isNotEmpty()) {
                    val target = nextSeat(seat)
                    rouletteSourceSeat = seat
                    rouletteSeat = target
                    currentSeat = target
                    afterDrawSeat = -1
                    afterDrawCardIndex = -1
                    events += UnoEvent.RoulettePending(target)
                } else {
                    advanceAfter(seat)
                }
            }
        }

        // 打空手牌即胜；经典 +4 的最后一张要等挑战结算后再判。
        val waitForChallenge = !noMercy && card.type == UnoType.WILD_DRAW_FOUR
        if (phase == RoundPhase.PLAYING && p.hand.isEmpty() && !waitForChallenge) {
            declareRoundWin(seat)
        }
        return ActionResult.OK
    }

    private fun raiseNoMercyPenalty(seat: Int, card: UnoCard) {
        val target = nextSeat(seat)
        pendingDraw += card.type.drawValue
        pendingDrawValue = card.type.drawValue
        currentSeat = target
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        events += UnoEvent.PenaltyPlayed(seat, target, pendingDraw, card.type.drawValue)
    }

    private fun discardAllOfColor(seat: Int, color: UnoColor) {
        val p = players.getOrNull(seat) ?: return
        val sizeBefore = p.hand.size
        val matching = p.hand.filter { !it.isWild && it.color == color }
        if (matching.isEmpty()) return
        p.hand.removeAll(matching)
        // 同色牌压在弃同色牌下面，顶牌仍然是刚打出的 DISCARD_ALL。
        val top = discardPile.removeAt(discardPile.lastIndex)
        discardPile += matching
        discardPile += top
        p.calledUno = false
        // 出牌时手牌还是 1 张的话，上面已经发过 UnoRisk，别重复。
        if (sizeBefore > 1 && p.hand.size == 1) events += UnoEvent.UnoRisk(seat)
        events += UnoEvent.DiscardedAll(seat, color, matching.size)
    }

    /** 0 的效果：所有未淘汰玩家把整手牌传给当前方向的下一位。 */
    private fun passHands(): List<UnoEvent.HandMove> {
        val active = players.filter { !it.out }
        if (active.size < 2) return emptyList()
        val hands = active.map { it.hand.toMutableList() }
        val offset = if (direction > 0) 1 else active.size - 1
        val moves = active.mapIndexed { index, player ->
            val next = active[(index + offset) % active.size]
            UnoEvent.HandMove(player.seat, next.seat, hands[index].size)
        }
        active.forEach { it.calledUno = false }
        active.forEachIndexed { index, player ->
            val next = active[(index + offset) % active.size]
            next.hand.clear()
            next.hand += hands[index]
        }
        // 换牌后可能有人直接超过 25 张。
        active.forEach { checkMercy(it.seat) }
        active.filter { it.hand.size == 1 && !it.out }.forEach {
            if (!it.calledUno) events += UnoEvent.UnoRisk(it.seat)
        }
        return moves
    }

    fun drawCard(seat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (pendingSwapSeat >= 0 || rouletteSeat >= 0) return ActionResult.fail(PlayError.CHOICE_PENDING)
        if (seat != currentSeat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        if (players.getOrNull(seat)?.out == true) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        if (afterDrawSeat == seat) return ActionResult.fail(PlayError.ALREADY_DREW)
        if (pendingDraw > 0) {
            // 接不住罚抽：摸走整条链的罚抽并被跳过。
            // No Mercy 每摸一张就检查是否到 25 张，到了立刻淘汰并停止继续摸。
            val penalty = pendingDraw
            pendingDraw = 0
            pendingDrawValue = 0
            val outcome = drawCards(seat, penalty)
            if (outcome.drawn > 0) {
                events += UnoEvent.Drew(seat, outcome.drawn, penalty = true)
            }
            val eliminated = outcome.atLimit && checkMercy(seat)
            if (eliminated && phase == RoundPhase.ROUND_OVER) return ActionResult.OK
            advanceAfter(seat)
            return ActionResult.OK
        }
        if (noMercy) return drawUntilPlayable(seat)
        val p = players[seat]
        val card = drawOne(p) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        events += UnoEvent.Drew(seat, 1)
        if (isCardPlayable(card, topCard, currentColor)) {
            afterDrawSeat = seat
            afterDrawCardIndex = p.hand.lastIndex
        } else {
            advanceAfter(seat)
        }
        return ActionResult.OK
    }

    /** No Mercy：一直摸到能出的牌为止，并且必须打出这张牌。 */
    private fun drawUntilPlayable(seat: Int): ActionResult {
        val p = players[seat]
        var drawn = 0
        var playable: UnoCard? = null
        while (drawn < 500) {
            val card = drawOne(p) ?: break
            drawn++
            if (checkMercy(seat)) {
                events += UnoEvent.Drew(seat, drawn)
                if (phase != RoundPhase.ROUND_OVER) advanceAfter(seat)
                return ActionResult.OK
            }
            if (isCardPlayable(card, topCard, currentColor)) {
                playable = card
                break
            }
        }
        if (drawn > 0) events += UnoEvent.Drew(seat, drawn)
        if (playable != null) {
            afterDrawSeat = seat
            afterDrawCardIndex = p.hand.lastIndex
        } else {
            advanceAfter(seat)
        }
        return ActionResult.OK
    }

    /** 抽牌后选择不出刚抽到的那张。No Mercy 摸到能出的牌后必须打出。 */
    fun passAfterDraw(seat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (seat != currentSeat || afterDrawSeat != seat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        if (noMercy) return ActionResult.fail(PlayError.MUST_PLAY_DRAWN)
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        advanceAfter(seat)
        return ActionResult.OK
    }

    /**
     * No Mercy 出 7 后选择换牌对象：和目标的整手牌交换，然后轮到下一位。
     * 选择自己不算合法目标。
     */
    fun chooseSwapTarget(seat: Int, targetSeat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (pendingSwapSeat != seat) return ActionResult.fail(PlayError.CHOICE_PENDING)
        val source = players.getOrNull(seat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        val target = players.getOrNull(targetSeat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        if (targetSeat == seat || target.out) return ActionResult.fail(PlayError.INVALID_CARD)
        val sourceHand = source.hand.toMutableList()
        val sourceCount = source.hand.size
        val targetCount = target.hand.size
        source.hand.clear()
        source.hand += target.hand
        target.hand.clear()
        target.hand += sourceHand
        source.calledUno = false
        target.calledUno = false
        pendingSwapSeat = -1
        events += UnoEvent.HandsSwapped(
            seat,
            targetSeat,
            listOf(
                UnoEvent.HandMove(seat, targetSeat, sourceCount),
                UnoEvent.HandMove(targetSeat, seat, targetCount),
            ),
        )
        advanceAfter(seat)
        return ActionResult.OK
    }

    /** No Mercy 颜色轮盘：目标选色，然后从牌堆翻牌直到翻到该颜色。 */
    fun chooseRouletteColor(seat: Int, color: UnoColor): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (rouletteSeat != seat) return ActionResult.fail(PlayError.CHOICE_PENDING)
        if (color.isWild) return ActionResult.fail(PlayError.NEED_COLOR)
        val p = players.getOrNull(seat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        // 下家选的这个颜色也会成为后续出牌的颜色。
        currentColor = color
        var revealedCount = 0
        var guard = 0
        while (guard++ < 500) {
            val card = drawOneCard() ?: break
            p.hand += card
            revealedCount++
            // 每翻出一张就检查是否到 25 张，到了立刻停止继续翻牌。
            if (noMercy && p.hand.size >= 25) break
            // 万能牌不算翻到目标颜色。
            if (!card.isWild && card.color == color) break
        }
        if (p.hand.size != 1) p.calledUno = false
        rouletteSeat = -1
        rouletteSourceSeat = -1
        events += UnoEvent.WildColor(seat, color)
        events += UnoEvent.RouletteResult(seat, color, revealedCount)
        val eliminated = checkMercy(seat)
        if (eliminated && phase == RoundPhase.ROUND_OVER) return ActionResult.OK
        advanceAfter(seat)
        return ActionResult.OK
    }

    /** 当前是否有人在等待做出 7 换牌 / 颜色轮盘选择。 */
    fun choicePendingFor(seat: Int): Boolean = pendingSwapSeat == seat || rouletteSeat == seat

    /** 当前是否有人在等待选择换牌对象。 */
    fun swapTargetFor(seat: Int): Boolean = pendingSwapSeat == seat

    /** 自己剩一张牌时喊 UNO。 */
    fun declareUno(seat: Int): ActionResult {
        val p = players.getOrNull(seat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        if (!p.needsUnoCall) return ActionResult.fail(PlayError.INVALID_CARD)
        p.calledUno = true
        events += UnoEvent.UnoCalled(seat)
        return ActionResult.OK
    }

    /**
     * 抢在目标之前喊 UNO：目标剩一张且没喊，罚抽 2 张。
     * 目标是已经喊过或手牌数不是 1 时不做任何处罚（按钮此时也不会显示）。
     */
    fun catchUno(catcherSeat: Int, targetSeat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (catcherSeat == targetSeat) return declareUno(targetSeat)
        val target = players.getOrNull(targetSeat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        if (!target.needsUnoCall) return ActionResult.fail(PlayError.INVALID_CARD)
        val outcome = drawCards(target.seat, 2)
        if (outcome.atLimit) checkMercy(target.seat)
        target.calledUno = false
        events += UnoEvent.UnoCaught(catcherSeat, targetSeat, 2)
        return ActionResult.OK
    }

    /** 抢喊窗口结束后自动标记为安全，避免界面一直挂着按钮。 */
    fun markUnoSafe(seat: Int) {
        val p = players.getOrNull(seat) ?: return
        if (p.needsUnoCall) p.calledUno = true
    }

    fun respondChallenge(bySeat: Int, challengeIt: Boolean): ActionResult {
        val c = challenge ?: return ActionResult.fail(PlayError.INVALID_CARD)
        if (bySeat != c.targetSeat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        val source = players.getOrNull(c.sourceSeat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        val target = players.getOrNull(c.targetSeat) ?: return ActionResult.fail(PlayError.INVALID_CARD)
        challenge = null

        if (!challengeIt) {
            // 接受 +4：目标抽走累计罚抽并跳过。
            val outcome = drawCards(target.seat, c.penalty)
            if (outcome.drawn > 0) {
                events += UnoEvent.Drew(target.seat, outcome.drawn, penalty = true)
            }
            if (outcome.atLimit) checkMercy(target.seat)
            currentColor = c.chosenColor
            if (source.hand.isEmpty()) {
                declareRoundWin(source.seat)
            } else {
                currentSeat = nextSeat(target.seat)
                afterDrawSeat = -1
            }
            return ActionResult.OK
        }

        if (c.sourceHadMatchingColor) {
            // 挑战成功：出 +4 的人抽走整条链的罚抽，目标正常出牌，桌面颜色回到出牌前。
            val outcome = drawCards(source.seat, c.penalty)
            if (outcome.drawn > 0) {
                events += UnoEvent.Drew(source.seat, outcome.drawn, penalty = true)
            }
            if (outcome.atLimit) checkMercy(source.seat)
            currentColor = c.previousColor
            events += UnoEvent.ChallengeResult(c.sourceSeat, c.targetSeat, success = true)
            currentSeat = target.seat
            afterDrawSeat = -1
        } else {
            // 挑战失败：目标抽走累计罚抽 + 2 并跳过。
            val failedPenalty = c.penalty + 2
            val outcome = drawCards(target.seat, failedPenalty)
            if (outcome.drawn > 0) {
                events += UnoEvent.Drew(target.seat, outcome.drawn, penalty = true)
            }
            if (outcome.atLimit) checkMercy(target.seat)
            currentColor = c.chosenColor
            events += UnoEvent.ChallengeResult(c.sourceSeat, c.targetSeat, success = false)
            if (source.hand.isEmpty()) {
                declareRoundWin(source.seat)
            } else {
                currentSeat = nextSeat(target.seat)
                afterDrawSeat = -1
            }
        }
        return ActionResult.OK
    }

    /** 挑战超时：按接受 +4 处理（对目标最保守）。 */
    fun resolveChallengeTimeout(): ActionResult {
        val c = challenge ?: return ActionResult.fail(PlayError.INVALID_CARD)
        return respondChallenge(c.targetSeat, challengeIt = false)
    }

    /** 当前是否应该由某个座位响应 +4。 */
    fun challengeTargetSeat(): Int? = challenge?.targetSeat

    // ---------- 调试构建专用（真机检查 UI 用，正常流程不调用） ----------

    fun debugGiveOneCard(seat: Int): Boolean {
        val p = players.getOrNull(seat) ?: return false
        if (phase != RoundPhase.PLAYING) return false
        p.hand.clear()
        p.hand += UnoCard(currentColor, UnoType.NUMBER, 1)
        p.calledUno = false
        return true
    }

    /** 调试：把手牌补到指定张数，检查手牌堆叠与横向滑动。 */
    fun debugFillHand(seat: Int, total: Int = 18): Boolean {
        val p = players.getOrNull(seat) ?: return false
        if (phase != RoundPhase.PLAYING) return false
        val types = listOf(
            UnoType.NUMBER,
            UnoType.NUMBER,
            UnoType.SKIP,
            UnoType.REVERSE,
            UnoType.DRAW_TWO,
            UnoType.NUMBER,
            UnoType.WILD,
            UnoType.WILD_DRAW_FOUR,
        )
        val colors = UnoColor.playableColors
        p.hand.clear()
        repeat(total.coerceIn(1, 30)) { i ->
            val type = types[i % types.size]
            val color = if (type.isWild) UnoColor.WILD else colors[i % colors.size]
            p.hand += if (type == UnoType.NUMBER) {
                UnoCard(color, type, (i % 9) + 1)
            } else {
                UnoCard(color, type)
            }
        }
        p.calledUno = false
        return true
    }

    fun debugForceDrawFourChallenge(targetSeat: Int = 0, sourceHadMatchingColor: Boolean = true): Boolean {
        // No Mercy 的 +4 只是罚抽牌，没有挑战环节。
        if (noMercy) return false
        if (players.size < 2) return false
        if (phase != RoundPhase.PLAYING) return false
        val source = players.firstOrNull { it.seat != targetSeat } ?: return false
        challengeId++
        challenge = ChallengeState(
            sourceSeat = source.seat,
            targetSeat = targetSeat,
            previousColor = currentColor,
            chosenColor = currentColor,
            sourceHadMatchingColor = sourceHadMatchingColor,
            penalty = 4,
            createdAtMs = System.currentTimeMillis(),
        )
        currentSeat = targetSeat
        return true
    }

    /** 调试：把累计罚抽直接压到指定座位，用来检查叠牌 UI。 */
    fun debugForcePenalty(targetSeat: Int = 0, total: Int = 2): Boolean {
        if (phase != RoundPhase.PLAYING) return false
        if (targetSeat !in players.indices) return false
        pendingDraw = total.coerceAtLeast(2)
        pendingDrawValue = if (noMercy) 2 else 0
        currentSeat = targetSeat
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        return true
    }

    fun debugGiveWildCards(seat: Int): Boolean {
        val p = players.getOrNull(seat) ?: return false
        if (phase != RoundPhase.PLAYING) return false
        p.hand.clear()
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD)
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR)
        p.calledUno = false
        return true
    }

    /** 仅 debug：把 No Mercy 的新牌各发一张，检查牌面与符号。 */
    fun debugGiveNoMercyCards(seat: Int): Boolean {
        val p = players.getOrNull(seat) ?: return false
        if (!noMercy || phase != RoundPhase.PLAYING) return false
        p.hand.clear()
        val colors = UnoColor.playableColors
        colors.forEach { color ->
            p.hand += UnoCard(color, UnoType.DRAW_FOUR)
        }
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR)
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_SIX)
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_TEN)
        p.hand += UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE)
        p.hand += UnoCard(colors.first(), UnoType.SKIP_EVERYONE)
        // 末尾额外放三张牌，方便完整检查弃同色、禁止和跳过所有人的牌面。
        p.hand += UnoCard(colors.first(), UnoType.DISCARD_ALL)
        p.hand += UnoCard(colors.first(), UnoType.SKIP)
        p.hand += UnoCard(colors.first(), UnoType.SKIP_EVERYONE)
        // 7 / 0 的特殊角标也要能直接检查。
        p.hand += UnoCard(colors[0], UnoType.NUMBER, 7)
        p.hand += UnoCard(colors[1], UnoType.NUMBER, 0)
        p.hand += UnoCard(colors[2], UnoType.NUMBER, 7)
        p.hand += UnoCard(colors[3], UnoType.NUMBER, 0)
        p.calledUno = false
        return true
    }

    /** 仅 debug：把牌堆削减到指定张数，检查摸空回洗的动画和牌堆数。 */
    fun debugTrimDrawPile(keep: Int): Boolean {
        if (phase != RoundPhase.PLAYING) return false
        if (keep < 0 || keep > drawPile.size) return false
        while (drawPile.size > keep) drawPile.removeAt(drawPile.lastIndex)
        return true
    }

    /** 仅 debug：直接淘汰某个座位，检查头像上的淘汰标记。 */
    fun debugEliminate(seat: Int): Boolean {
        if (phase != RoundPhase.PLAYING) return false
        val p = players.getOrNull(seat) ?: return false
        if (p.out) return false
        p.out = true
        p.outHand = p.hand.toList()
        setAsidePile += p.hand
        p.hand.clear()
        p.calledUno = false
        events += UnoEvent.PlayerOut(seat)
        return true
    }

    /** 仅 debug：直接播一次 0 传牌。 */
    fun debugForcePass(seat: Int = 0): Boolean {
        if (!noMercy || phase != RoundPhase.PLAYING) return false
        if (players.getOrNull(seat) == null) return false
        val moves = passHands()
        if (moves.isEmpty()) return false
        events += UnoEvent.HandsPassed(seat, moves)
        return true
    }

    /** 仅 debug：直接进入 7 换牌选择。 */
    fun debugForceSwap(seat: Int = 0): Boolean {
        if (!noMercy || phase != RoundPhase.PLAYING) return false
        if (players.getOrNull(seat) == null) return false
        pendingSwapSeat = seat
        rouletteSeat = -1
        rouletteSourceSeat = -1
        currentSeat = seat
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        return true
    }

    /** 仅 debug：直接进入颜色轮盘选择。 */
    fun debugForceRoulette(seat: Int = 0): Boolean {
        if (!noMercy || phase != RoundPhase.PLAYING) return false
        if (players.getOrNull(seat) == null) return false
        val source = players.firstOrNull { it.seat != seat }?.seat ?: seat
        rouletteSeat = seat
        rouletteSourceSeat = source
        pendingSwapSeat = -1
        currentSeat = seat
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        return true
    }

    fun debugFinishRound(winnerSeat: Int = 0): Boolean {
        if (phase != RoundPhase.PLAYING) return false
        if (winnerSeat !in players.indices) return false
        declareRoundWin(winnerSeat)
        return true
    }

    private fun advanceAfter(from: Int, steps: Int = 1) {
        currentSeat = nextSeat(from, steps)
        afterDrawSeat = -1
        afterDrawCardIndex = -1
    }

    private fun declareRoundWin(seat: Int) {
        phase = RoundPhase.ROUND_OVER
        winnerSeat = seat
        challenge = null
        pendingDraw = 0
        pendingDrawValue = 0
        pendingSwapSeat = -1
        rouletteSeat = -1
        rouletteSourceSeat = -1
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        players.getOrNull(seat)?.roundWins = (players.getOrNull(seat)?.roundWins ?: 0) + 1
        events += UnoEvent.RoundWon(seat)
    }

    private data class DrawOutcome(val drawn: Int, val atLimit: Boolean)

    /**
     * 逐张摸牌；No Mercy 下每摸一张就检查是否到 25 张，到 25 张立即停止，
     * 不再继续摸剩下的牌。drawn 是实际摸到的张数，调用方用它发 Drew 事件。
     */
    private fun drawCards(seat: Int, count: Int): DrawOutcome {
        val p = players.getOrNull(seat) ?: return DrawOutcome(0, false)
        var drawn = 0
        var atLimit = false
        for (i in 0 until count) {
            drawOne(p) ?: break
            drawn++
            if (noMercy && p.hand.size >= 25) {
                atLimit = true
                break
            }
        }
        if (p.hand.size != 1) p.calledUno = false
        return DrawOutcome(drawn, atLimit)
    }

    /**
     * No Mercy：手牌达到 25 张立即淘汰，剩下的牌移出本局。
     * 只剩一名玩家时直接获胜。
     */
    private fun checkMercy(seat: Int): Boolean {
        if (!noMercy) return false
        val p = players.getOrNull(seat) ?: return false
        if (p.out || p.hand.size < 25) return false
        p.out = true
        p.outHand = p.hand.toList()
        setAsidePile += p.hand
        p.hand.clear()
        p.calledUno = false
        events += UnoEvent.PlayerOut(seat)
        val active = players.filter { !it.out }
        if (active.size <= 1) {
            declareRoundWin(active.firstOrNull()?.seat ?: seat)
            return true
        }
        if (currentSeat == seat) currentSeat = nextSeat(seat)
        return true
    }

    private fun drawOne(p: UnoPlayer): UnoCard? {
        val card = drawOneCard() ?: return null
        p.hand += card
        return card
    }

    private fun drawOneCard(): UnoCard? {
        if (drawPile.isEmpty()) reshuffleDiscardIntoDraw()
        if (drawPile.isEmpty()) return null
        return drawPile.removeAt(drawPile.lastIndex)
    }

    /**
     * 牌堆摸空：保留弃牌堆顶牌，其余弃牌和淘汰玩家扣下的手牌一起洗回牌堆。
     * 只有顶牌且没有扣牌时确实无牌可摸，由调用方处理拿不到牌的情况。
     */
    internal fun reshuffleDiscardIntoDraw() {
        val top = discardPile.removeLastOrNull()
        val recycled = (discardPile + setAsidePile).toMutableList()
        discardPile.clear()
        setAsidePile.clear()
        if (top != null) discardPile += top
        if (recycled.isEmpty()) return
        recycled.shuffle(rng)
        drawPile += recycled
    }

    // ---------- 网络快照 ----------

    /**
     * 给某个视角的脱敏快照：只带自己的手牌，其他人只带张数，牌堆内容不下发。
     * 挑战里 sourceHadMatchingColor 永远不下发（判定结果由房主结算）。
     */
    fun snapshot(
        viewerSeat: Int,
        eventLimit: Int = 40,
        catchableSeats: Set<Int>? = null,
        /** 房主算出的当前回合剩余毫秒；-1 表示当前不显示倒计时。 */
        turnRemainingMs: Long = -1L,
    ): JSONObject {
        val playerArray = JSONArray()
        players.forEach { p ->
            val obj = JSONObject()
                .put("seat", p.seat)
                .put("name", p.name)
                .put("avatar", p.avatar)
                .put("isHuman", p.isHuman)
                .put("count", p.cardCount)
                .put("calledUno", p.calledUno)
                .put("roundWins", p.roundWins)
                .put("connected", p.connected)
                .put("out", p.out)
                // 房主可以用 catchableSeats 把「头像变红可抢喊」推迟 100ms；
                // 不传时保持旧行为，方便单元测试和离线调试。
                // 仍然要求 needsUnoCall：已喊过 / 已罚抽 / 手牌数变化后立刻失效。
                .put(
                    "catchable",
                    (catchableSeats?.contains(p.seat) ?: p.needsUnoCall) && p.needsUnoCall,
                )
            if (p.seat == viewerSeat) {
                val hand = JSONArray()
                p.hand.forEach { hand.put(it.toJson()) }
                obj.put("hand", hand)
                // 淘汰后手牌已经扣进 setAsidePile，只给本人留一份快照，
                // 让逐张摸牌的动画还能继续把牌补进大手牌。
                val outHand = JSONArray()
                if (p.out) p.outHand.forEach { outHand.put(it.toJson()) }
                obj.put("outHand", outHand)
                // 挑战 / 7 换牌 / 颜色轮盘 / 回合结束时所有手牌都不可出，不把可出牌下发给 UI。
                val handLocked = challenge != null || pendingSwapSeat >= 0 || rouletteSeat >= 0 ||
                    phase != RoundPhase.PLAYING
                val playable = if (handLocked) emptyList() else playableIndices(p.seat).toList()
                obj.put("playable", JSONArray(playable))
            }
            playerArray.put(obj)
        }
        val eventArray = JSONArray()
        events.takeLast(eventLimit.coerceAtLeast(0)).forEach { eventArray.put(it.toJson()) }
        val c = challenge
        val challengeJson = c?.let {
            JSONObject()
                .put("source", it.sourceSeat)
                .put("target", it.targetSeat)
                .put("previousColor", it.previousColor.name)
                .put("chosenColor", it.chosenColor.name)
                .put("penalty", it.penalty)
        }
        return JSONObject()
            .put("round", roundNumber)
            .put("phase", phase.name)
            .put("currentSeat", currentSeat)
            .put("direction", direction)
            .put("currentColor", currentColor.name)
            .put("winnerSeat", winnerSeat)
            .put("afterDrawSeat", afterDrawSeat)
            .put("afterDrawCardIndex", afterDrawCardIndex)
            .put("pendingDraw", pendingDraw)
            .put("pendingDrawValue", pendingDrawValue)
            .put("pendingSwapSeat", pendingSwapSeat)
            .put("rouletteSeat", rouletteSeat)
            .put("rouletteSourceSeat", rouletteSourceSeat)
            .put("top", topCard?.toJson() ?: JSONObject())
            // 上一张弃牌：客人播“飞向中央”的出牌动画时用它当桌面上的当前牌，
            // 否则新顶牌要先藏起来（避免目的地提前出现同一张牌），桌面会出现空白。
            .put("prevTop", discardPile.getOrNull(discardPile.size - 2)?.toJson() ?: JSONObject())
            .put("drawCount", drawCount)
            .put("discardCount", discardCount)
            .put("turnRemainingMs", turnRemainingMs)
            .put("players", playerArray)
            .put("events", eventArray)
            .put("eventTotal", events.size)
            .put("config", JSONObject()
                .put("playerCount", players.size)
                .put("startingHand", config.startingHand)
                .put("difficulty", config.difficulty.name)
                .put("turnSeconds", config.turnSeconds)
                .put("mode", config.mode.name))
            .put("challenge", challengeJson ?: JSONObject.NULL)
            .put("challengeId", challengeId)
    }

    /** 引擎自己看的状态（房主本地 UI 使用，包含自己的牌和真实牌堆）。 */
    fun localSnapshot(playerSeat: Int): JSONObject = snapshot(playerSeat)
}
