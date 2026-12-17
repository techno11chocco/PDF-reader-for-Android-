package com.example.pdfreader

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/** Язык интерфейса: русский или английский (всё, кроме русского, — английский). */
object Lang {
    @Volatile var ru = true
        private set

    /** Вызывается в onCreate активности — язык берётся из её текущей конфигурации. */
    fun update(context: Context) {
        val locales = context.resources.configuration.locales
        ru = !locales.isEmpty && locales[0].language == "ru"
    }

    /** "" — как в системе, "ru" или "en" — выбранный вручную. */
    fun chosen(): String = AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore(',').substringBefore('-')

    fun choose(tag: String) {
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
        )
    }
}

/** Строка на языке интерфейса. */
fun tr(ru: String, en: String): String = if (Lang.ru) ru else en

/** Цвет из текущей темы (с учётом цветов системы Material You). */
fun android.content.Context.themeColor(attr: Int): Int {
    val tv = android.util.TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return if (tv.resourceId != 0) getColor(tv.resourceId) else tv.data
}

/** Акцентный цвет приложения: из палитры системы (Android 12+) или синий по умолчанию. */
val android.content.Context.accentColor: Int
    get() = themeColor(com.google.android.material.R.attr.colorPrimary)
