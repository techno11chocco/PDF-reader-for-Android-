package com.example.pdfreader

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/** Открывает ссылку из PDF: анимации и картинки — прямо в приложении, остальное — в браузере. */
object MediaViewer {

    private val externalHosts = listOf("youtube.com", "youtu.be", "t.me", "wa.me")

    fun open(context: Context, url: String) {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase() ?: ""
        if (scheme != "http" && scheme != "https" || externalHosts.any { host == it || host.endsWith(".$it") }) {
            openExternal(context, url)
        } else {
            showInApp(context, url)
        }
    }

    fun openExternal(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, tr("Нет приложения, чтобы открыть ссылку", "No app can open this link"), Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(context, tr("Не удалось открыть ссылку", "Could not open the link"), Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showInApp(context: Context, url: String) {
        val dm = context.resources.displayMetrics
        val web = WebView(context).apply {
            setBackgroundColor(Color.BLACK)
            settings.loadWithOverviewMode = true   // картинка вписывается по ширине
            settings.useWideViewPort = true
            settings.builtInZoomControls = true    // можно увеличить щипком
            settings.displayZoomControls = false
            settings.javaScriptEnabled = true
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val progress = ProgressBar(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        val box = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (dm.heightPixels * 0.6f).toInt())
            addView(web)
            addView(progress)
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, u: String?) { progress.visibility = android.view.View.GONE }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
        }
        web.loadUrl(url)

        val dialog = AlertDialog.Builder(context)
            .setView(box)
            .setPositiveButton(tr("Закрыть", "Close"), null)
            .setNeutralButton(tr("В браузере", "Open in browser")) { _, _ -> openExternal(context, url) }
            .create()
        dialog.setOnDismissListener {
            web.stopLoading()
            web.destroy()
        }
        dialog.show()
        // растягиваем окно почти на весь экран
        dialog.window?.setLayout((dm.widthPixels * 0.96f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
