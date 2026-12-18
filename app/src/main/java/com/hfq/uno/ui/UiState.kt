package com.hfq.uno.ui

import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.isCardPlayable
import com.hfq.uno.engine.isPenaltyCard
import org.json.JSONArray
import org.json.JSONObject

enum class Screen { LOBBY, GAME }

data class PlayerUi(
    val seat: Int,
    val name: String,
    val avatar: String,
    val isHuman: Boolean,
    val cardCount: Int,
    val calledUno: Boolean,
    val roundWins: Int,
    val connected: Boolean,
    val isMe: Boolean,
    val isTurn: Boolean,
    val lastPlayed: UnoCard? = null,
    /** 联机时由房主控制：头像变红、允许别人抢喊的时间点。 */
    val catchable: Boolean = false,
    /** No Mercy：25 张手牌被淘汰。 */
    val out: Boolean = false,
) {
    val needsUnoCall: Boolean get() = cardCount == 1 && !calledUno && !out
    val isBot: Boolean get() = !isHuman
}

data class ChallengeUi(
    val sourceSeat: Int,
    val targetSeat: Int,
    val sourceName: String,
    val targetName: String,
    val previousColor: UnoColor,
    val chosenColor: UnoColor,
    val penalty: Int = 4,
)

/**
 * 牌桌中央牌堆下方状态文字 + 最新一行日志的显示快照。
 * 动画播放期间沿用上一帧快照，整段动画播完才切到最新快照，
 * 避免飞牌还在空中时文字和日志已经提前变成下一回合。
 */
data class TableTextUi(
    val mySeat: Int = 0,
    val currentSeat: Int = 0,
    val challenge: ChallengeUi? = null,
    val roundOver: Boolean = false,
    val pendingDraw: Int = 0,
    val pendingDrawValue: Int = 0,
    val noMercy: Boolean = false,
    val rouletteSeat: Int = -1,
    val pendingSwapSeat: Int = -1,
    val afterDrawSeat: Int = -1,
    val isMyTurn: Boolean = false,
    val hasChoicePending: Boolean = false,
    val mustPlayDrawn: Boolean = false,
    val logLine: String? = null,
) {
    companion object {
        fun from(ui: GameUi): TableTextUi = TableTextUi(
            mySeat = ui.mySeat,
            currentSeat = ui.currentSeat,
            challenge = ui.challenge,
            roundOver = ui.roundOver,
            pendingDraw = ui.pendingDraw,
            pendingDrawValue = ui.pendingDrawValue,
            noMercy = ui.noMercy,
            rouletteSeat = ui.rouletteSeat,
            pendingSwapSeat = ui.pendingSwapSeat,
            afterDrawSeat = ui.afterDrawSeat,
            isMyTurn = ui.isMyTurn,
            hasChoicePending = ui.hasChoicePending,
            mustPlayDrawn = ui.mustPlayDrawn,
            logLine = ui.log.lastOrNull(),
        )
    }
}

