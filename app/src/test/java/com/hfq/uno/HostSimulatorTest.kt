package com.hfq.uno

import com.hfq.uno.engine.BotAction
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.RoundPhase
import com.hfq.uno.engine.UnoBot
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.engine.UnoConfig
import com.hfq.uno.engine.UnoEngine
import com.hfq.uno.net.Protocol
import com.hfq.uno.net.UnoServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * 联机联调：本机跑模拟房主（真 UnoEngine + 真 Protocol + 真 UnoServer TCP 服务），
 * 真机 debug 包当客人，客人端用 DEBUG_CONNECT_GUEST 直连（配合 adb reverse tcp:48232）。
 *
 * 手动运行：
 *   adb reverse tcp:48232 tcp:48232
 *   adb shell am broadcast -a com.hfq.uno.DEBUG_CONNECT_GUEST
 *   UNO_HOST_SIM=1 gradle testDebugUnitTest --tests "com.hfq.uno.HostSimulatorTest"
 *
 * 模拟房主固定 4 人经典模式：座位 0/2/3 由机器人代打（0 是“模拟房主”），
 * 座位 1 是真机客人。回合倒计时 10 秒，超时按线上规则自动代打/摸牌。
 * 每个客人上行动作和引擎结算结果都记到 /tmp/opencode/host-sim.log。
 */
class HostSimulatorTest {

    private val guestSeat = 1
    private val logFile = File("/tmp/opencode/host-sim.log")

    private fun log(msg: String) {
        val line = "[${java.time.LocalTime.now().withNano(0)}] $msg"
        println(line)
        runCatching { logFile.appendText(line + "\n") }
    }

