package com.hfq.uno.net

import android.content.Context

/** 进程级联机控制器：GameViewModel / GuestViewModel / UI 共用同一个实例。 */
object Mp {
    @Volatile
    private var instance: MultiplayerController? = null

    fun get(context: Context): MultiplayerController =
        instance ?: synchronized(this) {
            instance ?: MultiplayerController(context.applicationContext).also { instance = it }
        }
}
