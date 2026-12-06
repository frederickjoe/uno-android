package com.hfq.uno.net

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.MacAddress
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.hfq.uno.R
import com.hfq.uno.i18n.tr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 搜索到的可加入 UNO 房间。 */
data class P2pRoom(
    val deviceAddress: String,
    val roomName: String,
    val hostName: String,
    val seats: Int,
    val humansJoined: Int,
    val bots: Int,
    val lastSeenMs: Long = 0,
)

data class P2pPeer(
    val deviceAddress: String,
    val deviceName: String,
    val status: Int,
)

/**
 * WiFi Direct 封装：房主建组并用 DNS-SD 广播；客人搜服务并连组。
 * 建组成功后房主是 Group Owner，客人在 onGroupReady 里拿 Owner 地址连 TCP。
 */
class WifiDirectController(
    private val context: Context,
    private val listener: Listener,
) {
    interface Listener {
        fun onP2pEnabled(enabled: Boolean)
        fun onRoomsChanged(rooms: List<P2pRoom>)
        fun onPeersChanged(peers: List<P2pPeer>)
        fun onGroupReady(info: WifiP2pInfo)
        fun onGroupDissolved()
        fun onError(message: String)
    }

    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var registered = false
    private var advertising = false
    private var discovering = false
    private var currentInstanceName: String? = null
    private var currentTxt: Map<String, String> = emptyMap()

    private val rooms = LinkedHashMap<String, P2pRoom>()
    private val _roomsFlow = MutableStateFlow<List<P2pRoom>>(emptyList())
    val roomsFlow: StateFlow<List<P2pRoom>> = _roomsFlow

    private val _peersFlow = MutableStateFlow<List<P2pPeer>>(emptyList())
    val peersFlow: StateFlow<List<P2pPeer>> = _peersFlow

    private val peerListListener = WifiP2pManager.PeerListListener { peers ->
        val list = peers.deviceList.map { d ->
            P2pPeer(
                deviceAddress = d.deviceAddress,
                deviceName = d.deviceName.ifBlank { tr(R.string.net_unnamed_device) },
                status = d.status,
            )
        }
        Log.d(TAG, "peers=${list.map { "${it.deviceName}(${it.status})" }}")
        _peersFlow.value = list
        listener.onPeersChanged(list)
    }

    @SuppressLint("MissingPermission")
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val enabled = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED,
                    ) == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    Log.d(TAG, "p2p state enabled=$enabled")
                    listener.onP2pEnabled(enabled)
                    if (!enabled) {
                        rooms.clear()
                        _roomsFlow.value = emptyList()
                    }
                }

                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (discovering) runCatching { manager?.requestPeers(channel, peerListListener) }
                }

                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val info = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
                    val networkInfo = intent.getParcelableExtra<android.net.NetworkInfo>(
                        WifiP2pManager.EXTRA_NETWORK_INFO,
                    )
                    val connected = networkInfo?.isConnected == true
                    Log.d(
                        TAG,
                        "p2p conn formed=${info?.groupFormed} owner=${info?.isGroupOwner} " +
                            "addr=${info?.groupOwnerAddress} connected=$connected",
                    )
                    if (connected && info != null && info.groupFormed) {
                        listener.onGroupReady(info)
                    } else if (!connected) {
                        listener.onGroupDissolved()
                    }
                }
            }
        }
    }

    private val serviceListener = object : WifiP2pManager.DnsSdServiceResponseListener {
        override fun onDnsSdServiceAvailable(
            instanceName: String,
            registrationType: String,
            sourceDevice: WifiP2pDevice,
        ) {
            Log.d(TAG, "svc available $instanceName from ${sourceDevice.deviceName}")
        }
    }

    private val txtListener = object : WifiP2pManager.DnsSdTxtRecordListener {
        override fun onDnsSdTxtRecordAvailable(
            fullDomainName: String,
            txtRecord: Map<String, String>,
            sourceDevice: WifiP2pDevice,
        ) {
            Log.d(TAG, "txt record $txtRecord from ${sourceDevice.deviceName}")
            val room = P2pRoom(
                deviceAddress = sourceDevice.deviceAddress,
                roomName = txtRecord["n"].orEmpty().ifEmpty { tr(R.string.net_game_name) },
                hostName = txtRecord["h"].orEmpty(),
                seats = txtRecord["s"]?.toIntOrNull() ?: 0,
                humansJoined = txtRecord["j"]?.toIntOrNull() ?: 0,
                bots = txtRecord["b"]?.toIntOrNull() ?: 0,
                lastSeenMs = android.os.SystemClock.elapsedRealtime(),
            )
            rooms[sourceDevice.deviceAddress] = room
            _roomsFlow.value = rooms.values.toList()
        }
    }

    fun start() {
        if (manager == null) {
            listener.onError(tr(R.string.net_no_wifi_direct))
            return
        }
        if (channel == null) {
            channel = manager.initialize(context, context.mainLooper, null)
        }
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
    }

    fun stop() {
        stopAdvertising()
        stopDiscovery()
        runCatching { manager?.removeGroup(channel, null) }
        if (registered) {
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
    }

    // ---------- 房主：广播房间 ----------

    @SuppressLint("MissingPermission")
    fun advertiseRoom(roomName: String, hostName: String, seats: Int, humansJoined: Int, bots: Int) {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (advertising && currentInstanceName != null) {
            runCatching {
                mgr.removeLocalService(
                    ch,
                    WifiP2pDnsSdServiceInfo.newInstance(currentInstanceName!!, SERVICE_TYPE, currentTxt),
                    null,
                )
            }
        }
        currentTxt = mapOf(
            "n" to roomName.take(60),
            "h" to hostName.take(40),
            "s" to seats.toString(),
            "j" to humansJoined.toString(),
            "b" to bots.toString(),
        )
        val instance = "uno" + (roomName.hashCode().toUInt() and 0xFFFFu)
        currentInstanceName = instance
        val serviceInfo = WifiP2pDnsSdServiceInfo.newInstance(instance, SERVICE_TYPE, currentTxt)
        Log.d(TAG, "advertise room instance=$instance txt=$currentTxt")
        mgr.addLocalService(ch, serviceInfo, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                advertising = true
            }

            override fun onFailure(reason: Int) {
                listener.onError(tr(R.string.net_broadcast_failed, reasonText(reason)))
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun refreshAdvertisedRoom(humansJoined: Int) {
        if (!advertising || currentInstanceName == null) return
        val mgr = manager ?: return
        val ch = channel ?: return
        val instance = currentInstanceName!!
        mgr.removeLocalService(ch, WifiP2pDnsSdServiceInfo.newInstance(instance, SERVICE_TYPE, currentTxt), null)
        val txt = currentTxt + mapOf("j" to humansJoined.toString())
        currentTxt = txt
        mgr.addLocalService(
            ch,
            WifiP2pDnsSdServiceInfo.newInstance(instance, SERVICE_TYPE, txt),
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    advertising = true
                }

                override fun onFailure(reason: Int) = Unit
            },
        )
    }

    fun stopAdvertising() {
        if (!advertising) return
        currentInstanceName?.let { instance ->
            runCatching {
                manager?.removeLocalService(
                    channel,
                    WifiP2pDnsSdServiceInfo.newInstance(instance, SERVICE_TYPE, currentTxt),
                    null,
                )
            }
        }
        advertising = false
    }

    // ---------- 客人：搜索 ----------

    @SuppressLint("MissingPermission")
    fun startDiscovery() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (discovering) return
        rooms.clear()
        _roomsFlow.value = emptyList()
        _peersFlow.value = emptyList()
        runCatching { mgr.removeGroup(ch, null) }
        mgr.setDnsSdResponseListeners(ch, serviceListener, txtListener)
        mgr.addServiceRequest(
            ch,
            WifiP2pDnsSdServiceRequest.newInstance(),
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit
                override fun onFailure(reason: Int) {
                    listener.onError(tr(R.string.net_discover_failed, reasonText(reason)))
                }
            },
        )
        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                discovering = true
            }

            override fun onFailure(reason: Int) {
                listener.onError(tr(R.string.net_search_failed, reasonText(reason)))
            }
        })
    }

    fun stopDiscovery() {
        if (!discovering) return
        discovering = false
        runCatching { manager?.clearServiceRequests(channel, null) }
        rooms.clear()
        _roomsFlow.value = emptyList()
        _peersFlow.value = emptyList()
    }

    val isDiscovering: Boolean get() = discovering

    @SuppressLint("MissingPermission")
    fun rediscoverPeers() {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (!discovering) return
        runCatching { mgr.discoverPeers(ch, null) }
    }

    fun pruneRooms() {
        val now = android.os.SystemClock.elapsedRealtime()
        val stale = rooms.filterValues { now - it.lastSeenMs > ROOM_STALE_MS }.keys.toList()
        if (stale.isNotEmpty()) {
            stale.forEach { rooms.remove(it) }
            _roomsFlow.value = rooms.values.toList()
        }
    }

    // ---------- 连接 ----------

    @SuppressLint("MissingPermission")
    fun connectTo(deviceAddress: String) {
        val mgr = manager ?: return
        val ch = channel ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            listener.onError(tr(R.string.net_android11))
            return
        }
        val config = WifiP2pConfig.Builder()
            .setDeviceAddress(MacAddress.fromString(deviceAddress))
            .build()
        mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = Unit
            override fun onFailure(reason: Int) {
                listener.onError(tr(R.string.net_connect_failed, reasonText(reason)))
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun createGroup() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching { mgr.removeGroup(ch, null) }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.postDelayed({ createGroupAttempt(mgr, ch, handler, retriesLeft = 1) }, 600)
    }

    @SuppressLint("MissingPermission")
    private fun createGroupAttempt(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        handler: android.os.Handler,
        retriesLeft: Int,
    ) {
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = Unit
            override fun onFailure(reason: Int) {
                if (reason == 2 && retriesLeft > 0) {
                    handler.postDelayed({ createGroupAttempt(mgr, ch, handler, retriesLeft - 1) }, 1200)
                } else {
                    listener.onError(tr(R.string.net_create_failed, reasonText(reason)))
                }
            }
        })
    }

    fun removeGroup() {
        runCatching { manager?.removeGroup(channel, null) }
    }

    companion object {
        private const val TAG = "UnoP2p"
        const val SERVICE_TYPE = "_uno._tcp."
        const val GAME_PORT = 48232
        private const val ROOM_STALE_MS = 60_000L

        fun reasonText(reason: Int): String = when (reason) {
            0 -> tr(R.string.net_internal_error)
            1 -> tr(R.string.net_p2p_unsupported)
            2 -> tr(R.string.net_busy)
            3 -> tr(R.string.net_missing_location)
            else -> tr(R.string.net_error_code, reason)
        }
    }
}
