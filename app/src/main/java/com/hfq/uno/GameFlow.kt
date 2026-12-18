package com.hfq.uno

import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoEngine

/**
 * 串行主循环的「等待点」：由引擎状态纯函数推导，主循环据此决定下一步该等谁。
 *
 * UNO 的规则本身完全串行——一个座位行动、结算、轮到下一个。抢 UNO 是唯一的异步中断，
 * 不参与这里的等待点推导（它只改 UNO 状态并立刻广播）。
 */
sealed interface WaitState {
    /** 当前可行动的座位；RoundOver 时为 -1。 */
    val seat: Int

    /** 等真人动作（本地或远端上行）。 */
    data class Human(override val seat: Int) : WaitState

    /** 等机器人思考后自行行动。 */
    data class Bot(override val seat: Int) : WaitState

    /** No Mercy：等出 7 的人选换牌对象 / 等轮盘选色。 */
    data class Choice(override val seat: Int) : WaitState

    /** 等 +4 目标决定接受还是挑战。 */
    data class Challenge(override val seat: Int) : WaitState

    /** 等下一局命令。 */
    data object RoundOver : WaitState {
        override val seat: Int = -1
    }
}

/**
 * 优先级：终局 > 挑战 > 7 换牌/轮盘 > 正常出牌。
 * 挑战和选择期间牌局暂停，即使 currentSeat 是别人也不能行动。
 */
fun nextWaitState(engine: UnoEngine): WaitState {
    if (engine.phase != RoundPhase.PLAYING) return WaitState.RoundOver
    engine.challenge?.let { return WaitState.Challenge(it.targetSeat) }
    if (engine.pendingSwapSeat >= 0) return WaitState.Choice(engine.pendingSwapSeat)
    if (engine.rouletteSeat >= 0) return WaitState.Choice(engine.rouletteSeat)
    val seat = engine.currentSeat
    return if (engine.players.getOrNull(seat)?.isHuman == true) {
        WaitState.Human(seat)
    } else {
        WaitState.Bot(seat)
    }
}

/**
 * 当前等待点应该由哪个座位占用回合计时；-1 表示不计时。
 * 机器人回合、机器人的 7 换牌/颜色轮盘、挑战和终局都不显示倒计时。
 */
fun timedSeatFor(engine: UnoEngine): Int = when (val wait = nextWaitState(engine)) {
    is WaitState.Human -> wait.seat
    is WaitState.Choice -> if (engine.players.getOrNull(wait.seat)?.isHuman == true) wait.seat else -1
    else -> -1
}

/** 回合计时的冻结记录：哪个座位的哪个回合、还剩多少毫秒。 */
data class TurnClock(val round: Int, val seat: Int, val remainingMs: Long)

/**
 * 回合计时策略（纯函数）：
 * - 同一座位连续操作（摸牌后还是自己、两人局反转）恢复冻结前的剩余；
 * - 其余任何情况（换人、挑战、选择、7 换牌、轮盘、新一局）都是满额。
 */
fun turnClockMs(round: Int, seat: Int, frozen: TurnClock?, turnSeconds: Int): Long {
    val total = turnSeconds.coerceIn(5, 60) * 1000L
    val resume = frozen != null &&
        frozen.round == round &&
        frozen.seat == seat &&
        frozen.remainingMs > 0L
    return if (resume) frozen.remainingMs else total
}