data class GameUi(
    val screen: Screen = Screen.LOBBY,
    val config: UnoConfig = UnoConfig(),
    val players: List<PlayerUi> = emptyList(),
    val mySeat: Int = 0,
    val myHand: List<UnoCard> = emptyList(),
    /** No Mercy 淘汰时被扣下的整手牌；只给本人，用于摸牌动画期间补齐大手牌。 */
    val outHand: List<UnoCard> = emptyList(),
    val topCard: UnoCard? = null,
    /** 顶牌下面那张弃牌：客人播出牌动画时当桌面当前牌，避免新顶牌先藏起来后桌面空白。 */
    val previousTopCard: UnoCard? = null,
    val currentColor: UnoColor = UnoColor.RED,
    val currentSeat: Int = 0,
    val direction: Int = 1,
    val drawPileCount: Int = 0,
    val discardCount: Int = 0,
    val playableIndices: Set<Int> = emptySet(),
    val afterDrawSeat: Int = -1,
    val afterDrawCardIndex: Int = -1,
    val pendingDraw: Int = 0,
    /** No Mercy 罚抽链上一张抽牌牌的面值。 */
    val pendingDrawValue: Int = 0,
    /** No Mercy 出 7 后等待换牌对象的座位；-1 表示没有。 */
    val pendingSwapSeat: Int = -1,
    /** No Mercy 颜色轮盘等待选择的座位；-1 表示没有。 */
    val rouletteSeat: Int = -1,
    val rouletteSourceSeat: Int = -1,
    val challenge: ChallengeUi? = null,
    /** 联机当前回合剩余毫秒；-1 表示不显示倒计时。 */
    val turnRemainingMs: Long = -1L,
    val roundNumber: Int = 0,
    val roundOver: Boolean = false,
    val winnerSeat: Int = -1,
    val rawEvents: List<UnoEvent> = emptyList(),
    /** 引擎历史事件总数；增量取 [rawEvents] 尾部新增事件用。 */
    val eventTotal: Int = 0,
    val log: List<String> = emptyList(),
    /** 牌堆下方状态文字/最新日志的动画冻结快照。 */
    val tableText: TableTextUi = TableTextUi(),
    val multiplayer: Boolean = false,
    val guest: Boolean = false,
    val animating: Boolean = false,
    /** 同时播放的飞行波次；0 传牌时所有玩家的迷你手牌一起飞。 */
    val flights: List<CardFlightUi> = emptyList(),
    val toast: String? = null,
    /** 每次有人喊 UNO 自增，用于触发全屏特效。 */
    val unoBurstId: Long = 0L,
    /** 喊 UNO 的座位，特效从这个位置飞向桌子中心。 */
    val unoBurstSeat: Int = -1,
    /** true 表示这次特效是“抢喊 UNO”，文字和配色不同。 */
    val unoBurstCatch: Boolean = false,
    /**
     * 自己需要喊 UNO（快照原始状态：count==1 && !calledUno && !out）。
     * 中央按钮必须用它，不能读 players 里的 cardCount——那个值在摸牌动画期间
     * 被逐张调整过，被抢喊/罚抽后显示张数经过 1 时按钮会闪现甚至卡住。
     */
    val myUnoRequired: Boolean = false,
) {
    val myPlayer: PlayerUi? get() = players.firstOrNull { it.seat == mySeat }
    val noMercy: Boolean get() = config.mode == com.hfq.uno.engine.GameMode.NO_MERCY
    /** 自己正在做 7 换牌 / 颜色轮盘选择，这期间不能出牌。 */
    val hasChoicePending: Boolean get() = pendingSwapSeat == mySeat || rouletteSeat == mySeat
    val isMyTurn: Boolean
        get() = currentSeat == mySeat && !roundOver && challenge == null && !hasChoicePending
    val needsMyUnoCall: Boolean get() = myUnoRequired && !roundOver
    val canDraw: Boolean get() = isMyTurn && afterDrawSeat != mySeat && !animating
    /** 当前玩家需要接住的累计罚抽。 */
    val penaltyPending: Boolean get() = pendingDraw > 0
    /** No Mercy 摸到能出的牌后必须打出。 */
    val mustPlayDrawn: Boolean get() = noMercy && isMyTurn && afterDrawSeat == mySeat
    val canPass: Boolean get() = !noMercy && isMyTurn && afterDrawSeat == mySeat && !animating
    val canRespondChallenge: Boolean get() = challenge?.targetSeat == mySeat && !roundOver && !animating
    val winnerName: String get() = players.firstOrNull { it.seat == winnerSeat }?.name.orEmpty()
    val opponentPlayers: List<PlayerUi>
        get() = players.filter { it.seat != mySeat }
}

