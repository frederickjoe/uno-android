package com.hfq.uno.engine

import org.json.JSONObject

/** 游戏模式：经典 UNO 与 Show'em No Mercy。 */
enum class GameMode {
    CLASSIC,
    NO_MERCY,
    ;

    companion object {
        fun fromName(name: String?): GameMode =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CLASSIC
    }
}

/** UNO 的四种颜色；WILD 只用于万能牌本身，不代表桌面当前颜色。 */
enum class UnoColor {
    RED,
    YELLOW,
    GREEN,
    BLUE,
    WILD,
    ;

    val isWild: Boolean get() = this == WILD

    companion object {
        /** 可以从万能牌里选出的颜色。 */
        val playableColors: List<UnoColor> = listOf(RED, YELLOW, GREEN, BLUE)

        fun fromName(name: String?): UnoColor =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: WILD
    }
}

enum class UnoType {
    NUMBER,
    SKIP,
    REVERSE,
    DRAW_TWO,

    /** No Mercy 的彩色 +4：按颜色/符号匹配，没有经典 +4 的挑战。 */
    DRAW_FOUR,

    /** No Mercy：跳过所有其他玩家，自己连续行动。 */
    SKIP_EVERYONE,

    /** No Mercy：把手里所有同色牌一起打出。 */
    DISCARD_ALL,

    WILD,
    WILD_DRAW_FOUR,

    /** No Mercy：反转方向后让新方向的下家抽 4。 */
    WILD_REVERSE_DRAW_FOUR,

    /** No Mercy：万能 +6。 */
    WILD_DRAW_SIX,

    /** No Mercy：万能 +10。 */
    WILD_DRAW_TEN,

    /** No Mercy：下家自选颜色，不断翻牌直到翻到该颜色。 */
    WILD_COLOR_ROULETTE,
    ;

    val isWild: Boolean
        get() = this == WILD ||
            this == WILD_DRAW_FOUR ||
            this == WILD_REVERSE_DRAW_FOUR ||
            this == WILD_DRAW_SIX ||
            this == WILD_DRAW_TEN ||
            this == WILD_COLOR_ROULETTE

    /** 罚抽值；0 表示不是抽牌牌。 */
    val drawValue: Int
        get() = when (this) {
            DRAW_TWO -> 2
            DRAW_FOUR, WILD_DRAW_FOUR, WILD_REVERSE_DRAW_FOUR -> 4
            WILD_DRAW_SIX -> 6
            WILD_DRAW_TEN -> 10
            else -> 0
        }

    val isDrawCard: Boolean get() = drawValue > 0

    fun symbol(): String = when (this) {
        NUMBER -> ""
        SKIP -> "⊘"
        REVERSE -> "↺"
        DRAW_TWO -> "+2"
        DRAW_FOUR -> "+4"
        SKIP_EVERYONE -> "⟳"
        DISCARD_ALL -> "ALL"
        WILD -> "WILD"
        WILD_DRAW_FOUR -> "+4"
        WILD_REVERSE_DRAW_FOUR -> "+4"
        WILD_DRAW_SIX -> "+6"
        WILD_DRAW_TEN -> "+10"
        WILD_COLOR_ROULETTE -> "?"
    }

    companion object {
        fun fromName(name: String?): UnoType =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: NUMBER
    }
}

data class UnoCard(
    val color: UnoColor,
    val type: UnoType,
    val number: Int = -1,
) {
    val isWild: Boolean get() = type.isWild

    fun toJson(): JSONObject = JSONObject()
        .put("c", color.name)
        .put("t", type.name)
        .also { if (type == UnoType.NUMBER) it.put("n", number) }

    companion object {
        fun fromJson(obj: JSONObject): UnoCard = UnoCard(
            color = UnoColor.fromName(obj.optString("c")),
            type = UnoType.fromName(obj.optString("t")),
            number = obj.optInt("n", -1),
        )
    }
}

/** 标准 108 张牌：每种颜色 0 一张、1-9 各两张、禁止/反转/+2 各两张，另有 4 张万能、4 张万能 +4。 */
fun buildUnoDeck(): List<UnoCard> {
    val deck = ArrayList<UnoCard>(108)
    UnoColor.playableColors.forEach { color ->
        deck += UnoCard(color, UnoType.NUMBER, 0)
        for (number in 1..9) {
            deck += UnoCard(color, UnoType.NUMBER, number)
            deck += UnoCard(color, UnoType.NUMBER, number)
        }
        repeat(2) { deck += UnoCard(color, UnoType.SKIP) }
        repeat(2) { deck += UnoCard(color, UnoType.REVERSE) }
        repeat(2) { deck += UnoCard(color, UnoType.DRAW_TWO) }
    }
    repeat(4) { deck += UnoCard(UnoColor.WILD, UnoType.WILD) }
    repeat(4) { deck += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_FOUR) }
    return deck
}

