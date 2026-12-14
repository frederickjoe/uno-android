package com.hfq.uno

import com.hfq.uno.net.Protocol
import com.hfq.uno.net.UnoClient
import com.hfq.uno.net.UnoServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UnoServerClientTest {
    @Test
    fun joinAndActionTravelOverTcpProtocol() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val welcomeReceived = CompletableDeferred<JSONObject>()
        val serverMessage = CompletableDeferred<JSONObject>()
        var serverSeat = -1
        try {
            val server = UnoServer(scope, object : UnoServer.Callbacks {
                override fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int {
                    val players = JSONArray().put(
                        Protocol.roomPlayer(1, name, avatar, isHost = false, isBot = false),
                    )
                    reply(
                        Protocol.welcome(
                            1,
                            JSONObject().put("name", "Room").put("players", players),
                        ),
                    )
                    return 1
                }

                override fun onClientMessage(seat: Int, json: JSONObject) {
                    serverSeat = seat
                    serverMessage.complete(json)
                }

                override fun onClientDisconnected(seat: Int) = Unit
            }, port = port)
            server.start()
            delay(300)

            val client = UnoClient(scope, object : UnoClient.Callbacks {
                override fun onMessage(json: JSONObject) {
                    if (Protocol.typeOf(json) == Protocol.TYPE_WELCOME) welcomeReceived.complete(json)
                }

                override fun onDisconnected(reason: String) = Unit
            }, port = port)
            client.connect(InetAddress.getByName("127.0.0.1"), "Guest", "🙂")

            val welcome = withTimeout(5000) { welcomeReceived.await() }
            assertEquals(1, welcome.getInt("seat"))
            assertEquals("Guest", welcome.getJSONObject("room").getJSONArray("players")
                .getJSONObject(0).getString("name"))

            assertTrue(client.send(Protocol.play(2, "GREEN")))
            val action = withTimeout(5000) { serverMessage.await() }
            assertEquals(Protocol.TYPE_PLAY, Protocol.typeOf(action))
            assertEquals(1, serverSeat)
            assertEquals(2, action.getInt("index"))
            assertEquals("GREEN", action.getString("color"))

            client.close()
            server.closeAll()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun protocolRoundTrip() {
        val join = Protocol.decode(Protocol.join("A", "😎"))!!
        assertEquals(Protocol.TYPE_JOIN, Protocol.typeOf(join))
        assertEquals("A", join.getString("name"))

        val uno = Protocol.decode(Protocol.uno(3))!!
        assertEquals(Protocol.TYPE_UNO, Protocol.typeOf(uno))
        assertEquals(3, uno.getInt("target"))

        val challenge = Protocol.decode(Protocol.challenge(false))!!
        assertEquals(Protocol.TYPE_CHALLENGE, Protocol.typeOf(challenge))
        assertEquals(false, challenge.getBoolean("accept"))

        val state = Protocol.decode(Protocol.state("{\"a\":1}"))!!
        assertEquals("{\"a\":1}", state.getString("state"))
    }

    @Test
    fun protocolCarriesMultiplayerRoomAndActionMessages() {
        val swap = Protocol.decode(Protocol.swap(2))!!
        assertEquals(Protocol.TYPE_SWAP, Protocol.typeOf(swap))
        assertEquals(2, swap.getInt("target"))

        val roulette = Protocol.decode(Protocol.roulette("RED"))!!
        assertEquals(Protocol.TYPE_ROULETTE, Protocol.typeOf(roulette))
        assertEquals("RED", roulette.getString("color"))

        val next = Protocol.decode(Protocol.nextRound())!!
        assertEquals(Protocol.TYPE_NEXT_ROUND, Protocol.typeOf(next))

        val draw = Protocol.decode(Protocol.draw())!!
        assertEquals(Protocol.TYPE_DRAW, Protocol.typeOf(draw))
        val pass = Protocol.decode(Protocol.pass())!!
        assertEquals(Protocol.TYPE_PASS, Protocol.typeOf(pass))

        val players = JSONArray().put(
            Protocol.roomPlayer(0, "Host", "😎", isHost = true, isBot = false),
        ).put(
            Protocol.roomPlayer(1, "Guest", "🙂", isHost = false, isBot = false),
        )
        val config = Protocol.configJson(
            playerCount = 3,
            startingHand = 7,
            difficulty = "HARD",
            turnSeconds = 15,
            mode = "NO_MERCY",
        )
        val start = Protocol.decode(Protocol.start(1, config, players))!!
        assertEquals(Protocol.TYPE_START, Protocol.typeOf(start))
        assertEquals(1, start.getInt("seat"))
        assertEquals(15, start.getJSONObject("config").getInt("turnSeconds"))
        assertEquals("NO_MERCY", start.getJSONObject("config").getString("mode"))
        assertEquals(2, start.getJSONArray("players").length())

        val room = Protocol.decode(Protocol.room(players))!!
        assertEquals(Protocol.TYPE_ROOM, Protocol.typeOf(room))
        assertEquals(2, room.getJSONArray("players").length())

        val kick = Protocol.decode(Protocol.kick("full"))!!
        assertEquals(Protocol.TYPE_KICK, Protocol.typeOf(kick))
        assertEquals("full", kick.getString("reason"))

        val ping = Protocol.decode(Protocol.ping())!!
        assertEquals(Protocol.TYPE_PING, Protocol.typeOf(ping))

        // 非法 / 缺字段的行直接丢弃，不能把脏数据交给路由层。
        assertEquals(null, Protocol.decode("not json"))
        assertEquals(null, Protocol.decode("{}"))
        assertEquals(null, Protocol.decode("[]"))
    }

    @Test
    fun twoGuestsRouteActionsAndPerSeatSnapshotsOverTcp() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val serverMessages = LinkedBlockingQueue<Pair<Int, JSONObject>>()
        val disconnectedSeats = LinkedBlockingQueue<Int>()
        val nextSeat = java.util.concurrent.atomic.AtomicInteger(0)
        val server = UnoServer(scope, object : UnoServer.Callbacks {
            override fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int {
                if (nextSeat.get() >= 2) {
                    reply(Protocol.kick("full"))
                    return -1
                }
                val seat = nextSeat.incrementAndGet()
                reply(Protocol.welcome(seat, JSONObject().put("name", "Room")))
                return seat
            }

            override fun onClientMessage(seat: Int, json: JSONObject) {
                serverMessages.put(seat to json)
            }

            override fun onClientDisconnected(seat: Int) {
                disconnectedSeats.put(seat)
            }
        }, port = port)
        server.start()
        delay(300)

        val welcome1 = CompletableDeferred<JSONObject>()
        val welcome2 = CompletableDeferred<JSONObject>()
        val guest1States = LinkedBlockingQueue<JSONObject>()
        val guest2States = LinkedBlockingQueue<JSONObject>()
        val guest1Rooms = LinkedBlockingQueue<JSONObject>()
        val guest2Rooms = LinkedBlockingQueue<JSONObject>()
        val client1 = UnoClient(scope, object : UnoClient.Callbacks {
            override fun onMessage(json: JSONObject) {
                when (Protocol.typeOf(json)) {
                    Protocol.TYPE_WELCOME -> welcome1.complete(json)
                    Protocol.TYPE_STATE -> guest1States.put(json)
                    Protocol.TYPE_ROOM -> guest1Rooms.put(json)
                }
            }

            override fun onDisconnected(reason: String) = Unit
        }, port = port)
        val client2 = UnoClient(scope, object : UnoClient.Callbacks {
            override fun onMessage(json: JSONObject) {
                when (Protocol.typeOf(json)) {
                    Protocol.TYPE_WELCOME -> welcome2.complete(json)
                    Protocol.TYPE_STATE -> guest2States.put(json)
                    Protocol.TYPE_ROOM -> guest2Rooms.put(json)
                }
            }

            override fun onDisconnected(reason: String) = Unit
        }, port = port)

        try {
            client1.connect(InetAddress.getByName("127.0.0.1"), "A", "🙂")
            assertEquals(1, withTimeout(5000) { welcome1.await() }.getInt("seat"))
            client2.connect(InetAddress.getByName("127.0.0.1"), "B", "😎")
            assertEquals(2, withTimeout(5000) { welcome2.await() }.getInt("seat"))
            // 等服务器把两个连接登记进 clients 表再下发。
            delay(200)

            // 客人上行消息按连接座位归属，不需要消息体自带座位号。
            assertTrue(client1.send(Protocol.play(1, "GREEN")))
            assertTrue(client2.send(Protocol.roulette("RED")))
            val first = serverMessages.poll(5, TimeUnit.SECONDS)
            val second = serverMessages.poll(5, TimeUnit.SECONDS)
            assertNotNull(first)
            assertNotNull(second)
            val bySeat = listOf(first!!, second!!).associateBy({ it.first }, { it.second })
            assertEquals(Protocol.TYPE_PLAY, Protocol.typeOf(bySeat[1]!!))
            assertEquals(1, bySeat[1]!!.getInt("index"))
            assertEquals("GREEN", bySeat[1]!!.getString("color"))
            assertEquals(Protocol.TYPE_ROULETTE, Protocol.typeOf(bySeat[2]!!))
            assertEquals("RED", bySeat[2]!!.getString("color"))

            // 房主按座位单发各自的脱敏快照，两边不能串。
            server.send(1, Protocol.state("{\"seat\":1}"))
            server.send(2, Protocol.state("{\"seat\":2}"))
            val state1 = guest1States.poll(5, TimeUnit.SECONDS)
            val state2 = guest2States.poll(5, TimeUnit.SECONDS)
            assertNotNull(state1)
            assertNotNull(state2)
            assertEquals("{\"seat\":1}", state1!!.getString("state"))
            assertEquals("{\"seat\":2}", state2!!.getString("state"))
            delay(100)
            assertTrue(guest1States.isEmpty())
            assertTrue(guest2States.isEmpty())

            // 广播房间更新时两个客人都收到。
            val room = JSONArray().put(
                Protocol.roomPlayer(1, "A", "🙂", isHost = false, isBot = false),
            )
            server.broadcast(Protocol.room(room))
            assertNotNull(guest1Rooms.poll(5, TimeUnit.SECONDS))
            assertNotNull(guest2Rooms.poll(5, TimeUnit.SECONDS))

            // 2 号断开连接后，服务器按连接座位回调离开。
            client2.close()
            assertEquals(2, disconnectedSeats.poll(5, TimeUnit.SECONDS))
        } finally {
            client1.close()
            client2.close()
            server.closeAll()
            scope.cancel()
        }
    }
}
