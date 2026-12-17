package com.example.pdfreader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Проверка и установка новых версий из релизов GitHub. */
object Updater {

    class Release(val build: Int, val name: String, val notes: String, val apkUrl: String)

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
        val conn = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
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
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val build = json.optString("tag_name").removePrefix("v").toIntOrNull() ?: return null
            if (build <= currentBuild) return null
            val assets = json.optJSONArray("assets") ?: return null
            var apk: String? = null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
            }
            return Release(
                build = build,
                name = json.optString("name").ifBlank { tr("Версия 0.2.$build", "Version 0.2.$build") },
                notes = json.optString("body"),
                apkUrl = apk ?: return null
            )
        } finally {
            conn.disconnect()
        }
    }

    /** Блокирующий вызов: скачивает APK, сообщая прогресс в процентах (-1 — размер неизвестен). */
    fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "PdfReader-${release.build}.apk")
        var url = URL(release.apkUrl)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            val code = conn.responseCode
            if (code in 300..399 && redirects++ < 5) {
                url = URL(url, conn.getHeaderField("Location"))
                conn.disconnect()
                continue
            }
            if (code != 200) { conn.disconnect(); throw IOException(tr("ошибка загрузки: $code", "download error: $code")) }
            break
        }
        try {
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var lastPct = -2
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        return file
    }

    /** Разрешено ли приложению ставить APK (Android 8+ спрашивает отдельно). */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        )
    }

    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        @Suppress("unused") val sdk = Build.VERSION.SDK_INT
        context.startActivity(intent)
    }
}