/** 把房主下发的脱敏快照映射成界面状态；客人端不需要本地引擎。 */
fun gameUiFromSnapshot(
    obj: JSONObject,
    mySeat: Int,
    multiplayer: Boolean = true,
    guest: Boolean = false,
): GameUi {
    val configObj = obj.optJSONObject("config") ?: JSONObject()
    val difficulty = runCatching {
        Difficulty.valueOf(configObj.optString("difficulty", Difficulty.NORMAL.name))
    }.getOrDefault(Difficulty.NORMAL)
    val config = UnoConfig(
        playerCount = configObj.optInt("playerCount", 4).coerceIn(2, 12),
        startingHand = configObj.optInt("startingHand", 7),
        difficulty = difficulty,
        turnSeconds = configObj.optInt("turnSeconds", 10).coerceIn(5, 60),
        mode = com.hfq.uno.engine.GameMode.fromName(configObj.optString("mode")),
    )
    val currentSeat = obj.optInt("currentSeat", 0)
    val players = ArrayList<PlayerUi>()
    val playerArray = obj.optJSONArray("players") ?: JSONArray()
    for (i in 0 until playerArray.length()) {
        val p = playerArray.optJSONObject(i) ?: continue
        val seat = p.optInt("seat", i)
        val count = p.optInt("count", 0)
        players += PlayerUi(
            seat = seat,
            name = p.optString("name"),
            avatar = p.optString("avatar"),
            isHuman = p.optBoolean("isHuman"),
            cardCount = count,
            calledUno = p.optBoolean("calledUno"),
            roundWins = p.optInt("roundWins"),
            connected = p.optBoolean("connected", true),
            isMe = seat == mySeat,
            isTurn = seat == currentSeat,
            catchable = p.optBoolean("catchable", count == 1 && !p.optBoolean("calledUno")),
            out = p.optBoolean("out"),
        )
    }
    players.sortBy { it.seat }

    val myRaw = playerArray.let { arr ->
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .firstOrNull { it.optInt("seat") == mySeat }
    }
    val myHand = ArrayList<UnoCard>()
    myRaw?.optJSONArray("hand")?.let { arr ->
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { myHand += UnoCard.fromJson(it) }
        }
    }
    val outHand = ArrayList<UnoCard>()
    myRaw?.optJSONArray("outHand")?.let { arr ->
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { outHand += UnoCard.fromJson(it) }
        }
    }
    val playable = LinkedHashSet<Int>()
    val hasPlayableField = myRaw?.has("playable") == true
    myRaw?.optJSONArray("playable")?.let { arr ->
        for (i in 0 until arr.length()) playable += arr.optInt(i)
    }
    val challengeObj = obj.optJSONObject("challenge")
    val top = (obj.optJSONObject("top") ?: JSONObject()).takeIf { it.has("t") }?.let(UnoCard::fromJson)
    val previousTop = (obj.optJSONObject("prevTop") ?: JSONObject())
        .takeIf { it.has("t") }?.let(UnoCard::fromJson)
    val currentColor = UnoColor.fromName(obj.optString("currentColor"))
    val pendingDraw = obj.optInt("pendingDraw", 0)
    val pendingDrawValue = obj.optInt("pendingDrawValue", 0)
    val mercy = config.mode == com.hfq.uno.engine.GameMode.NO_MERCY
    val indices = if (!hasPlayableField && challengeObj == null && playable.isEmpty() && top != null) {
        myHand.indices.filterTo(LinkedHashSet()) { i ->
            if (pendingDraw > 0) {
                if (mercy) {
                    com.hfq.uno.engine.isNoMercyPenaltyStackable(
                        myHand[i],
                        top,
                        currentColor,
                        pendingDrawValue,
                    )
                } else {
                    isPenaltyCard(myHand[i])
                }
            } else {
                isCardPlayable(myHand[i], top, currentColor)
            }
        }
    } else {
        playable
    }
    val challenge = challengeObj?.let {
        val source = it.optInt("source")
        val target = it.optInt("target")
        ChallengeUi(
            sourceSeat = source,
            targetSeat = target,
            sourceName = players.firstOrNull { p -> p.seat == source }?.name.orEmpty(),
            targetName = players.firstOrNull { p -> p.seat == target }?.name.orEmpty(),
            previousColor = UnoColor.fromName(it.optString("previousColor")),
            chosenColor = UnoColor.fromName(it.optString("chosenColor")),
            penalty = it.optInt("penalty", 4),
        )
    }
    val events = ArrayList<UnoEvent>()
    obj.optJSONArray("events")?.let { arr ->
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { e -> UnoEvent.fromJson(e)?.let(events::add) }
        }
    }
    val phase = runCatching { RoundPhase.valueOf(obj.optString("phase")) }
        .getOrDefault(RoundPhase.ROUND_OVER)
    // 中央 UNO 按钮用快照原始状态判定，绝不能用动画期间被逐张调整的显示张数：
    // 被抢喊/罚抽后（calledUno 已被引擎重置）显示张数从 1 涨回去的瞬间按钮会闪现。
    val myUnoRequired = players.firstOrNull { it.seat == mySeat }?.let { p ->
        phase == RoundPhase.PLAYING && p.cardCount == 1 && !p.calledUno && !p.out
    } ?: false
    return GameUi(
        screen = Screen.GAME,
        config = config,
        players = players,
        mySeat = mySeat,
        myHand = myHand,
        outHand = outHand,
        topCard = top,
        previousTopCard = previousTop,
        currentColor = currentColor,
        currentSeat = currentSeat,
        direction = obj.optInt("direction", 1),
        drawPileCount = obj.optInt("drawCount"),
        discardCount = obj.optInt("discardCount"),
        playableIndices = indices,
        afterDrawSeat = obj.optInt("afterDrawSeat", -1),
        afterDrawCardIndex = obj.optInt("afterDrawCardIndex", -1),
        pendingDraw = pendingDraw,
        pendingDrawValue = pendingDrawValue,
        pendingSwapSeat = obj.optInt("pendingSwapSeat", -1),
        rouletteSeat = obj.optInt("rouletteSeat", -1),
        rouletteSourceSeat = obj.optInt("rouletteSourceSeat", -1),
        challenge = challenge,
        turnRemainingMs = obj.optLong("turnRemainingMs", -1L),
        roundNumber = obj.optInt("round", 1),
        roundOver = phase == RoundPhase.ROUND_OVER,
        winnerSeat = obj.optInt("winnerSeat", -1),
        rawEvents = events,
        eventTotal = obj.optInt("eventTotal", events.size),
        myUnoRequired = myUnoRequired,
        multiplayer = multiplayer,
        guest = guest,
    )
}
