package com.hfq.uno.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 房主侧 TCP 服务：等待室接受加入并分配座位，开局后连接-座位绑定不变。
 * 消息为一行 JSON；可广播给所有客人，也可按座位单发。
 */
class UnoServer(
    private val scope: CoroutineScope,
    private val callbacks: Callbacks,
    private val port: Int = WifiDirectController.GAME_PORT,
) {
    interface Callbacks {
        fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int
        fun onClientMessage(seat: Int, json: org.json.JSONObject)
        fun onClientDisconnected(seat: Int)
    }

    private class Client(val socket: Socket, val writer: BufferedWriter)

    private val running = AtomicBoolean(false)
    private var socket: ServerSocket? = null
    private val clients = ConcurrentHashMap<Int, Client>()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                val server = ServerSocket(port)
                socket = server
                while (running.get()) {
                    val client = runCatching { server.accept() }.getOrNull() ?: break
                    handleClient(client)
                }
            } catch (t: Throwable) {
                if (running.get()) callbacks.onClientDisconnected(-1)
            }
        }
        scope.launch(Dispatchers.IO) {
            while (running.get()) {
                kotlinx.coroutines.delay(HEARTBEAT_MS)
                if (clients.isNotEmpty()) broadcast(Protocol.ping())
            }
        }
    }

    private fun handleClient(raw: Socket) {
        scope.launch(Dispatchers.IO) {
            var seat = -1
            try {
                raw.soTimeout = CONNECT_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(raw.getInputStream(), Charsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(raw.getOutputStream(), Charsets.UTF_8))
                val first = reader.readLine() ?: return@launch
                val hello = Protocol.decode(first) ?: return@launch
                if (Protocol.typeOf(hello) != Protocol.TYPE_JOIN) return@launch
                raw.soTimeout = 0
                seat = callbacks.onJoinRequested(
                    hello.optString("name"),
                    hello.optString("avatar"),
                ) { reply -> synchronized(writer) { writer.write(reply); writer.flush() } }
                if (seat < 0) {
                    runCatching { raw.close() }
                    return@launch
                }
                clients[seat] = Client(raw, writer)
                while (true) {
                    val line = reader.readLine() ?: break
                    val msg = Protocol.decode(line) ?: continue
                    callbacks.onClientMessage(seat, msg)
                }
            } catch (t: Throwable) {
                // 读断后统一走离开流程。
            } finally {
                if (seat >= 0) {
                    clients.remove(seat)
                    callbacks.onClientDisconnected(seat)
                }
                runCatching { raw.close() }
            }
        }
    }

    fun send(seat: Int, message: String): Boolean {
        val conn = clients[seat] ?: return false
        val ok = runCatching {
            synchronized(conn.writer) {
                conn.writer.write(message)
                conn.writer.flush()
            }
        }.isSuccess
        if (!ok) runCatching { conn.socket.close() }
        return ok
    }

    fun broadcast(message: String) {
        clients.keys.toList().forEach { seat -> send(seat, message) }
    }

    fun closeAll() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        clients.values.forEach { runCatching { it.socket.close() } }
        clients.clear()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8000
        private const val HEARTBEAT_MS = 15_000L
    }
}
