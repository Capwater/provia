package com.provia.browser.browser

import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView

class TabState(
    val id: Long,
    var url: String = HOME_URL,
    var title: String = "Provia 主页",
    var webView: WebView? = null,
    var blockedCount: Int = 0,
    var cosmeticCount: Int = 0,
    var isLoading: Boolean = false,
    var progress: Int = 0,
    var hasSslError: Boolean = false,
    var lastSslError: SslError? = null,
    var pendingSslHandler: SslErrorHandler? = null,
    val sniffedList: MutableList<SniffedMedia> = mutableListOf()
) {
    val isHome: Boolean get() = url == HOME_URL || url.isBlank()

    fun addSniffed(item: SniffedMedia): Boolean {
        if (sniffedList.any { it.url == item.url }) return false
        sniffedList.add(0, item)
        if (sniffedList.size > 60) sniffedList.removeAt(sniffedList.lastIndex)
        return true
    }

    companion object {
        const val HOME_URL = "provia://home"
    }
}
