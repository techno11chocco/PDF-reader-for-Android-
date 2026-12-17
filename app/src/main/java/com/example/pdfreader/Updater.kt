package com.example.pdfreader

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Проверка и установка новых версий из релизов GitHub. */
object Updater {

    /** Новая версия и все релизы между ней и установленной (новые сверху): название и текст изменений. */
    class Release(
        val build: Int,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val changes: List<Pair<String, String>> = emptyList()
    )

    private const val PREFS = "updater"
    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000 // не чаще раза в 6 часов

    val currentBuild get() = BuildConfig.VERSION_CODE - 1000
    val enabled get() = BuildConfig.UPDATE_REPO.contains('/')

    fun shouldAutoCheck(context: Context): Boolean {
        if (!enabled) return false
        val last = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("last", 0)
        return System.currentTimeMillis() - last > CHECK_EVERY_MS
    }

    fun isSkipped(context: Context, build: Int) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("skip", -1) == build

    fun skip(context: Context, build: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("skip", build).apply()
    }

    /** Блокирующий вызов. Возвращает релиз, если он новее установленной версии. */
    fun check(context: Context): Release? {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("last", System.currentTimeMillis()).apply()
        // Берём список релизов, а не только последний — чтобы показать изменения всех пропущенных версий
        val conn = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=100")
            .openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            when (conn.responseCode) {
                200 -> {}
                404 -> throw IOException(tr("релизов пока нет, или репозиторий приватный", "no releases yet, or the repository is private"))
                else -> throw IOException(tr("GitHub ответил ${conn.responseCode}", "GitHub responded ${conn.responseCode}"))
            }
            val arr = org.json.JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            class R(val build: Int, val name: String, val body: String, val apk: String?)
            val newer = ArrayList<R>()
            for (i in 0 until arr.length()) {
                val j = arr.getJSONObject(i)
                if (j.optBoolean("draft") || j.optBoolean("prerelease")) continue
                val build = j.optString("tag_name").removePrefix("v").toIntOrNull() ?: continue
                if (build <= currentBuild) continue
                var apk: String? = null
                val assets = j.optJSONArray("assets")
                if (assets != null) for (k in 0 until assets.length()) {
                    val a = assets.getJSONObject(k)
                    if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
                }
                newer += R(build, j.optString("name").ifBlank { tr("Версия 0.2.$build", "Version 0.2.$build") }, j.optString("body"), apk)
            }
            newer.sortByDescending { it.build }
            val latest = newer.firstOrNull { it.apk != null } ?: return null
            val changes = newer.filter { it.build <= latest.build }.map { it.name to it.body }
            return Release(latest.build, latest.name, latest.body, latest.apk!!, changes)
        } finally {
            conn.disconnect()
        }
    }

    /** Текст для окна обновления: изменения всех пропущенных версий подряд, новые сверху. */
    fun changelogText(r: Release): String {
        val list = r.changes.ifEmpty { listOf(r.name to r.notes) }
        val heading = Regex("^(что нового|what'?s new)[:.]?$", RegexOption.IGNORE_CASE)
        val sb = StringBuilder()
        for ((name, body) in list) {
            val notes = formatNotes(body).lines().filterNot { heading.matches(it.trim()) }.joinToString("\n").trim()
            if (list.size == 1 && notes.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append("\n\n")
            if (list.size > 1) sb.append(name).append("\n")
            sb.append(notes.ifEmpty { "—" })
            if (sb.length > 6000) { sb.append("\n…"); break }
        }
        return sb.toString().trim()
    }

    /**
     * Текст релиза для окна обновления: берётся часть на языке интерфейса
     * (русская — до строки «---», английская — после), пункты списка выводятся через «- »,
     * разметка markdown убирается.
     */
    fun formatNotes(raw: String): String {
        val sections = raw.replace("\r", "").split(Regex("(?m)^\\s*(---+|—+|___+)\\s*$"))
        val part = (if (!Lang.ru && sections.size > 1) sections[1] else sections[0]).trim()
        val out = ArrayList<String>()
        for (line0 in part.lines()) {
            var line = line0.trim().replace("**", "").replace("__", "")
            if (line.isEmpty()) { if (out.isNotEmpty() && out.last().isNotEmpty()) out += ""; continue }
            line = line.trimStart('#').trim()
            val item = Regex("^([-*•–]|\\d+[.)])\\s+(.*)").find(line)
            out += if (item != null) "- " + item.groupValues[2] else line
        }
        return out.joinToString("\n").trim().take(1500)
    }
}
