package com.provia.browser.data

import android.net.Uri

data class SearchEngine(
    val id: String,
    val name: String,
    val queryTemplate: String
) {
    fun buildUrl(query: String): String =
        queryTemplate.replace("%s", Uri.encode(query))
}

object SearchEngines {
    val all = listOf(
        SearchEngine("bing", "必应", "https://www.bing.com/search?q=%s"),
        SearchEngine("google", "Google", "https://www.google.com/search?q=%s"),
        SearchEngine("baidu", "百度", "https://www.baidu.com/s?wd=%s"),
        SearchEngine("ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        SearchEngine("github", "GitHub", "https://github.com/search?q=%s")
    )

    fun byId(id: String): SearchEngine = all.firstOrNull { it.id == id } ?: all.first()

    fun resolveInput(input: String, engineId: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", true) ||
            trimmed.startsWith("https://", true) ||
            trimmed.startsWith("about:", true)
        ) {
            return trimmed
        }
        val looksLikeHost = !trimmed.contains(' ') &&
            (trimmed.contains('.') || trimmed.equals("localhost", true) || trimmed.startsWith("localhost:"))
        return if (looksLikeHost) {
            // Do NOT force-upgrade raw IP / local HTTP targets blindly; keep normal browsing smooth
            "http://$trimmed"
        } else {
            byId(engineId).buildUrl(trimmed)
        }
    }
}
