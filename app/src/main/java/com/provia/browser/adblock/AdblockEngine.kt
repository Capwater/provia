package com.provia.browser.adblock

import android.content.Context
import com.provia.browser.data.FilterSubscription
import com.provia.browser.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

class AdblockEngine(
    private val context: Context,
    private val prefs: Prefs
) {
    private val dir = File(context.filesDir, "adblock").apply { mkdirs() }
    private val cacheFile = File(dir, "engine.dat")
    private val listsDir = File(dir, "lists").apply { mkdirs() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    // In-memory hot-path caches so shouldInterceptRequest NEVER hits SharedPreferences
    @Volatile
    private var cachedEnabled: Boolean = prefs.adblockEnabled

    @Volatile
    private var cachedWhitelist: Set<String> = normalizeWhitelist(prefs.whitelist)

    @Volatile
    var ruleCount: Int = 0
        private set

    @Volatile
    var lastStatus: String = "尚未加载订阅规则"
        private set

    val isNativeAvailable: Boolean
        get() = AdblockNative.isLoaded

    fun syncCacheFromPrefs() {
        cachedEnabled = prefs.adblockEnabled
        cachedWhitelist = normalizeWhitelist(prefs.whitelist)
    }

    private fun normalizeWhitelist(raw: Set<String>): Set<String> =
        raw.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()

    /** Allocation-light host extraction avoiding Uri.parse overhead on every sub-request. */
    fun fastHost(url: String?): String? {
        if (url.isNullOrEmpty()) return null
        val schemeEnd = url.indexOf("://")
        val start = if (schemeEnd >= 0) schemeEnd + 3 else 0
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                end = i
                break
            }
        }
        if (end <= start) return null
        return url.substring(start, end).lowercase(Locale.US)
    }

    fun isWhitelisted(url: String?): Boolean {
        val wl = cachedWhitelist
        if (wl.isEmpty()) return false
        val host = fastHost(url) ?: return false
        return wl.any { w -> host == w || host.endsWith(".$w") }
    }

    fun toggleWhitelist(host: String): Boolean {
        val h = host.trim().lowercase(Locale.US)
        val set = cachedWhitelist.toMutableSet()
        val nowEnabled = if (set.contains(h)) {
            set.remove(h)
            true
        } else {
            set.add(h)
            false
        }
        cachedWhitelist = set
        prefs.whitelist = set
        return nowEnabled
    }

    fun loadFromCacheOrBuiltin() {
        syncCacheFromPrefs()
        if (!AdblockNative.isLoaded) {
            lastStatus = "未检测到 libadblock_jni.so（请通过 GitHub Actions 编译完整包）"
            return
        }
        if (cacheFile.exists() && cacheFile.length() > 0) {
            val bytes = runCatching { cacheFile.readBytes() }.getOrNull()
            if (bytes != null && AdblockNative.nativeDeserialize(bytes)) {
                ruleCount = prefs.customRules.lines().count {
                    val t = it.trim()
                    t.isNotEmpty() && !t.startsWith("!")
                } + countCachedLines()
                lastStatus = "已从二进制缓存加载（约 $ruleCount 条规则）"
                return
            }
        }
        rebuildFromLocalFiles()
    }

    private fun countCachedLines(): Int {
        var total = 0
        listsDir.listFiles()?.forEach { f ->
            if (f.isFile) {
                runCatching {
                    f.bufferedReader().useLines { lines ->
                        total += lines.count {
                            val t = it.trim()
                            t.isNotEmpty() && !t.startsWith("!")
                        }
                    }
                }
            }
        }
        return total
    }

    suspend fun updateAllSubscriptions(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val subs = prefs.getSubscriptions().toMutableList()
        var okCount = 0
        var failCount = 0

        for (i in subs.indices) {
            val sub = subs[i]
            if (!sub.enabled) continue
            val text = downloadText(sub.url)
            if (text != null && text.isNotBlank()) {
                subFile(sub).writeText(text)
                subs[i] = sub.copy(lastUpdated = System.currentTimeMillis())
                okCount++
            } else {
                failCount++
            }
        }
        prefs.saveSubscriptions(subs)
        syncCacheFromPrefs()
        val compiled = rebuildFromLocalFiles()
        val msg = "订阅更新完成：成功 $okCount，失败 $failCount，编译规则 $compiled 条"
        lastStatus = msg
        (failCount == 0) to msg
    }

    fun rebuildFromLocalFiles(): Int {
        syncCacheFromPrefs()
        if (!AdblockNative.isLoaded) return 0
        val sb = StringBuilder()
        prefs.getSubscriptions().filter { it.enabled }.forEach { sub ->
            val f = subFile(sub)
            if (f.exists()) {
                runCatching { sb.append(f.readText()).append('\n') }
            }
        }
        if (prefs.customRules.isNotBlank()) {
            sb.append(prefs.customRules).append('\n')
        }
        // Builtin uBO-syntax baseline active before first online subscription sync
        if (sb.isBlank()) {
            sb.append(BUILTIN_MINIMAL_RULES).append('\n')
        }
        val count = AdblockNative.nativeLoadRules(sb.toString())
        ruleCount = count
        AdblockNative.nativeSerialize()?.let { bytes ->
            runCatching { cacheFile.writeBytes(bytes) }
        }
        lastStatus = "规则已编译：$count 条"
        return count
    }

    fun shouldBlock(
        url: String,
        sourceUrl: String,
        requestType: String,
        method: String = "GET"
    ): Boolean {
        if (!cachedEnabled || !AdblockNative.isLoaded) return false
        if (isWhitelisted(sourceUrl)) return false
        return try {
            AdblockNative.nativeShouldBlock(url, sourceUrl, requestType, method)
        } catch (_: Exception) {
            false
        }
    }

    fun getCosmeticCss(pageUrl: String): String {
        if (!cachedEnabled || !AdblockNative.isLoaded) return ""
        if (isWhitelisted(pageUrl)) return ""
        return try {
            AdblockNative.nativeGetCosmeticCss(pageUrl)
        } catch (_: Exception) {
            ""
        }
    }

    fun getCosmeticScript(pageUrl: String): String {
        if (!cachedEnabled || !AdblockNative.isLoaded) return ""
        if (isWhitelisted(pageUrl)) return ""
        return try {
            AdblockNative.nativeGetCosmeticScript(pageUrl)
        } catch (_: Exception) {
            ""
        }
    }

    private fun subFile(sub: FilterSubscription): File {
        val safe = sub.url.hashCode().toUInt().toString(16)
        return File(listsDir, "sub_$safe.txt")
    }

    private fun downloadText(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Provia/0.1 (Android)")
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }.getOrNull()

    companion object {
        private const val BUILTIN_MINIMAL_RULES = """
! Provia builtin baseline (uBlock Origin / ABP syntax)
||doubleclick.net^
||googlesyndication.com^
||googleadservices.com^
||adservice.google.com^
||hm.baidu.com^
||pos.baidu.com^
||cpro.baidu.com^
||zz.bdstatic.com^$third-party
##.ad-banner
##.ads-box
##div[id^="google_ads"]
"""
    }
}