    @Test
    fun runSimulatedHost() {
        Assume.assumeTrue("手动联调：设 UNO_HOST_SIM=1 再跑", System.getenv("UNO_HOST_SIM") == "1")
        logFile.writeText("")
        log("=== host simulator start ===")

        val engine = UnoEngine(
            UnoConfig(
                playerCount = 4,
                startingHand = 7,
                difficulty = Difficulty.NORMAL,
                turnSeconds = 10,
                mode = GameMode.CLASSIC,
            ),
            seed = 20251218L,
        )
        engine.startRound()
        val bot = UnoBot(Difficulty.NORMAL, Random(7))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val inbox = LinkedBlockingQueue<JSONObject>()
        val joined = AtomicBoolean(false)
        val disconnected = AtomicBoolean(false)
        var guestName = "客人"

        fun seatPlayerJson(): JSONArray = JSONArray()
            .put(JSONObject().put("seat", 0).put("name", "模拟房主").put("avatar", "🤖").put("bot", true))
            .put(JSONObject().put("seat", 1).put("name", guestName).put("avatar", "🙂").put("bot", false))
            .put(JSONObject().put("seat", 2).put("name", "机器人A").put("avatar", "🐶").put("bot", true))
            .put(JSONObject().put("seat", 3).put("name", "机器人B").put("avatar", "🐱").put("bot", true))

        fun roomJson(): JSONObject = JSONObject()
            .put("name", "本机模拟房")
            .put(
                "players",
                JSONArray()
                    .put(Protocol.roomPlayer(0, "模拟房主", "🤖", isHost = true, isBot = true))
                    .put(Protocol.roomPlayer(1, guestName, "🙂", isHost = false, isBot = false))
                    .put(Protocol.roomPlayer(2, "机器人A", "🐶", isHost = false, isBot = true))
                    .put(Protocol.roomPlayer(3, "机器人B", "🐱", isHost = false, isBot = true)),
            )

        val server = UnoServer(scope, object : UnoServer.Callbacks {
            override fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int {
                if (joined.get()) {
                    reply(Protocol.kick("单客人模拟，重连请重启模拟器"))
                    return -1
                }
                guestName = name.ifBlank { "客人" }.take(16)
                joined.set(true)
                reply(Protocol.welcome(guestSeat, roomJson()))
                log("guest joined name=$name avatar=$avatar")
                return guestSeat
            }

            override fun onClientMessage(seat: Int, json: JSONObject) {
                log("<- ${json.optString("t")} $json")
                inbox.put(json)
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
            scope.cancel()
            return
        }
        Thread.sleep(1_500)
        server.send(
            guestSeat,
            Protocol.start(
                guestSeat,
                JSONObject()
                    .put("playerCount", 4)
                    .put("startingHand", 7)
                    .put("difficulty", "NORMAL")
                    .put("turnSeconds", 10)
                    .put("mode", "CLASSIC"),
                seatPlayerJson(),
            ),
        )
        log("-> start (classic, 4 players, seat1 = real guest)")

        // 回合倒计时：席位变化才重置（同线上）。
        var deadlineSeat = engine.currentSeat
        var deadlineAt = System.currentTimeMillis() + 10_000L
        var lastCurrent = engine.currentSeat
        var lastChallengeId = engine.challengeId
        var challengeSince = 0L

        fun resetTimer() {
            deadlineSeat = engine.currentSeat
            deadlineAt = System.currentTimeMillis() + 10_000L
        }

        fun broadcast() {
            val remaining = if (engine.currentSeat == deadlineSeat) {
                (deadlineAt - System.currentTimeMillis()).coerceAtLeast(0L)
            } else {
                0L
            }
            val catchable = engine.players
                .filter { it.needsUnoCall && engine.phase == RoundPhase.PLAYING }
                .map { it.seat }
                .toSet()
            val snap = engine.snapshot(guestSeat, catchableSeats = catchable, turnRemainingMs = remaining)
            server.send(guestSeat, Protocol.state(snap.toString()))
        }

        fun mostCommonColor(seat: Int): UnoColor {
            val hand = engine.players[seat].hand
            val best = UnoColor.playableColors
                .map { c -> c to hand.count { it.color == c } }
                .maxByOrNull { it.second }
            return best?.takeIf { it.second > 0 }?.first ?: UnoColor.RED
        }

        fun playFirstPlayable(seat: Int): Boolean {
            val playable = engine.playableIndices(seat)
            val index = playable.firstOrNull() ?: return false
            val card = engine.players[seat].hand[index]
            return engine.playCard(seat, index, if (card.isWild) mostCommonColor(seat) else null).ok
        }

        /** 超时代打：能出就出第一张，不能出摸一张，摸到能出的立刻打出（线上规则）。 */
        fun autoAct(seat: Int) {
            if (engine.players[seat].out) return
            if (!playFirstPlayable(seat)) {
                val r = engine.drawCard(seat)
                if (r.ok && engine.afterDrawSeat == seat) {
                    val index = engine.afterDrawCardIndex
                    val card = engine.players[seat].hand.getOrNull(index)
                    if (card != null) {
                        engine.playCard(seat, index, if (card.isWild) mostCommonColor(seat) else null)
                    }
                }
            }
            if (engine.players[seat].needsUnoCall) engine.declareUno(seat)
        }

        fun afterFrame() {
            if (engine.currentSeat != lastCurrent) {
                lastCurrent = engine.currentSeat
                resetTimer()
            }
            if (engine.challengeId != lastChallengeId) {
                lastChallengeId = engine.challengeId
                challengeSince = System.currentTimeMillis()
            }
            if (engine.phase == RoundPhase.ROUND_OVER) {
                log("round over winner=${engine.winnerSeat} round=${engine.roundNumber}")
            }
        }

        fun botAct(seat: Int) {
            val action = bot.decide(engine, seat)
            val result = when (action) {
                is BotAction.Play -> engine.playCard(seat, action.index, action.color)
                BotAction.Draw -> engine.drawCard(seat)
                BotAction.Pass -> engine.passAfterDraw(seat)
            }
            if (!result.ok) {
                log("[BOT-REJECT] seat=$seat $action -> ${result.error}")
                return
            }
            log("[BOT] seat=$seat $action")
            // 机器人摸到只剩一张立刻喊 UNO（模拟线上机器人计时器）。
            if (engine.players[seat].needsUnoCall) engine.declareUno(seat)
            broadcast()
            afterFrame()
        }

        fun applyGuest(msg: JSONObject) {
            val before = engine.events.size
            val type = Protocol.typeOf(msg)
            val result = when (type) {
                Protocol.TYPE_PLAY -> {
                    val color = msg.optString("color").takeIf { it.isNotBlank() }?.let(UnoColor::fromName)
                    engine.playCard(guestSeat, msg.optInt("index", -1), color)
                }

                Protocol.TYPE_DRAW -> engine.drawCard(guestSeat)

                Protocol.TYPE_PASS -> engine.passAfterDraw(guestSeat)

                Protocol.TYPE_UNO -> {
                    val target = msg.optInt("target", -1)
                    if (target == guestSeat || target < 0) {
                        engine.declareUno(guestSeat)
                    } else {
                        engine.catchUno(guestSeat, target)
                    }
                }

                Protocol.TYPE_CHALLENGE ->
                    engine.respondChallenge(guestSeat, challengeIt = !msg.optBoolean("accept", true))

                Protocol.TYPE_NEXT_ROUND -> {
                    if (engine.phase == RoundPhase.ROUND_OVER) engine.startRound()
                    null
                }

                else -> {
                    log("[UNSUPPORTED] $type")
                    null
                }
            }
            if (result == null) {
                log("[OK] $type (no result)")
                broadcast()
                afterFrame()
                return
            }
            if (!result.ok) {
                log(
                    "[REJECT] $type -> ${result.error} | current=${engine.currentSeat} " +
                        "afterDraw=${engine.afterDrawSeat} pendingDraw=${engine.pendingDraw} " +
                        "deck=${engine.drawCount} guestCards=${engine.players[guestSeat].cardCount}",
                )
                // 线上被拒时不广播（客人界面保持原样）——这里也不广播，忠实复现。
                return
            }
            log(
                "[OK] $type events+${engine.events.size - before} | current=${engine.currentSeat} " +
                    "afterDraw=${engine.afterDrawSeat} guestCards=${engine.players[guestSeat].cardCount} " +
                    "deck=${engine.drawCount} challenge=${engine.challenge != null}",
            )
            broadcast()
            afterFrame()
        }

        val startedAt = System.currentTimeMillis()
        val maxMs = 20L * 60L * 1000L
        while (!disconnected.get() && System.currentTimeMillis() - startedAt < maxMs) {
            while (true) {
                val msg = inbox.poll() ?: break
                applyGuest(msg)
            }
            val seat = engine.currentSeat
            val playableTurn = engine.phase == RoundPhase.PLAYING &&
                engine.challenge == null &&
                engine.pendingSwapSeat < 0 &&
                engine.rouletteSeat < 0
            if (playableTurn && seat != guestSeat && !engine.players[seat].out) {
                botAct(seat)
                Thread.sleep(650)
                continue
            }
            if (playableTurn && seat == guestSeat && System.currentTimeMillis() >= deadlineAt) {
                log("[TIMEOUT] auto act for guest seat=$seat")
                autoAct(guestSeat)
                broadcast()
                resetTimer()
                afterFrame()
                continue
            }
            if (engine.challenge != null && System.currentTimeMillis() - challengeSince > 18_000L) {
                log("[TIMEOUT] challenge auto-accept")
                engine.resolveChallengeTimeout()
                broadcast()
                resetTimer()
                afterFrame()
                continue
            }
            Thread.sleep(50)
        }
        log("=== host simulator exit (disconnected=${disconnected.get()}) ===")
        scope.cancel()
    }
}
