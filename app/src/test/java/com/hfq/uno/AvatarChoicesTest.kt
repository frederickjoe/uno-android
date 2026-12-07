package com.hfq.uno

import com.hfq.uno.i18n.PlayerNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 头像池既要够多，也要能被联机协议安全传输。 */
class AvatarChoicesTest {
    @Test
    fun poolHasEnoughDistinctChoices() {
        val choices = PlayerNames.avatarChoices
        assertTrue("至少提供 50 个可选头像", choices.size >= 50)
        assertEquals("头像不能重复", choices.size, choices.distinct().size)
    }

    @Test
    fun choicesFitProtocolAvatarField() {
        PlayerNames.avatarChoices.forEach { avatar ->
            assertTrue("空头像: $avatar", avatar.isNotBlank())
            assertTrue("头像过长会被截断: $avatar", avatar.length <= 8)
            assertTrue("不要用 ZWJ 组合头像: $avatar", !avatar.contains('\u200D'))
        }
    }
}
