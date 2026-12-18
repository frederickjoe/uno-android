package com.hfq.uno

import android.app.Application
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.i18n.TextStore
import com.hfq.uno.i18n.Texts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors

/**
 * 房主串行主循环的关键时序回归：
 * 抢 UNO 罚抽属于中断动画，期间真人回合计时必须冻结，动画播完恢复剩余。
 */
class GameViewModelTest {

    @Test(timeout = 10_000)
    fun hostCatchUnoFreezesTurnClockDuringPenaltyAnimationAndRestores() {
        TextStore.current = object : Texts {
            override fun str(id: Int, vararg args: Any): String = "机器人"
        }
        val app = Application()
        val startNanos = System.nanoTime()
        val clock = { (System.nanoTime() - startNanos) / 1_000_000 }
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "uno-vm-test") }
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        val snapshots = Collections.synchronizedList(mutableListOf<JSONObject>())
        val vm = GameViewModel(
            app = app,
            clock = clock,
            hostLink = HostLink { build ->
                snapshots += JSONObject(build(1))
            },
            testScope = scope,
            hostSeatIsBot = false,
        )
        try {
            val config = UnoConfig(
                playerCount = 2,
                startingHand = 7,
                difficulty = Difficulty.NORMAL,
                turnSeconds = 10,
                mode = GameMode.CLASSIC,
            )
            runBlocking {
                withContext(scope.coroutineContext) {
                    vm.startMpGame(config, humans = emptyList())
                }
            }
            waitUntil { snapshots.any { it.optLong("turnRemainingMs") > 0 } }

            // 房主自己（座位 0）只剩一张且没喊 UNO；100ms 保护期后头像变红可被抢喊。
            runBlocking { withContext(scope.coroutineContext) { vm.debugGiveOneCard(0) } }
            waitUntil {
                snapshots.any { snapshot ->
                    snapshot.optLong("turnRemainingMs") > 0 && catchable(snapshot, seat = 0)
                }
            }
            val before = snapshots.last {
                it.optLong("turnRemainingMs") > 0 && catchable(it, seat = 0)
            }
            val timerBefore = before.optLong("turnRemainingMs")

            // 远端座位 1 抢喊：B3 立刻广播（计时冻结为 -1），随后播 2 张罚抽飞牌。
            runBlocking { withContext(scope.coroutineContext) { vm.applyRemoteUno(1, 0) } }
            waitUntil { snapshots.any { it.optLong("turnRemainingMs") == -1L } }
            val b3Index = snapshots.indexOfLast { it.optLong("turnRemainingMs") == -1L }
            assertTrue(b3Index >= 0)
            waitUntil {
                snapshots.drop(b3Index + 1).any { it.optLong("turnRemainingMs") > 0 }
            }
            val restored = snapshots.drop(b3Index + 1).first { it.optLong("turnRemainingMs") > 0 }
            val timerAfter = restored.optLong("turnRemainingMs")

            // 罚抽动画约 2×240ms：若动画时间计入回合计时，这里会少掉近 500ms。
            assertTrue(
                "turn clock must be frozen during penalty animation: before=$timerBefore after=$timerAfter",
                timerAfter >= timerBefore - 300,
            )
            assertTrue(timerAfter <= timerBefore)
            assertEquals(3, countOf(restored, seat = 0))
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    private fun waitUntil(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("condition not met in ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }

    private fun catchable(snapshot: JSONObject, seat: Int): Boolean {
        val players = snapshot.optJSONArray("players") ?: return false
        for (i in 0 until players.length()) {
            val p = players.optJSONObject(i) ?: continue
            if (p.optInt("seat") == seat) return p.optBoolean("catchable", false)
        }
        return false
    }

    private fun countOf(snapshot: JSONObject, seat: Int): Int {
        val players = snapshot.optJSONArray("players") ?: JSONArray()
        for (i in 0 until players.length()) {
            val p = players.optJSONObject(i) ?: continue
            if (p.optInt("seat") == seat) return p.optInt("count", -1)
        }
        return -1
    }
}
