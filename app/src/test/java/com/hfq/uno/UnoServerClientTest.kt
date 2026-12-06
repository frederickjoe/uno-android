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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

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
}
