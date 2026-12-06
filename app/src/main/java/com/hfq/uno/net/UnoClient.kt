package com.hfq.uno.net

import android.util.Log
import com.hfq.uno.R
import com.hfq.uno.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/** 客人侧 TCP 连接：先发 join，之后等待房主下行；发送走队列，按序写出。 */
class UnoClient(
    private val scope: CoroutineScope,
    private val callbacks: Callbacks,
    private val port: Int = WifiDirectController.GAME_PORT,
) {
    interface Callbacks {
        fun onMessage(json: org.json.JSONObject)
        fun onDisconnected(reason: String)
    }

    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private val closed = AtomicBoolean(false)
    private val outgoing = Channel<String>(Channel.UNLIMITED)

    fun connect(address: InetAddress, name: String, avatar: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val sock = Socket()
                sock.soTimeout = READ_TIMEOUT_MS
                sock.connect(java.net.InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
                socket = sock
                val w = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
                writer = w
                startWriterLoop()
                if (!send(Protocol.join(name, avatar))) return@launch
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    val msg = Protocol.decode(line) ?: continue
                    callbacks.onMessage(msg)
                }
                if (!closed.get()) callbacks.onDisconnected(tr(R.string.net_disconnected))
            } catch (t: java.net.SocketTimeoutException) {
                if (!closed.get()) callbacks.onDisconnected(tr(R.string.net_heartbeat_timeout))
            } catch (t: Throwable) {
                if (!closed.get()) callbacks.onDisconnected(
                    tr(R.string.net_connect_host_failed, t.message ?: tr(R.string.net_network_error)),
                )
            }
        }
    }

    fun send(message: String): Boolean {
        if (closed.get()) return false
        return outgoing.trySend(message).isSuccess
    }

    private fun startWriterLoop() {
        scope.launch(Dispatchers.IO) {
            for (msg in outgoing) {
                val w = writer ?: break
                val ok = runCatching {
                    synchronized(w) {
                        w.write(msg)
                        w.flush()
                    }
                }.isSuccess
                if (!ok) {
                    Log.w("UnoMp", "client write failed, dropping connection")
                    break
                }
            }
        }
    }

    fun close() {
        closed.set(true)
        outgoing.close()
        runCatching { socket?.close() }
        socket = null
        writer = null
    }

    companion object {
        private const val READ_TIMEOUT_MS = 45_000
        private const val CONNECT_TIMEOUT_MS = 8_000
    }
}
