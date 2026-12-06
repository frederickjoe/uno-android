package com.hfq.uno.engine

import org.json.JSONObject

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
    WILD,
    WILD_DRAW_FOUR,
    ;

    val isWild: Boolean get() = this == WILD || this == WILD_DRAW_FOUR

    fun symbol(): String = when (this) {
        NUMBER -> ""
        SKIP -> "⊘"
        REVERSE -> "↺"
        DRAW_TWO -> "+2"
        WILD -> "WILD"
        WILD_DRAW_FOUR -> "+4"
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
 * 出牌合法性：
 * - 万能牌永远能出（+4 的合法性由挑战机制事后判定）。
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
    if (card.type == UnoType.WILD) return true
    if (card.type == UnoType.WILD_DRAW_FOUR) return allowWildDrawFour
    if (top == null) return true
    if (card.color == currentColor) return true
    if (card.type == UnoType.NUMBER && top.type == UnoType.NUMBER && card.number == top.number) return true
    if (card.type != UnoType.NUMBER && card.type == top.type) return true
    return false
}

/** 罚抽链里可以接的牌：+2 或 +4（颜色不限）。 */
fun isPenaltyCard(card: UnoCard): Boolean =
    card.type == UnoType.DRAW_TWO || card.type == UnoType.WILD_DRAW_FOUR

/** 手上可以出的牌的下标集合。 */
fun playableIndices(
    hand: List<UnoCard>,
    top: UnoCard?,
    currentColor: UnoColor,
): Set<Int> = hand.indices.filterTo(LinkedHashSet()) { i ->
    isCardPlayable(hand[i], top, currentColor)
}
