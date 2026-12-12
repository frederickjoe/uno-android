package com.hfq.uno

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.hfq.uno.engine.Difficulty
import com.hfq.uno.engine.GameMode
import com.hfq.uno.net.Mp
import com.hfq.uno.net.MpPhase

/** 联机面板：包装 MultiplayerController 的状态流与等待室操作。 */
class MultiplayerViewModel(app: Application) : AndroidViewModel(app) {
    private val mp = Mp.get(app)

    val phase = mp.phase
    val roomName = mp.roomName
    val seatList = mp.seatList
    val error = mp.error
    val mySeat = mp.mySeat
    val rooms = mp.rooms
    val peers = mp.peers

    fun createRoom(
        roomName: String,
        name: String,
        avatar: String,
        seats: Int,
        bots: Int,
        difficulty: Difficulty,
        turnSeconds: Int,
        mode: GameMode = GameMode.CLASSIC,
    ) = mp.createRoom(roomName, name, avatar, seats, bots, difficulty, turnSeconds, mode)

    fun hostStartGame() = mp.hostStartGame()

    fun startDiscovery() = mp.startDiscovery()
    fun refreshRooms() = mp.refreshRooms()
    fun stopScanning() = mp.stopScanning()
    fun joinRoom(deviceAddress: String) = mp.joinRoom(deviceAddress)
    fun debugAutoJoin() = mp.debugAutoJoin()

    fun cancelWaiting() {
        when (mp.phase.value) {
            MpPhase.HOST_WAITING -> mp.hostLeave()
            MpPhase.GUEST_WAITING -> mp.guestLeave()
            else -> Unit
        }
    }
}
