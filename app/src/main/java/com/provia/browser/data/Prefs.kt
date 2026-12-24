package com.provia.browser.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class FilterSubscription(
    val name: String,
    val url: String,
    val enabled: Boolean,
    val lastUpdated: Long = 0L
)

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("provia_prefs", Context.MODE_PRIVATE)

    var searchEngineId: String
        get() = sp.getString("search_engine", "bing") ?: "bing"
        set(value) = sp.edit().putString("search_engine", value).apply()

    var restoreTabs: Boolean
        get() = sp.getBoolean("restore_tabs", false)
        set(value) = sp.edit().putBoolean("restore_tabs", value).apply()

    /** "system" | "ask" | "external" */
    var downloaderMode: String
        get() = sp.getString("downloader_mode", "system") ?: "system"
        set(value) = sp.edit().putString("downloader_mode", value).apply()

    /** WebView textZoom percentage (75..150) */
    var fontScale: Int
        get() = sp.getInt("font_scale", 100).coerceIn(75, 150)
        set(value) = sp.edit().putInt("font_scale", value.coerceIn(75, 150)).apply()

    var fullscreen: Boolean
        get() = sp.getBoolean("fullscreen", false)
        set(value) = sp.edit().putBoolean("fullscreen", value).apply()

    var darkMode: Boolean
        get() = sp.getBoolean("dark_mode", false)
        set(value) = sp.edit().putBoolean("dark_mode", value).apply()

    var desktopUa: Boolean
        get() = sp.getBoolean("desktop_ua", false)
        set(value) = sp.edit().putBoolean("desktop_ua", value).apply()

    var adblockEnabled: Boolean
        get() = sp.getBoolean("adblock_enabled", true)
        set(value) = sp.edit().putBoolean("adblock_enabled", value).apply()

    var sslErrorWarn: Boolean
        get() = sp.getBoolean("ssl_error_warn", true)
        set(value) = sp.edit().putBoolean("ssl_error_warn", value).apply()

    var webAuthnEnabled: Boolean
        get() = sp.getBoolean("webauthn_enabled", true)
        set(value) = sp.edit().putBoolean("webauthn_enabled", value).apply()

    var clearOnExit: Boolean
        get() = sp.getBoolean("clear_on_exit", false)
        set(value) = sp.edit().putBoolean("clear_on_exit", value).apply()

    var snifferEnabled: Boolean
        get() = sp.getBoolean("sniffer_enabled", true)
        set(value) = sp.edit().putBoolean("sniffer_enabled", value).apply()

    var customRules: String
        get() = sp.getString("custom_rules", "") ?: ""
        set(value) = sp.edit().putString("custom_rules", value).apply()

    var whitelist: Set<String>
        get() = sp.getStringSet("adblock_whitelist", emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet("adblock_whitelist", value).apply()

    var lastTabsJson: String
        get() = sp.getString("last_tabs", "[]") ?: "[]"
        set(value) = sp.edit().putString("last_tabs", value).apply()

    var activeTabIndex: Int
        get() = sp.getInt("active_tab_index", 0)
        set(value) = sp.edit().putInt("active_tab_index", value).apply()

    fun getSubscriptions(): List<FilterSubscription> {
        val raw = sp.getString("filter_subscriptions", null)
        if (raw.isNullOrBlank()) return defaultSubscriptions()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        FilterSubscription(
                            name = o.getString("name"),
                            url = o.getString("url"),
                            enabled = o.optBoolean("enabled", true),
                            lastUpdated = o.optLong("lastUpdated", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultSubscriptions()
        }
    }

    fun saveSubscriptions(list: List<FilterSubscription>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("name", it.name)
                    .put("url", it.url)
                    .put("enabled", it.enabled)
                    .put("lastUpdated", it.lastUpdated)
            )
        }
        sp.edit().putString("filter_subscriptions", arr.toString()).apply()
    }

    fun exportPrefsJson(): JSONObject = JSONObject()
        .put("searchEngineId", searchEngineId)
        .put("restoreTabs", restoreTabs)
        .put("downloaderMode", downloaderMode)
        .put("fontScale", fontScale)
        .put("fullscreen", fullscreen)
        .put("darkMode", darkMode)
        .put("desktopUa", desktopUa)
        .put("adblockEnabled", adblockEnabled)
        .put("sslErrorWarn", sslErrorWarn)
        .put("webAuthnEnabled", webAuthnEnabled)
        .put("clearOnExit", clearOnExit)
        .put("snifferEnabled", snifferEnabled)
        .put("customRules", customRules)
        .put("whitelist", JSONArray(whitelist.toList()))
        .put("subscriptions", JSONArray(sp.getString("filter_subscriptions", "[]") ?: "[]"))

    private fun defaultSubscriptions(): List<FilterSubscription> = listOf(
        FilterSubscription(
            name = "uBlock filters",
            url = "https://ublockorigin.github.io/uAssets/filters/filters.txt",
            enabled = true
        ),
        FilterSubscription(
            name = "uBlock Privacy",
            url = "https://ublockorigin.github.io/uAssets/filters/privacy.txt",
            enabled = true
        ),
        FilterSubscription(
            name = "EasyList",
            url = "https://easylist.to/easylist/easylist.txt",
            enabled = true
        ),
        FilterSubscription(
            name = "EasyPrivacy",
            url = "https://easylist.to/easylist/easyprivacy.txt",
            enabled = true
        ),
        FilterSubscription(
            name = "AdGuard Chinese",
            url = "https://filters.adtidy.org/extension/ublock/filters/224.txt",
            enabled = true
        )
    )
}
