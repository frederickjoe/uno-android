package com.hfq.uno.i18n

import android.content.res.Resources
import androidx.annotation.StringRes

/** 非 Compose 代码取字符串的统一入口。 */
interface Texts {
    fun str(@StringRes id: Int, vararg args: Any): String
}

class ResTexts(private val resources: Resources) : Texts {
    override fun str(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
}

object TextStore {
    @Volatile
    var current: Texts = object : Texts {
        override fun str(@StringRes id: Int, vararg args: Any): String = ""
    }

    fun install(resources: Resources) {
        current = ResTexts(resources)
    }
}

fun tr(@StringRes id: Int, vararg args: Any): String = TextStore.current.str(id, *args)
