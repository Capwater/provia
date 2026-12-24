package com.provia.browser.browser

import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView
import java.util.concurrent.atomic.AtomicInteger

class TabState(
    val id: Long,
    @Volatile var url: String = HOME_URL,
    @Volatile var title: String = "Provia 主页",
    var webView: WebView? = null,
    val blockedCount: AtomicInteger = AtomicInteger(0),
    @Volatile var cosmeticCount: Int = 0,
    @Volatile var isLoading: Boolean = false,
    @Volatile var progress: Int = 0,
    @Volatile var hasSslError: Boolean = false,
    var lastSslError: SslError? = null,
    var pendingSslHandler: SslErrorHandler? = null,
    @Volatile var lastCosmeticUrl: String = ""
) {
    private val sniffed = mutableListOf<SniffedMedia>()

    val isHome: Boolean get() = url == HOME_URL || url.isBlank()

    @Synchronized
    fun addSniffed(item: SniffedMedia): Boolean {
        if (sniffed.any { it.url == item.url }) return false
        sniffed.add(0, item)
        if (sniffed.size > 60) sniffed.removeAt(sniffed.lastIndex)
        return true
    }

    @Synchronized
    fun snapshotSniffed(): List<SniffedMedia> = sniffed.toList()

    @Synchronized
    fun sniffedCount(): Int = sniffed.size

    @Synchronized
    fun clearSniffed() {
        sniffed.clear()
    }

    companion object {
        const val HOME_URL = "provia://home"
    }
}
