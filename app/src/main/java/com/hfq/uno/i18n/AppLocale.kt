package com.hfq.uno.i18n

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** 应用内语言：默认跟随系统，也支持固定英文/简体中文。 */
object AppLocale {
    const val PREFS = "uno_lobby"
    const val KEY = "app_language"
    const val SYSTEM = "system"
    const val EN = "en"
    const val ZH = "zh"
    val options = listOf(SYSTEM, EN, ZH)

    fun savedTag(context: Context): String {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, SYSTEM)
        return if (tag in options) tag!! else SYSTEM
    }

    fun save(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
    }

    fun wrap(base: Context): Context {
        val tag = savedTag(base)
        val locale = if (tag == SYSTEM) {
            base.resources.configuration.locales[0]
        } else {
            Locale.forLanguageTag(tag)
        }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
