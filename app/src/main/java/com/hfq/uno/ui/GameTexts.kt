package com.hfq.uno.ui

import com.hfq.uno.R
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.PlayError
import com.hfq.uno.engine.UnoCard
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoEvent
import com.hfq.uno.engine.UnoType
import com.hfq.uno.i18n.tr

fun colorName(color: UnoColor): String = when (color) {
    UnoColor.RED -> tr(R.string.color_red)
    UnoColor.YELLOW -> tr(R.string.color_yellow)
    UnoColor.GREEN -> tr(R.string.color_green)
    UnoColor.BLUE -> tr(R.string.color_blue)
    UnoColor.WILD -> tr(R.string.color_wild)
}

/** 牌面上用的紧凑符号；文字版名称只进日志。 */
fun cardFaceText(card: UnoCard): String = when (card.type) {
    UnoType.NUMBER -> card.number.toString()
    UnoType.SKIP -> "⊘"
    UnoType.REVERSE -> "↺"
    UnoType.DRAW_TWO -> "+2"
    UnoType.WILD -> "WILD"
    UnoType.WILD_DRAW_FOUR -> "+4"
}

/** 左上角小牌值：普通万能牌缩成 W，避免堆叠时露出一长串。 */
fun cardCornerText(card: UnoCard): String =
    if (card.type == UnoType.WILD) "W" else cardFaceText(card)

fun cardTypeName(card: UnoCard): String = when (card.type) {
    UnoType.NUMBER -> card.number.toString()
    UnoType.SKIP -> tr(R.string.card_skip)
    UnoType.REVERSE -> tr(R.string.card_reverse)
    UnoType.DRAW_TWO -> tr(R.string.card_draw_two)
    UnoType.WILD -> tr(R.string.card_wild)
    UnoType.WILD_DRAW_FOUR -> tr(R.string.card_wild_draw_four)
}

fun cardLogName(card: UnoCard): String =
    if (card.isWild) cardTypeName(card) else "${colorName(card.color)} ${cardTypeName(card)}"

fun difficultyLabel(difficulty: Difficulty): String = when (difficulty) {
    Difficulty.EASY -> tr(R.string.difficulty_easy_label)
    Difficulty.NORMAL -> tr(R.string.difficulty_normal_label)
    Difficulty.HARD -> tr(R.string.difficulty_hard_label)
}

fun difficultyDesc(difficulty: Difficulty): String = when (difficulty) {
    Difficulty.EASY -> tr(R.string.difficulty_easy_desc)
    Difficulty.NORMAL -> tr(R.string.difficulty_normal_desc)
    Difficulty.HARD -> tr(R.string.difficulty_hard_desc)
}

fun playErrorText(error: PlayError): String = when (error) {
    PlayError.NONE -> ""
    PlayError.NOT_YOUR_TURN -> tr(R.string.error_not_your_turn)
    PlayError.INVALID_CARD -> tr(R.string.error_invalid_card)
    PlayError.MUST_CALL_UNO -> tr(R.string.error_must_call_uno)
    PlayError.NEED_COLOR -> tr(R.string.error_need_color)
    PlayError.CHALLENGE_PENDING -> tr(R.string.error_challenge_pending)
    PlayError.ROUND_OVER -> tr(R.string.error_round_over)
    PlayError.ALREADY_DREW -> tr(R.string.error_already_drew)
    PlayError.NOT_DRAWN_CARD -> tr(R.string.error_not_drawn_card)
}

fun formatEvent(players: List<PlayerUi>, event: UnoEvent): String {
    fun name(seat: Int): String =
        players.firstOrNull { it.seat == seat }?.name ?: "P${seat + 1}"

    return when (event) {
        is UnoEvent.Played -> {
            val card = cardLogName(event.card)
            if (event.chosenColor != null) {
                tr(R.string.log_played_color, name(event.seat), card, colorName(event.chosenColor))
            } else {
                tr(R.string.log_played, name(event.seat), card)
            }
        }

        is UnoEvent.Drew -> if (event.penalty) {
            tr(R.string.log_drew_penalty, name(event.seat), event.count)
        } else {
            tr(R.string.log_drew, name(event.seat), event.count)
        }

        is UnoEvent.Skipped -> tr(R.string.log_skipped, name(event.seat))
        UnoEvent.Reversed -> tr(R.string.log_reversed)
        is UnoEvent.UnoCalled -> tr(R.string.log_uno_called, name(event.seat))
        is UnoEvent.UnoRisk -> tr(R.string.log_uno_risk, name(event.seat))
        is UnoEvent.UnoCaught -> tr(R.string.log_uno_caught, name(event.catcher), name(event.target))
        is UnoEvent.WildColor -> tr(R.string.log_wild_color, name(event.seat), colorName(event.color))
        is UnoEvent.PenaltyStacked -> tr(
            R.string.log_penalty_stack,
            name(event.source),
            name(event.target),
            event.total,
        )

        is UnoEvent.DrawFourPlayed -> tr(
            R.string.log_draw_four,
            name(event.source),
            name(event.target),
            event.total,
        )
        is UnoEvent.ChallengeResult -> if (event.success) {
            tr(R.string.log_challenge_success, name(event.target), name(event.source))
        } else {
            tr(R.string.log_challenge_failed, name(event.target))
        }

        is UnoEvent.RoundWon -> tr(R.string.log_round_won, name(event.seat))
    }
}
