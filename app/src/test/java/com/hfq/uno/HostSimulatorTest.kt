package com.hfq.uno

import android.app.Application
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.i18n.TextStore
import com.hfq.uno.i18n.Texts
import com.hfq.uno.net.Protocol
import com.hfq.uno.net.RemoteHuman
import com.hfq.uno.net.UnoServer
import com.hfq.uno.net.dispatchHostAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 联机联调：**直接用生产的 `GameViewModel` 当房主**（座位 0 的真人换成机器人），
 * 真 `UnoEngine` + 真 `Protocol` + 真 `UnoServer`，真机 debug 包当客人。
 *
 * 这样模拟器和线上跑的是同一份串行编排（B1/B2/B3 广播、计时冻结、seq 校验、
 * 超时代打、抢 UNO 窗口、挑战超时），联调结果才有意义。
 *
 * 手动运行：
 *   adb reverse tcp:48232 tcp:48232
 *   adb shell am broadcast -a com.hfq.uno.DEBUG_CONNECT_GUEST
 *   UNO_HOST_SIM=1 gradle testDebugUnitTest --tests "com.hfq.uno.HostSimulatorTest"
 *
 * 固定 4 人经典局：座位 0/2/3 是机器人（0 是“模拟房主”），座位 1 是真机客人，
 * 回合倒计时 10 秒。每条下发的快照都记到 /tmp/opencode/host-sim.log：
 * `seq=` 快照序号、`timer=` 剩余毫秒（-1 = 动画/机器人/挑战期间冻结）。
 */
class HostSimulatorTest {

    private val guestSeat = 1
    private val logFile = File("/tmp/opencode/host-sim.log")

    private fun log(msg: String) {
        val line = "[${java.time.LocalTime.now().withNano(0)}] $msg"
        println(line)
        runCatching { logFile.appendText(line + "\n") }
    }

    /** 一行摘要：座位张数、牌堆、罚抽、挑战、计时，足够还原时序。 */
    private fun logSnapshot(snapshot: String) {
        val o = runCatching { JSONObject(snapshot) }.getOrNull() ?: return
        val players = o.optJSONArray("players") ?: JSONArray()
        val list = (0 until players.length()).mapNotNull { players.optJSONObject(it) }
        val counts = list.joinToString(",") { "s${it.optInt("seat")}:${it.optInt("count")}" }
        val myHand = list.firstOrNull { it.optInt("seat") == guestSeat }
            ?.optJSONArray("hand")?.length() ?: 0
        log(
            "-> seq=${o.optLong("seq")} phase=${o.optString("phase")} cur=${o.optInt("currentSeat")} " +
                "afterDraw=${o.optInt("afterDrawSeat")} hand(seat$guestSeat)=$myHand " +
                "counts=[$counts] deck=${o.optInt("drawCount")} pending=${o.optInt("pendingDraw")} " +
                "swap=${o.optInt("pendingSwapSeat")} roulette=${o.optInt("rouletteSeat")} " +
                "challenge=${o.optJSONObject("challenge") != null} timer=${o.optLong("turnRemainingMs")}",
        )
    }

