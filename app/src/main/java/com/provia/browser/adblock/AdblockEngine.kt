package com.provia.browser.adblock

import android.content.Context
import android.net.Uri
import com.provia.browser.data.FilterSubscription
import com.provia.browser.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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

    @Volatile
    var ruleCount: Int = 0
        private set

    @Volatile
    var lastStatus: String = "尚未加载订阅规则"
        private set

    val isNativeAvailable: Boolean
        get() = AdblockNative.isLoaded

    fun isWhitelisted(url: String?): Boolean {
        val host = url?.let { runCatching { Uri.parse(it).host?.lowercase() }.getOrNull() } ?: return false
        return prefs.whitelist.any { w ->
            val clean = w.trim().lowercase()
            clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
        }
    }

    fun toggleWhitelist(host: String): Boolean {
        val h = host.lowercase()
        val set = prefs.whitelist.toMutableSet()
        val nowEnabled = if (set.contains(h)) {
            set.remove(h)
            true
        } else {
            set.add(h)
            false
        }
        prefs.whitelist = set
        return nowEnabled
    }

    fun loadFromCacheOrBuiltin() {
        if (!AdblockNative.isLoaded) {
            lastStatus = "未检测到 libadblock_jni.so（请通过 GitHub Actions 编译完整包）"
            return
        }
        if (cacheFile.exists() && cacheFile.length() > 0) {
            val bytes = runCatching { cacheFile.readBytes() }.getOrNull()
            if (bytes != null && AdblockNative.nativeDeserialize(bytes)) {
                ruleCount = prefs.customRules.lines().count { it.isNotBlank() } + countCachedLines()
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
                        total += lines.count { it.isNotBlank() && !it.startsWith("!") }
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
        val compiled = rebuildFromLocalFiles()
        val msg = "订阅更新完成：成功 $okCount，失败 $failCount，编译规则 $compiled 条"
        lastStatus = msg
        (failCount == 0) to msg
    }

    fun rebuildFromLocalFiles(): Int {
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
        // Minimal builtin fallback so engine is active before first online sync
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

    fun shouldBlock(url: String, sourceUrl: String, requestType: String): Boolean {
        if (!prefs.adblockEnabled || !AdblockNative.isLoaded) return false
        if (isWhitelisted(sourceUrl)) return false
        return try {
            AdblockNative.nativeShouldBlock(url, sourceUrl, requestType)
        } catch (_: Exception) {
            false
        }
    }

    fun getCosmeticCss(pageUrl: String): String {
        if (!prefs.adblockEnabled || !AdblockNative.isLoaded) return ""
        if (isWhitelisted(pageUrl)) return ""
        return try {
            AdblockNative.nativeGetCosmeticCss(pageUrl)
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
||doubleclick.net^
||googlesyndication.com^
||googleadservices.com^
||adservice.google.com^
||hm.baidu.com^
||pos.baidu.com^
||cpro.baidu.com^
##.ad-banner
##.ads-box
"""
    }
}
