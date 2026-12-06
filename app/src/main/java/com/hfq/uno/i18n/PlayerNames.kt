package com.hfq.uno.i18n

import com.hfq.uno.R
import kotlin.random.Random

object PlayerNames {
    private val nameRes = listOf(
        R.string.player_name_0,
        R.string.player_name_1,
        R.string.player_name_2,
        R.string.player_name_3,
        R.string.player_name_4,
        R.string.player_name_5,
        R.string.player_name_6,
        R.string.player_name_7,
        R.string.player_name_8,
        R.string.player_name_9,
        R.string.player_name_10,
        R.string.player_name_11,
        R.string.player_name_12,
        R.string.player_name_13,
    )

    private val legacyPlaceholders = setOf("你", "您", "我", "玩家", "You", "Me", "Player")

    fun random(random: Random = Random.Default): String = tr(nameRes[random.nextInt(nameRes.size)])

    fun isLegacyPlaceholder(name: String?): Boolean =
        name.isNullOrBlank() || name.trim() in legacyPlaceholders

    fun resolveSaved(saved: String?, random: Random = Random.Default): String =
        if (isLegacyPlaceholder(saved)) random(random) else saved!!.trim()

    /** 为机器人准备一批不重复的默认名字。 */
    fun botPool(random: Random = Random.Default): List<String> =
        nameRes.shuffled(random).map { tr(it) }

    /** 顺序固定、不随刷新变化的机器人名字池（等待室用）。 */
    fun botPoolOrdered(): List<String> = nameRes.map { tr(it) }

    fun botAvatars(): List<String> = listOf("🤖", "🐵", "🦊", "🐼", "🐸", "🦉", "🐙", "🐯")
}
