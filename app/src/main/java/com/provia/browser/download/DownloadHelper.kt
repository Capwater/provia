package com.provia.browser.download

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.provia.browser.ProviaApp

object DownloadHelper {

    fun handleDownload(
        activity: Activity,
        url: String,
        userAgent: String? = null,
        referer: String? = null,
        cookie: String? = null,
        contentDisposition: String? = null,
        mimeType: String? = null
    ) {
        val app = activity.application as ProviaApp
        when (app.prefs.downloaderMode) {
            "external" -> launchExternalDownloader(activity, url, referer, userAgent)
            "ask" -> {
                MaterialAlertDialogBuilder(activity)
                    .setTitle("选择下载方式")
                    .setItems(arrayOf("本机系统下载 (DownloadManager)", "外部下载器 (1DM / ADM / Aria2)")) { _, which ->
                        if (which == 0) {
                            enqueueSystemDownload(activity, app, url, userAgent, referer, cookie, contentDisposition, mimeType)
                        } else {
                            launchExternalDownloader(activity, url, referer, userAgent)
                        }
                    }
                    .show()
            }
            else -> enqueueSystemDownload(activity, app, url, userAgent, referer, cookie, contentDisposition, mimeType)
        }
    }

    private fun enqueueSystemDownload(
        context: Context,
        app: ProviaApp,
        url: String,
        userAgent: String?,
        referer: String?,
        cookie: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription(url)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
                if (!referer.isNullOrBlank()) addRequestHeader("Referer", referer)
                if (!cookie.isNullOrBlank()) addRequestHeader("Cookie", cookie)
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val dmId = dm.enqueue(request)
            app.db.addDownload(fileName, url, dmId)
            Toast.makeText(context, "已加入系统下载：$fileName", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "下载失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchExternalDownloader(
        context: Context,
        url: String,
        referer: String? = null,
        userAgent: String? = null
    ) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!referer.isNullOrBlank()) {
                putExtra("android.intent.extra.REFERRER", Uri.parse(referer))
                putExtra("referer", referer)
            }
            if (!userAgent.isNullOrBlank()) putExtra("user_agent", userAgent)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "选择外部下载器或播放器"))
        } catch (_: Exception) {
            Toast.makeText(context, "未找到可接管的外部下载器", Toast.LENGTH_SHORT).show()
        }
    }

    fun openExternalPlayer(context: Context, url: String, mimeType: String = "video/*") {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), mimeType.ifBlank { "video/*" })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "使用外部播放器打开"))
        } catch (_: Exception) {
            Toast.makeText(context, "未找到可用的外部播放器", Toast.LENGTH_SHORT).show()
        }
    }
}