    @Test
    fun runSimulatedHost() {
        Assume.assumeTrue("手动联调：设 UNO_HOST_SIM=1 再跑", System.getenv("UNO_HOST_SIM") == "1")
        val modeName = if (System.getenv("UNO_HOST_MODE").equals("NO_MERCY", ignoreCase = true)) {
            "NO_MERCY"
        } else {
            "CLASSIC"
        }
        val mode = if (modeName == "NO_MERCY") GameMode.NO_MERCY else GameMode.CLASSIC
        logFile.writeText("")
        log("=== host simulator start (production GameViewModel as host, mode=$modeName) ===")

        // 单测里没有资源，机器人名字用占位文案。
        TextStore.current = object : Texts {
            override fun str(id: Int, vararg args: Any): String =
                if (args.isEmpty()) "机器人" else "机器人${args.first()}"
        }

        val app = Application()
        val startNanos = System.nanoTime()
        val clock = { (System.nanoTime() - startNanos) / 1_000_000 }
        val hostExec = Executors.newSingleThreadExecutor { r -> Thread(r, "uno-host-main") }
        val hostScope = CoroutineScope(SupervisorJob() + hostExec.asCoroutineDispatcher())

        val joined = AtomicBoolean(false)
        val disconnected = AtomicBoolean(false)
        val guestConn = AtomicInteger(-1)
        val guestName = AtomicReference("客人")

        fun roomJson(): JSONObject = JSONObject()
            .put("name", "本机模拟房")
            .put(
                "players",
                JSONArray()
                    .put(Protocol.roomPlayer(0, "模拟房主", "🤖", isHost = true, isBot = true))
                    .put(Protocol.roomPlayer(1, guestName.get(), "🙂", isHost = false, isBot = false))
                    .put(Protocol.roomPlayer(2, "机器人A", "🐶", isHost = false, isBot = true))
                    .put(Protocol.roomPlayer(3, "机器人B", "🐱", isHost = false, isBot = true)),
            )

        lateinit var server: UnoServer
        val vm = GameViewModel(
            app = app,
            clock = clock,
            hostLink = HostLink { build ->
                val conn = guestConn.get()
                if (conn >= 0) {
                    val snapshot = build(guestSeat)
                    server.send(conn, Protocol.state(snapshot))
                    logSnapshot(snapshot)
                }
            },
            testScope = hostScope,
            // 房主座位也交给机器人：整局只留真机客人一个真人。
            hostSeatIsBot = true,
        )

        server = UnoServer(hostScope, object : UnoServer.Callbacks {
            override fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int {
                if (joined.get()) {
                    reply(Protocol.kick("单客人模拟，重连请重启模拟器"))
                    return -1
                }
                guestName.set(name.ifBlank { "客人" }.take(16))
                guestConn.set(guestSeat)
                joined.set(true)
                reply(Protocol.welcome(guestSeat, roomJson()))
                log("guest joined name=$name avatar=$avatar")
                return guestSeat
            }

            override fun onClientMessage(seat: Int, json: JSONObject) {
                log("<- ${json.optString("t")} $json")
                // 和主循环同一个线程落账：引擎/串行状态只在房主线程改。
                hostScope.launch { dispatchHostAction(vm, guestSeat, json) }
            }

            override fun onClientDisconnected(seat: Int) {
                log("guest disconnected seat=$seat")
                disconnected.set(true)
            }
        })
        server.start()
        log("sim host listening on port 48232, waiting for guest (5min)...")

        val joinDeadline = System.currentTimeMillis() + 300_000
        while (!joined.get() && !disconnected.get() && System.currentTimeMillis() < joinDeadline) {
            Thread.sleep(100)
        }
        if (!joined.get()) {
            log("no guest joined, exit")
            hostScope.cancel()
            hostExec.shutdown()
            return
        }
        Thread.sleep(1_500)

        val playersJson = JSONArray()
            .put(JSONObject().put("seat", 0).put("name", "模拟房主").put("avatar", "🤖").put("bot", true))
            .put(JSONObject().put("seat", 1).put("name", guestName.get()).put("avatar", "🙂").put("bot", false))
            .put(JSONObject().put("seat", 2).put("name", "机器人A").put("avatar", "🐶").put("bot", true))
            .put(JSONObject().put("seat", 3).put("name", "机器人B").put("avatar", "🐱").put("bot", true))
        server.send(
            guestSeat,
            Protocol.start(
                guestSeat,
                JSONObject()
                    .put("playerCount", 4)
                    .put("startingHand", 7)
                    .put("difficulty", "NORMAL")
                    .put("turnSeconds", 10)
                    .put("mode", modeName),
                playersJson,
            ),
        )

        val config = UnoConfig(
            playerCount = 4,
            startingHand = 7,
            difficulty = Difficulty.NORMAL,
            turnSeconds = 10,
            mode = mode,
        )
        val humans = listOf(
            RemoteHuman(seat = guestSeat, name = guestName.get(), avatar = "🙂", connectionSeat = guestSeat),
        )
        // 整个真房主在串行线程上开局，之后测试线程只负责等。
        runBlocking { withContext(hostScope.coroutineContext) { vm.startMpGame(config, humans) } }
        log("-> start ($modeName, 4 players, seat$guestSeat = real guest, host seat = bot)")

        val startedAt = System.currentTimeMillis()
        val maxMs = 20L * 60L * 1000L
        while (!disconnected.get() && System.currentTimeMillis() - startedAt < maxMs) {
            Thread.sleep(200)
        }
        log("=== host simulator exit (disconnected=${disconnected.get()}) ===")
        hostScope.cancel()
        hostExec.shutdown()
    }
}
