package com.hfq.uno.ui

import com.hfq.uno.R
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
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
    UnoType.DRAW_FOUR -> "+4"
    UnoType.SKIP_EVERYONE -> "⟳"
    UnoType.DISCARD_ALL -> "ALL"
    UnoType.WILD -> "WILD"
    UnoType.WILD_DRAW_FOUR -> "+4"
    UnoType.WILD_REVERSE_DRAW_FOUR -> "+4"
    UnoType.WILD_DRAW_SIX -> "+6"
    UnoType.WILD_DRAW_TEN -> "+10"
    UnoType.WILD_COLOR_ROULETTE -> "?"
}

/** 左上角小牌值：普通万能牌缩成 W，避免堆叠时露出一长串。 */
fun cardCornerText(card: UnoCard): String =
    if (card.type == UnoType.WILD) "W" else cardFaceText(card)

fun cardTypeName(card: UnoCard): String = when (card.type) {
    UnoType.NUMBER -> card.number.toString()
    UnoType.SKIP -> tr(R.string.card_skip)
    UnoType.REVERSE -> tr(R.string.card_reverse)
    UnoType.DRAW_TWO -> tr(R.string.card_draw_two)
    UnoType.DRAW_FOUR -> tr(R.string.card_draw_four)
    UnoType.SKIP_EVERYONE -> tr(R.string.card_skip_everyone)
    UnoType.DISCARD_ALL -> tr(R.string.card_discard_all)
    UnoType.WILD -> tr(R.string.card_wild)
    UnoType.WILD_DRAW_FOUR -> tr(R.string.card_wild_draw_four)
    UnoType.WILD_REVERSE_DRAW_FOUR -> tr(R.string.card_wild_reverse_draw_four)
    UnoType.WILD_DRAW_SIX -> tr(R.string.card_wild_draw_six)
    UnoType.WILD_DRAW_TEN -> tr(R.string.card_wild_draw_ten)
    UnoType.WILD_COLOR_ROULETTE -> tr(R.string.card_wild_color_roulette)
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

fun modeLabel(mode: GameMode): String = when (mode) {
    GameMode.CLASSIC -> tr(R.string.mode_classic)
    GameMode.NO_MERCY -> tr(R.string.mode_no_mercy)
}

fun modeDesc(mode: GameMode): String = when (mode) {
    GameMode.CLASSIC -> tr(R.string.mode_classic_desc)
    GameMode.NO_MERCY -> tr(R.string.mode_no_mercy_desc)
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
    PlayError.CHOICE_PENDING -> tr(R.string.error_choice_pending)
    PlayError.MUST_PLAY_DRAWN -> tr(R.string.error_must_play_drawn)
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

        is UnoEvent.PenaltyPlayed -> tr(
            R.string.log_mercy_penalty,
            name(event.source),
            event.value,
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

        is UnoEvent.SkippedEveryone -> tr(R.string.log_skip_everyone, name(event.seat))
        is UnoEvent.DiscardedAll -> tr(
            R.string.log_discard_all,
            name(event.seat),
            event.count,
            colorName(event.color),
        )

        is UnoEvent.HandsPassed -> tr(R.string.log_hands_passed, name(event.seat))
        is UnoEvent.SwapPending -> tr(R.string.log_swap_pending, name(event.seat))
        is UnoEvent.HandsSwapped -> tr(
            R.string.log_hands_swapped,
            name(event.source),
            name(event.target),
        )

        is UnoEvent.RoulettePending -> tr(R.string.log_roulette_pending, name(event.seat))
        is UnoEvent.RouletteResult -> tr(
            R.string.log_roulette_result,
            name(event.seat),
            event.count,
            colorName(event.color),
        )

        is UnoEvent.PlayerOut -> tr(R.string.log_player_out, name(event.seat))
        is UnoEvent.RoundWon -> tr(R.string.log_round_won, name(event.seat))
    }
}
