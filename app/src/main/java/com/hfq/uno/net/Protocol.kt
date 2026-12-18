package com.hfq.uno.net

import org.json.JSONArray
import org.json.JSONObject

/**
 * 联机消息：一行一个 JSON。
 *
 * 客人 → 房主：join / play / draw / pass / uno / challenge / nextRound
 * 房主 → 客人：welcome / room / start / state / kick / ping
 *
 * 座位由 TCP 连接绑定，客人动作不需要带自己的座位号。
 * 动作都带 `seq`：客人看到的那份快照的序号。房主只接受「当前等待窗口」的
 * 动作（seq >= 本回合广播序号），上一次状态里点出来的迟到动作直接丢弃。
 * UNO 是异步中断，不带 seq。
 */
object Protocol {
    const val TYPE_JOIN = "join"
    const val TYPE_PLAY = "play"
    const val TYPE_DRAW = "draw"
    const val TYPE_PASS = "pass"
    const val TYPE_UNO = "uno"
    const val TYPE_CHALLENGE = "challenge"
    const val TYPE_SWAP = "swap"
    const val TYPE_ROULETTE = "roulette"
    const val TYPE_NEXT_ROUND = "nextRound"

    const val TYPE_WELCOME = "welcome"
    const val TYPE_ROOM = "room"
    const val TYPE_START = "start"
    const val TYPE_STATE = "state"
    const val TYPE_KICK = "kick"
    const val TYPE_PING = "ping"

    private fun envelope(type: String): JSONObject = JSONObject().put("t", type)

    fun join(name: String, avatar: String): String = envelope(TYPE_JOIN)
        .put("name", name)
        .put("avatar", avatar)
        .line()

    fun play(cardIndex: Int, color: String?, seq: Long = 0L): String = envelope(TYPE_PLAY)
        .put("index", cardIndex)
        .put("seq", seq)
        .also { if (color != null) it.put("color", color) }
        .line()

    fun draw(seq: Long = 0L): String = envelope(TYPE_DRAW).put("seq", seq).line()

    fun pass(seq: Long = 0L): String = envelope(TYPE_PASS).put("seq", seq).line()

    /** target = 自己座位时表示自己喊 UNO；目标为别人时表示抢喊。 */
    fun uno(targetSeat: Int): String = envelope(TYPE_UNO).put("target", targetSeat).line()

    fun challenge(accept: Boolean, seq: Long = 0L): String = envelope(TYPE_CHALLENGE)
        .put("accept", accept)
        .put("seq", seq)
        .line()

    /** No Mercy：7 换牌目标。 */
    fun swap(targetSeat: Int, seq: Long = 0L): String = envelope(TYPE_SWAP)
        .put("target", targetSeat)
        .put("seq", seq)
        .line()

    /** No Mercy：颜色轮盘选色。 */
    fun roulette(color: String, seq: Long = 0L): String = envelope(TYPE_ROULETTE)
        .put("color", color)
        .put("seq", seq)
        .line()

    fun nextRound(seq: Long = 0L): String = envelope(TYPE_NEXT_ROUND).put("seq", seq).line()

    fun welcome(seat: Int, room: JSONObject): String = envelope(TYPE_WELCOME)
        .put("seat", seat)
        .put("room", room)
        .line()

    fun room(players: JSONArray): String = envelope(TYPE_ROOM).put("players", players).line()

    fun start(seat: Int, config: JSONObject, players: JSONArray): String = envelope(TYPE_START)
        .put("seat", seat)
        .put("config", config)
        .put("players", players)
        .line()

    fun state(snapshot: String): String = envelope(TYPE_STATE).put("state", snapshot).line()

    fun kick(reason: String): String = envelope(TYPE_KICK).put("reason", reason).line()

    fun ping(): String = envelope(TYPE_PING).line()

    fun roomPlayer(seat: Int, name: String, avatar: String, isHost: Boolean, isBot: Boolean): JSONObject =
        JSONObject()
            .put("seat", seat)
            .put("name", name)
            .put("avatar", avatar)
            .put("host", isHost)
            .put("bot", isBot)

    fun configJson(
        playerCount: Int,
        startingHand: Int,
        difficulty: String,
        turnSeconds: Int,
        mode: String,
    ): JSONObject = JSONObject()
        .put("playerCount", playerCount)
        .put("startingHand", startingHand)
        .put("difficulty", difficulty)
        .put("turnSeconds", turnSeconds)
        .put("mode", mode)

    fun decode(line: String): JSONObject? = runCatching {
        val obj = JSONObject(line)
        if (obj.optString("t").isEmpty()) null else obj
    }.getOrNull()

    fun typeOf(msg: JSONObject): String = msg.optString("t")

    private fun JSONObject.line(): String = toString().replace("\n", " ") + "\n"
}
