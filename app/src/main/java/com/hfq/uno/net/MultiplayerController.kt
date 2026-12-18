package com.hfq.uno.net

import android.content.Context
import android.net.wifi.p2p.WifiP2pDevice
import android.util.Log
import com.hfq.uno.R
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.engine.UnoColor
import com.hfq.uno.i18n.PlayerNames
import com.hfq.uno.i18n.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

enum class MpPhase { LOBBY, HOST_WAITING, GUEST_WAITING, HOST_GAME, GUEST_GAME }

data class MpSeatUi(
    val seat: Int,
    val name: String,
    val avatar: String,
    val isHost: Boolean,
    val isBot: Boolean,
    val isMe: Boolean,
)

/**
 * 远程真人。seat 是开局后的游戏座位；connectionSeat 是 TCP 连接在等待室分配的座位。
 * 等待室有人退出留下空号时，开局会把游戏座位重新压紧成 0..n，而连接仍用旧座位通信。
 */
data class RemoteHuman(
    val seat: Int,
    val name: String,
    val avatar: String,
    val connectionSeat: Int = seat,
)

interface MpHostBridge {
    fun startMpGame(config: com.hfq.uno.engine.UnoConfig, humans: List<RemoteHuman>)
    fun applyRemotePlay(seat: Int, cardIndex: Int, color: UnoColor?, seq: Long)
    fun applyRemoteDraw(seat: Int, seq: Long)
    fun applyRemotePass(seat: Int, seq: Long)
    fun applyRemoteUno(seat: Int, targetSeat: Int)
    fun applyRemoteChallenge(seat: Int, accept: Boolean, seq: Long)
    fun applyRemoteSwap(seat: Int, targetSeat: Int, seq: Long)
    fun applyRemoteRoulette(seat: Int, color: UnoColor, seq: Long)
    fun remoteNextRound(seat: Int, seq: Long)
    fun remoteLeft(seat: Int)
}

interface MpGuestBridge {
    fun onWelcome(seat: Int, room: JSONObject)
    fun onRoomUpdate(players: JSONArray)
    fun onStartGame(seat: Int, config: JSONObject, players: JSONArray)
    fun onState(snapshot: String)
    fun onKicked(reason: String)
}

/**
 * 把一条客人上行消息落到房主桥。
 * 生产（MultiplayerController）和本机联调（HostSimulatorTest）共用这一份分发逻辑。
 */
fun dispatchHostAction(bridge: MpHostBridge, seat: Int, msg: JSONObject) {
    val seq = msg.optLong("seq", 0L)
    when (Protocol.typeOf(msg)) {
        Protocol.TYPE_PLAY -> {
            val color = msg.optString("color").takeIf { it.isNotBlank() }
                ?.let(UnoColor::fromName)
            bridge.applyRemotePlay(seat, msg.optInt("index", -1), color, seq)
        }

        Protocol.TYPE_DRAW -> bridge.applyRemoteDraw(seat, seq)
        Protocol.TYPE_PASS -> bridge.applyRemotePass(seat, seq)
        Protocol.TYPE_UNO -> bridge.applyRemoteUno(seat, msg.optInt("target", -1))
        Protocol.TYPE_CHALLENGE -> bridge.applyRemoteChallenge(seat, msg.optBoolean("accept", true), seq)
        Protocol.TYPE_SWAP -> bridge.applyRemoteSwap(seat, msg.optInt("target", -1), seq)
        Protocol.TYPE_ROULETTE -> {
            val color = UnoColor.fromName(msg.optString("color"))
            if (!color.isWild) bridge.applyRemoteRoulette(seat, color, seq)
        }
        Protocol.TYPE_NEXT_ROUND -> bridge.remoteNextRound(seat, seq)
    }
}

/**
 * 联机总控：WiFi Direct 建组/搜索 + TCP 房间 + 消息路由。
 * 房主是唯一权威端，跑引擎和机器人；客人只收脱敏快照、上行操作。
 */