/**
 * Show'em No Mercy 的 168 张牌：
 * - 80 张数字牌：每种颜色 0-9 各两张
 * - 12 张 +2、12 张禁止、12 张反转、12 张弃同色（每种颜色各 3 张）
 * - 8 张彩色 +4、8 张跳过所有人（每种颜色各 2 张）
 * - 8 张万能反转 +4、8 张万能颜色轮盘
 * - 4 张万能 +6、4 张万能 +10
 * 没有普通万能牌。
 */
fun buildNoMercyDeck(): List<UnoCard> {
    val deck = ArrayList<UnoCard>(168)
    UnoColor.playableColors.forEach { color ->
        for (number in 0..9) {
            repeat(2) { deck += UnoCard(color, UnoType.NUMBER, number) }
        }
        repeat(3) { deck += UnoCard(color, UnoType.SKIP) }
        repeat(3) { deck += UnoCard(color, UnoType.REVERSE) }
        repeat(3) { deck += UnoCard(color, UnoType.DRAW_TWO) }
        repeat(3) { deck += UnoCard(color, UnoType.DISCARD_ALL) }
        repeat(2) { deck += UnoCard(color, UnoType.DRAW_FOUR) }
        repeat(2) { deck += UnoCard(color, UnoType.SKIP_EVERYONE) }
    }
    repeat(8) { deck += UnoCard(UnoColor.WILD, UnoType.WILD_REVERSE_DRAW_FOUR) }
    repeat(8) { deck += UnoCard(UnoColor.WILD, UnoType.WILD_COLOR_ROULETTE) }
    repeat(4) { deck += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_SIX) }
    repeat(4) { deck += UnoCard(UnoColor.WILD, UnoType.WILD_DRAW_TEN) }
    return deck
}

fun buildDeck(mode: GameMode): List<UnoCard> =
    if (mode == GameMode.NO_MERCY) buildNoMercyDeck() else buildUnoDeck()

/**
 * 出牌合法性：
 * - 万能牌永远能出（经典 +4 的合法性由挑战机制事后判定）。
 * - 同色可出。
 * - 同数字可出。
 * - 功能牌与顶牌同类型可出。
 * 桌面上是万能牌时，只看当前颜色。
 */
fun isCardPlayable(
    card: UnoCard,
    top: UnoCard?,
    currentColor: UnoColor,
    allowWildDrawFour: Boolean = true,
): Boolean {
    if (card.type.isWild) return true
    if (top == null) return true
    if (card.color == currentColor) return true
    if (card.type == UnoType.NUMBER && top.type == UnoType.NUMBER && card.number == top.number) return true
    if (card.type != UnoType.NUMBER && card.type == top.type) return true
    return false
}

/** 经典模式罚抽链里可以接的牌：+2 或万能 +4（颜色不限）。 */
fun isPenaltyCard(card: UnoCard): Boolean =
    card.type == UnoType.DRAW_TWO || card.type == UnoType.WILD_DRAW_FOUR

/**
 * No Mercy 罚抽链：只能接面值不小于上一张抽牌牌的抽牌牌。
 * [minValue] 是上一张抽牌牌的面值。
 */
fun isNoMercyPenaltyCard(card: UnoCard, minValue: Int = 0): Boolean =
    card.type.isDrawCard && card.type.drawValue >= minValue

/**
 * No Mercy 罚抽链里实际能接的牌：面值不小于上一张抽牌牌，并且符合常规出牌匹配。
 * 彩色 +4 不是万能牌，接 +2 时仍然要同色；+2 接 +2、+4 接 +4 可以跨色。
 * 万能抽牌牌（+4/+6/+10/反转 +4）不受颜色限制。
 */
fun isNoMercyPenaltyStackable(
    card: UnoCard,
    top: UnoCard?,
    currentColor: UnoColor,
    minValue: Int = 0,
): Boolean =
    isNoMercyPenaltyCard(card, minValue) && isCardPlayable(card, top, currentColor)

/** 手上可以出的牌的下标集合。 */
fun playableIndices(
    hand: List<UnoCard>,
    top: UnoCard?,
    currentColor: UnoColor,
): Set<Int> = hand.indices.filterTo(LinkedHashSet()) { i ->
    isCardPlayable(hand[i], top, currentColor)
}
