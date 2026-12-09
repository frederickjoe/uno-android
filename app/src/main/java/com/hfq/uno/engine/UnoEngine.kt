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
            else -> null
        }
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
 * - 牌堆用完时把弃牌堆除顶牌外洗回牌堆。
 */
class UnoEngine(
    val config: UnoConfig,
    seed: Long = System.nanoTime(),
) {
    val players: MutableList<UnoPlayer> = mutableListOf()
    val drawPile: MutableList<UnoCard> = mutableListOf()
    val discardPile: MutableList<UnoCard> = mutableListOf()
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
    /** >0 表示当前处在罚抽链里，currentSeat 必须出 +2/+4 接，或者摸走全部罚抽。 */
    var pendingDraw: Int = 0
        private set
    /** 每次进入 +4 挑战自增；UI/计时器用它区分新旧挑战。 */
    var challengeId: Int = 0
        private set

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
        var s = from
        repeat(steps) { s = ((s + direction) % n + n) % n }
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
        direction = 1
        phase = RoundPhase.PLAYING
        discardPile.clear()
        players.forEach {
            it.hand.clear()
            it.calledUno = false
        }
        drawPile.clear()
        drawPile += buildUnoDeck()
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
            return p.hand.indices.filterTo(LinkedHashSet()) { isPenaltyCard(p.hand[it]) }
        }
        return playableIndices(p.hand, topCard, currentColor)
    }

    fun canPlay(seat: Int, card: UnoCard): Boolean =
        if (pendingDraw > 0) isPenaltyCard(card) else isCardPlayable(card, topCard, currentColor)

    fun mustCallUnoBeforePlaying(seat: Int): Boolean {
        val p = players.getOrNull(seat) ?: return false
        return p.hand.size == 1 && !p.calledUno
    }

    fun playCard(seat: Int, cardIndex: Int, chosenColor: UnoColor? = null): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (seat != currentSeat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        val p = players[seat]
        if (cardIndex !in p.hand.indices) return ActionResult.fail(PlayError.INVALID_CARD)
        if (afterDrawSeat == seat && cardIndex != afterDrawCardIndex) {
            return ActionResult.fail(PlayError.NOT_DRAWN_CARD)
        }
        val card = p.hand[cardIndex]
        if (!canPlay(seat, card)) return ActionResult.fail(PlayError.INVALID_CARD)
        if (mustCallUnoBeforePlaying(seat)) return ActionResult.fail(PlayError.MUST_CALL_UNO)
        if (card.isWild && (chosenColor == null || chosenColor.isWild)) {
            return ActionResult.fail(PlayError.NEED_COLOR)
        }

        val previousColor = currentColor
        p.hand.removeAt(cardIndex)
        discardPile += card
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        currentColor = if (card.isWild) chosenColor!! else card.color
        events += UnoEvent.Played(seat, card, chosenColor.takeIf { card.isWild }, cardIndex)
        if (card.isWild) events += UnoEvent.WildColor(seat, currentColor)

        if (p.hand.size == 1) {
            p.calledUno = false
            events += UnoEvent.UnoRisk(seat)
        }

        when (card.type) {
            UnoType.NUMBER -> advanceAfter(seat)
            UnoType.WILD -> advanceAfter(seat)
            UnoType.SKIP -> {
                val skipped = nextSeat(seat)
                events += UnoEvent.Skipped(skipped)
                advanceAfter(seat, steps = 2)
            }

            UnoType.REVERSE -> {
                direction = -direction
                events += UnoEvent.Reversed
                // 两人局的反转按“禁止”处理：对手被跳过，自己继续出牌。
                advanceAfter(seat, steps = if (players.size == 2) 2 else 1)
            }

            UnoType.DRAW_TWO -> {
                // 叠牌：先不结算，把罚抽累计后交给下家决定接不接。
                val target = nextSeat(seat)
                pendingDraw += 2
                events += UnoEvent.PenaltyStacked(seat, target, pendingDraw)
                currentSeat = target
                afterDrawSeat = -1
                afterDrawCardIndex = -1
            }

            UnoType.WILD_DRAW_FOUR -> {
                // +4 结束罚抽链：下家只能接受（抽走累计罚抽）或挑战。
                val target = nextSeat(seat)
                val total = pendingDraw + 4
                pendingDraw = 0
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

        // 普通牌打空手牌即胜；+4 的最后一张必须等挑战结算后再判。
        if (card.type != UnoType.WILD_DRAW_FOUR && p.hand.isEmpty()) {
            declareRoundWin(seat)
        }
        return ActionResult.OK
    }

    fun drawCard(seat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (seat != currentSeat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        if (afterDrawSeat == seat) return ActionResult.fail(PlayError.ALREADY_DREW)
        if (pendingDraw > 0) {
            // 接不住罚抽：摸走整条链的罚抽并被跳过。
            val penalty = pendingDraw
            pendingDraw = 0
            drawCards(seat, penalty, penalty = true)
            events += UnoEvent.Drew(seat, penalty, penalty = true)
            advanceAfter(seat)
            return ActionResult.OK
        }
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

    /** 抽牌后选择不出刚抽到的那张。 */
    fun passAfterDraw(seat: Int): ActionResult {
        if (phase != RoundPhase.PLAYING) return ActionResult.fail(PlayError.ROUND_OVER)
        if (challenge != null) return ActionResult.fail(PlayError.CHALLENGE_PENDING)
        if (seat != currentSeat || afterDrawSeat != seat) return ActionResult.fail(PlayError.NOT_YOUR_TURN)
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        advanceAfter(seat)
        return ActionResult.OK
    }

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
        drawCards(target.seat, 2, penalty = true)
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
            drawCards(target.seat, c.penalty, penalty = true)
            events += UnoEvent.Drew(target.seat, c.penalty, penalty = true)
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
            drawCards(source.seat, c.penalty, penalty = true)
            events += UnoEvent.Drew(source.seat, c.penalty, penalty = true)
            currentColor = c.previousColor
            events += UnoEvent.ChallengeResult(c.sourceSeat, c.targetSeat, success = true)
            currentSeat = target.seat
            afterDrawSeat = -1
        } else {
            // 挑战失败：目标抽走累计罚抽 + 2 并跳过。
            val failedPenalty = c.penalty + 2
            drawCards(target.seat, failedPenalty, penalty = true)
            events += UnoEvent.Drew(target.seat, failedPenalty, penalty = true)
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
        afterDrawSeat = -1
        afterDrawCardIndex = -1
        players.getOrNull(seat)?.roundWins = (players.getOrNull(seat)?.roundWins ?: 0) + 1
        events += UnoEvent.RoundWon(seat)
    }

    private fun drawCards(seat: Int, count: Int, penalty: Boolean) {
        val p = players.getOrNull(seat) ?: return
        repeat(count) { drawOne(p) }
        if (p.hand.size != 1) p.calledUno = false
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

    private fun reshuffleDiscardIntoDraw() {
        if (discardPile.size <= 1) return
        val top = discardPile.removeAt(discardPile.lastIndex)
        val recycled = discardPile.toMutableList()
        discardPile.clear()
        discardPile += top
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
                obj.put("playable", JSONArray(playableIndices(p.seat).toList()))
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
            .put("top", topCard?.toJson() ?: JSONObject())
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
                .put("turnSeconds", config.turnSeconds))
            .put("challenge", challengeJson ?: JSONObject.NULL)
            .put("challengeId", challengeId)
    }

    /** 引擎自己看的状态（房主本地 UI 使用，包含自己的牌和真实牌堆）。 */
    fun localSnapshot(playerSeat: Int): JSONObject = snapshot(playerSeat)
}