class MultiplayerController(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wifi: WifiDirectController? = null
    private var server: UnoServer? = null
    private var client: UnoClient? = null

    var hostBridge: MpHostBridge? = null
    var guestBridge: MpGuestBridge? = null

    private val _phase = MutableStateFlow(MpPhase.LOBBY)
    val phase: StateFlow<MpPhase> = _phase

    private val _roomName = MutableStateFlow("")
    val roomName: StateFlow<String> = _roomName

    private val _seatList = MutableStateFlow<List<MpSeatUi>>(emptyList())
    val seatList: StateFlow<List<MpSeatUi>> = _seatList

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _mySeat = MutableStateFlow(0)
    val mySeat: StateFlow<Int> = _mySeat

    private val _rooms = MutableStateFlow<List<P2pRoom>>(emptyList())
    val rooms: StateFlow<List<P2pRoom>> = _rooms

    private val _peers = MutableStateFlow<List<P2pPeer>>(emptyList())
    val peers: StateFlow<List<P2pPeer>> = _peers

    private var roomSeats = 4
    private var roomBots = 2
    private var roomDifficulty = Difficulty.NORMAL
    private var roomTurnSeconds = 10
    private var roomMode = GameMode.CLASSIC
    private var hostName = tr(R.string.common_host)
    private var hostAvatar = "😎"
    private var roomLocked = false
    private var clientConnected = false
    private var joining = false
    private var roomEpoch = 0
    private var discoveryLoopJob: kotlinx.coroutines.Job? = null

    private val waitingGuests = ArrayList<RemoteHuman>()
    private var nextGuestSeat = 1
    /** 开局时把连接座位映射到压紧后的游戏座位。 */
    private var gameGuests: List<RemoteHuman> = emptyList()

    /**
     * 单条出站队列：快照必须按生成顺序送达。
     * 每条状态在调用方线程（主线程）同步生成，再按 FIFO 写入，避免并发 IO 抢写乱序，
     * 也避免在 IO 线程上读引擎状态（引擎只在主线程改）。
     */
    private val outbox = Channel<Pair<Int, String>>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) {
            for ((seat, message) in outbox) {
                server?.send(seat, message)
            }
        }
    }

    private fun sendToGuest(seat: Int, message: String) {
        outbox.trySend(seat to message)
    }

    fun showError(msg: String) {
        _error.value = msg
        scope.launch {
            delay(5000)
            if (_error.value == msg) _error.value = null
        }
    }

    private fun clearError() {
        _error.value = null
    }

    private fun ensureWifi(): WifiDirectController? {
        wifi?.let { return it }
        val controller = WifiDirectController(appContext, object : WifiDirectController.Listener {
            override fun onP2pEnabled(enabled: Boolean) {
                if (!enabled) showError(tr(R.string.net_wifi_off))
            }

            override fun onRoomsChanged(rooms: List<P2pRoom>) {
                _rooms.value = rooms
            }

            override fun onPeersChanged(peers: List<P2pPeer>) {
                _peers.value = peers.filter {
                    it.status == WifiP2pDevice.AVAILABLE || it.status == WifiP2pDevice.INVITED
                }
            }

            override fun onGroupReady(info: android.net.wifi.p2p.WifiP2pInfo) {
                if (info.isGroupOwner) {
                    if (_phase.value == MpPhase.HOST_WAITING) {
                        server?.start()
                        advertiseCurrentRoom()
                    }
                    return
                }
                if (joining && !clientConnected) {
                    val owner = info.groupOwnerAddress
                    if (owner != null) {
                        clientConnected = true
                        val (name, avatar) = guestIdentity()
                        client?.connect(owner, name, avatar)
                    }
                }
            }

            override fun onGroupDissolved() = Unit

            override fun onError(message: String) {
                showError(message)
            }
        })
        wifi = controller
        controller.start()
        return controller
    }

    // ---------- 房主 ----------

    fun createRoom(
        roomName: String,
        name: String,
        avatar: String,
        seats: Int,
        bots: Int,
        difficulty: Difficulty,
        turnSeconds: Int = 10,
        mode: GameMode = GameMode.CLASSIC,
    ) {
        clearError()
        val w = ensureWifi() ?: return
        roomSeats = seats.coerceIn(2, 12)
        roomBots = bots.coerceIn(0, roomSeats - 1)
        roomDifficulty = difficulty
        roomTurnSeconds = turnSeconds.coerceIn(5, 60)
        roomMode = mode
        hostName = name
        hostAvatar = avatar
        _roomName.value = roomName
        waitingGuests.clear()
        nextGuestSeat = 1
        roomLocked = false
        roomEpoch++
        server = UnoServer(scope, serverCallbacks)
        _phase.value = MpPhase.HOST_WAITING
        _mySeat.value = 0
        updateSeatList()
        w.createGroup()
    }

    private fun advertiseCurrentRoom() {
        wifi?.advertiseRoom(
            roomName = _roomName.value,
            hostName = hostName,
            seats = roomSeats,
            humansJoined = waitingGuests.size + 1,
            bots = roomBots,
        )
    }

    private val serverCallbacks = object : UnoServer.Callbacks {
        override fun onJoinRequested(name: String, avatar: String, reply: (String) -> Unit): Int {
            synchronized(waitingGuests) {
                if (roomLocked || _phase.value != MpPhase.HOST_WAITING) {
                    reply(Protocol.kick(tr(R.string.net_game_started)))
                    return -1
                }
                if (waitingGuests.size + 1 + roomBots > roomSeats) {
                    reply(Protocol.kick(tr(R.string.net_room_full)))
                    return -1
                }
                val seat = nextGuestSeat++
                waitingGuests.add(
                    RemoteHuman(
                        seat,
                        name.ifBlank { PlayerNames.random() }.take(16),
                        avatar.ifBlank { "🙂" }.take(8),
                    ),
                )
                val room = roomPlayersJson()
                reply(Protocol.welcome(seat, room))
                updateSeatList()
                scope.launch(Dispatchers.IO) {
                    server?.broadcast(Protocol.room(room.getJSONArray("players")))
                }
                advertiseCurrentRoom()
                return seat
            }
        }

        override fun onClientMessage(seat: Int, json: JSONObject) {
            scope.launch(Dispatchers.Main) { handleClientMessage(seat, json) }
        }

        override fun onClientDisconnected(seat: Int) {
            if (seat < 0) return
            scope.launch(Dispatchers.Main) { handleGuestDisconnected(seat) }
        }
    }

    private fun handleClientMessage(connectionSeat: Int, msg: JSONObject) {
        val bridge = hostBridge ?: return
        dispatchHostAction(bridge, gameSeatOf(connectionSeat), msg)
    }

    private fun handleGuestDisconnected(seat: Int) {
        when (_phase.value) {
            MpPhase.HOST_WAITING -> {
                synchronized(waitingGuests) { waitingGuests.removeAll { it.connectionSeat == seat } }
                updateSeatList()
                scope.launch(Dispatchers.IO) {
                    server?.broadcast(Protocol.room(roomPlayersJson().getJSONArray("players")))
                }
                advertiseCurrentRoom()
            }

            MpPhase.HOST_GAME -> {
                val gameSeat = gameSeatOf(seat)
                gameGuests = gameGuests.filterNot { it.connectionSeat == seat }
                hostBridge?.remoteLeft(gameSeat)
            }

            else -> Unit
        }
    }

    private fun gameSeatOf(connectionSeat: Int): Int =
        gameGuests.firstOrNull { it.connectionSeat == connectionSeat }?.seat ?: connectionSeat

    fun hostStartGame() {
        if (_phase.value != MpPhase.HOST_WAITING || roomLocked) return
        val bridge = hostBridge
        if (bridge == null) {
            showError(tr(R.string.net_not_ready))
            return
        }
        val joined = synchronized(waitingGuests) { waitingGuests.sortedBy { it.connectionSeat } }
        // 把等待室可能留下的空座位压紧：host 固定 0，客人 1..n，机器人接在后面。
        val humans = joined.mapIndexed { index, h ->
            RemoteHuman(
                seat = index + 1,
                name = h.name,
                avatar = h.avatar,
                connectionSeat = h.connectionSeat,
            )
        }
        val total = humans.size + 1 + roomBots
        if (total < 2) {
            showError(tr(R.string.net_need_two_players))
            return
        }
        roomLocked = true
        val epoch = roomEpoch
        gameGuests = humans
        wifi?.stopAdvertising()
        val humansTotal = humans.size + 1
        val config = com.hfq.uno.engine.UnoConfig(
            playerCount = total,
            startingHand = 7,
            difficulty = roomDifficulty,
            turnSeconds = roomTurnSeconds,
            mode = roomMode,
        )
        val configJson = Protocol.configJson(
            total,
            7,
            roomDifficulty.name,
            roomTurnSeconds,
            roomMode.name,
        )
        val playersJson = JSONArray()
        playersJson.put(Protocol.roomPlayer(0, hostName, hostAvatar, isHost = true, isBot = false))
        humans.forEach { h ->
            playersJson.put(Protocol.roomPlayer(h.seat, h.name, h.avatar, isHost = false, isBot = false))
        }
        val botNames = botNamePool()
        repeat(roomBots) { i ->
            playersJson.put(
                Protocol.roomPlayer(
                    humansTotal + i,
                    botNames.getOrElse(i) { tr(R.string.bot_name, i + 1) },
                    PlayerNames.botAvatars()[i % PlayerNames.botAvatars().size],
                    isHost = false,
                    isBot = true,
                ),
            )
        }
        scope.launch(Dispatchers.IO) {
            humans.forEach { h ->
                if (epoch != roomEpoch) return@launch
                sendToGuest(h.connectionSeat, Protocol.start(h.seat, configJson, playersJson))
            }
            scope.launch(Dispatchers.Main) {
                if (epoch != roomEpoch || _phase.value != MpPhase.HOST_WAITING) return@launch
                bridge.startMpGame(config, humans)
                _phase.value = MpPhase.HOST_GAME
            }
        }
    }

    // ---------- 客人 ----------

    fun startDiscovery() {
        clearError()
        val w = ensureWifi() ?: return
        client = client ?: UnoClient(scope, clientCallbacks)
        w.startDiscovery()
        discoveryLoopJob?.cancel()
        discoveryLoopJob = scope.launch {
            while (true) {
                delay(5000)
                if (_phase.value == MpPhase.LOBBY && !joining) refreshRooms()
            }
        }
    }

    fun joinRoom(deviceAddress: String) {
        clearError()
        joining = true
        wifi?.connectTo(deviceAddress)
        scope.launch {
            delay(20_000)
            if (joining && _phase.value == MpPhase.LOBBY) {
                joining = false
                showError(tr(R.string.net_join_timeout))
                wifi?.removeGroup()
            }
        }
    }

    fun debugAutoJoin() {
        scope.launch {
            startDiscovery()
            val deadline = android.os.SystemClock.elapsedRealtime() + 60_000
            while (android.os.SystemClock.elapsedRealtime() < deadline && !joining) {
                val addr = _rooms.value.firstOrNull()?.deviceAddress
                    ?: _peers.value.firstOrNull()?.deviceAddress
                if (addr != null) {
                    Log.d("UnoMp", "debugAutoJoin -> $addr")
                    joinRoom(addr)
                    return@launch
                }
                delay(1200)
            }
            if (!joining) Log.e("UnoMp", tr(R.string.net_debug_auto_join_timeout))
        }
    }

    /**
     * 仅 debug：绕过 WiFi Direct 与服务发现，直接连指定 IP 的房主
     * （本机跑模拟房主 + adb reverse tcp:48232 联调客人端用）。
     */
    fun debugConnectDirect(host: String) {
        clearError()
        val address = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return
        val c = client ?: UnoClient(scope, clientCallbacks).also { client = it }
        clientConnected = true
        joining = true
        _phase.value = MpPhase.LOBBY
        val (name, avatar) = guestIdentity()
        Log.d("UnoMp", "debugConnectDirect -> $address")
        c.connect(address, name, avatar)
    }

    fun refreshRooms() {
        val w = wifi ?: return
        if (w.isDiscovering) {
            w.rediscoverPeers()
            w.pruneRooms()
        }
    }

    fun stopScanning() {
        joining = false
        wifi?.stopDiscovery()
    }

    private fun guestIdentity(): Pair<String, String> {
        val prefs = appContext.getSharedPreferences("uno_lobby", Context.MODE_PRIVATE)
        val name = PlayerNames.resolveSaved(prefs.getString("nickname", ""))
        val avatar = prefs.getString("avatar", "").orEmpty().ifBlank { "🙂" }
        return name to avatar
    }

    private val clientCallbacks = object : UnoClient.Callbacks {
        override fun onMessage(json: JSONObject) {
            scope.launch(Dispatchers.Main) { handleHostMessage(json) }
        }

        override fun onDisconnected(reason: String) {
            scope.launch(Dispatchers.Main) {
                if (_phase.value == MpPhase.GUEST_WAITING || _phase.value == MpPhase.GUEST_GAME) {
                    guestBridge?.onKicked(reason)
                    showError(reason)
                    leaveRoom()
                }
            }
        }
    }

    private fun handleHostMessage(msg: JSONObject) {
        val bridge = guestBridge
        Log.d("UnoMp", "guest recv ${Protocol.typeOf(msg)}")
        when (Protocol.typeOf(msg)) {
            Protocol.TYPE_WELCOME -> {
                joining = false
                _phase.value = MpPhase.GUEST_WAITING
                _mySeat.value = msg.optInt("seat", -1)
                val room = msg.optJSONObject("room") ?: JSONObject()
                _roomName.value = room.optString("name")
                _seatList.value = newSeatUiList(room.optJSONArray("players") ?: JSONArray())
                bridge?.onWelcome(_mySeat.value, room)
            }

            Protocol.TYPE_ROOM -> {
                val players = msg.optJSONArray("players") ?: JSONArray()
                if (_phase.value == MpPhase.GUEST_WAITING) _seatList.value = newSeatUiList(players)
                bridge?.onRoomUpdate(players)
            }

            Protocol.TYPE_START -> {
                val seat = msg.optInt("seat", _mySeat.value)
                _mySeat.value = seat
                _phase.value = MpPhase.GUEST_GAME
                wifi?.stopDiscovery()
                bridge?.onStartGame(
                    seat,
                    msg.optJSONObject("config") ?: JSONObject(),
                    msg.optJSONArray("players") ?: JSONArray(),
                )
            }

            Protocol.TYPE_STATE -> bridge?.onState(msg.optString("state"))
            Protocol.TYPE_KICK -> {
                guestBridge?.onKicked(msg.optString("reason"))
                showError(msg.optString("reason").ifBlank { tr(R.string.net_room_dissolved) })
                leaveRoom()
            }
        }
    }

    // ---------- 等待室 ----------

    /** 等待室/开局广播里给机器人用的名字，排除真人昵称，避免出现「机器人 11」。 */
    private fun botNamePool(): List<String> {
        val used = HashSet<String>()
        used += hostName
        synchronized(waitingGuests) { waitingGuests.forEach { used += it.name } }
        return PlayerNames.botPoolOrdered().filter { used.add(it) }
    }

    private fun roomPlayersJson(): JSONObject {
        val players = JSONArray()
        players.put(Protocol.roomPlayer(0, hostName, hostAvatar, isHost = true, isBot = false))
        synchronized(waitingGuests) {
            waitingGuests.forEach { g ->
                players.put(Protocol.roomPlayer(g.seat, g.name, g.avatar, isHost = false, isBot = false))
            }
        }
        val botNames = botNamePool()
        botSeats().forEachIndexed { i, seat ->
            players.put(
                Protocol.roomPlayer(
                    seat,
                    botNames.getOrElse(i) { tr(R.string.bot_name, i + 1) },
                    PlayerNames.botAvatars()[i % PlayerNames.botAvatars().size],
                    isHost = false,
                    isBot = true,
                ),
            )
        }
        return JSONObject().put("name", _roomName.value).put("players", players)
    }

    /** 等待室展示用：机器人填进 host/客人没占的空座位，避免客人退出后出现重复座位号。 */
    private fun botSeats(): List<Int> {
        val occupied = HashSet<Int>()
        occupied += 0
        synchronized(waitingGuests) { waitingGuests.forEach { occupied += it.seat } }
        return (1 until roomSeats).filter { it !in occupied }.take(roomBots)
    }

    private fun updateSeatList() {
        if (_phase.value != MpPhase.HOST_WAITING) return
        val list = ArrayList<MpSeatUi>()
        list.add(MpSeatUi(0, hostName, hostAvatar, isHost = true, isBot = false, isMe = true))
        synchronized(waitingGuests) {
            waitingGuests.forEach { g ->
                list.add(MpSeatUi(g.seat, g.name, g.avatar, isHost = false, isBot = false, isMe = false))
            }
        }
        val botNames = botNamePool()
        botSeats().forEachIndexed { i, seat ->
            list.add(
                MpSeatUi(
                    seat,
                    botNames.getOrElse(i) { tr(R.string.bot_name, i + 1) },
                    PlayerNames.botAvatars()[i % PlayerNames.botAvatars().size],
                    isHost = false,
                    isBot = true,
                    isMe = false,
                ),
            )
        }
        _seatList.value = list
    }

    private fun newSeatUiList(players: JSONArray): List<MpSeatUi> {
        val list = ArrayList<MpSeatUi>()
        for (i in 0 until players.length()) {
            val p = players.optJSONObject(i) ?: continue
            list.add(
                MpSeatUi(
                    seat = p.optInt("seat"),
                    name = p.optString("name"),
                    avatar = p.optString("avatar"),
                    isHost = p.optBoolean("host"),
                    isBot = p.optBoolean("bot"),
                    isMe = p.optInt("seat") == _mySeat.value,
                ),
            )
        }
        return list
    }

    fun guestRoomUpdated(players: JSONArray) {
        if (_phase.value != MpPhase.GUEST_WAITING) return
        _seatList.value = newSeatUiList(players)
    }

    // ---------- 对局广播 ----------

    /** 房主按每个客人的游戏座位生成脱敏快照，并沿其 TCP 连接座位广播。 */
    fun broadcastState(buildForSeat: (Int) -> String) {
        if (server == null) return
        val guests = gameGuests
        if (guests.isEmpty()) return
        // 在主线程同步生成全部快照：引擎状态只在主线程读，而且这一批必须是同一时刻的状态。
        guests.forEach { g ->
            sendToGuest(g.connectionSeat, Protocol.state(buildForSeat(g.seat)))
        }
    }

    // ---------- 客人的上行动作 ----------

    fun guestPlay(cardIndex: Int, color: String?, seq: Long): Boolean =
        client?.send(Protocol.play(cardIndex, color, seq)) ?: false

    fun guestDraw(seq: Long): Boolean = client?.send(Protocol.draw(seq)) ?: false

    fun guestPass(seq: Long): Boolean = client?.send(Protocol.pass(seq)) ?: false

    fun guestUno(targetSeat: Int): Boolean = client?.send(Protocol.uno(targetSeat)) ?: false

    fun guestChallenge(accept: Boolean, seq: Long): Boolean =
        client?.send(Protocol.challenge(accept, seq)) ?: false

    fun guestSwapTarget(targetSeat: Int, seq: Long): Boolean =
        client?.send(Protocol.swap(targetSeat, seq)) ?: false

    fun guestRoulette(color: String, seq: Long): Boolean =
        client?.send(Protocol.roulette(color, seq)) ?: false

    fun guestNextRound(seq: Long): Boolean = client?.send(Protocol.nextRound(seq)) ?: false

    // ---------- 退出 ----------

    fun guestLeave() {
        leaveRoom()
    }

    fun hostLeave() {
        scope.launch(Dispatchers.IO) {
            server?.broadcast(Protocol.kick(tr(R.string.net_host_dissolved)))
            delay(200)
            server?.closeAll()
        }
        teardown()
        _phase.value = MpPhase.LOBBY
        _seatList.value = emptyList()
    }

    private fun leaveRoom() {
        client?.close()
        client = null
        clientConnected = false
        joining = false
        wifi?.removeGroup()
        _phase.value = MpPhase.LOBBY
        _seatList.value = emptyList()
        _mySeat.value = -1
    }

    private fun teardown() {
        server?.closeAll()
        server = null
        wifi?.stopAdvertising()
        wifi?.removeGroup()
        roomLocked = false
        roomEpoch++
        waitingGuests.clear()
        gameGuests = emptyList()
        nextGuestSeat = 1
    }

    fun shutdown() {
        hostLeave()
        wifi?.stop()
        wifi = null
        scope.cancel()
    }
}
