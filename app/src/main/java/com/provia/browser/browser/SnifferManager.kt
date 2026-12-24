package com.provia.browser.browser

import android.net.Uri
import android.webkit.JavascriptInterface
import java.util.Locale

data class SniffedMedia(
    val url: String,
    val ext: String,
    val source: String,
    val referer: String,
    val userAgent: String,
    val cookie: String,
    val mimeType: String = ""
)

/**
 * Silent media sniffer — NEVER shows Toasts, popups, or floating overlays.
 * Only updates per-tab media list and triggers the quiet green dot on `≡`.
 */
object SnifferRules {
    private val mediaExts = setOf("m3u8", "mp4", "flv", "webm", "mpd", "mp3", "m4a", "aac", "ogg", "ts")

    fun detectExt(url: String, mimeType: String = ""): String? {
        val lowerUrl = url.lowercase(Locale.US)
        if (lowerUrl.startsWith("blob:") || lowerUrl.startsWith("data:")) return null
        val path = runCatching { Uri.parse(url).path?.lowercase(Locale.US) }.getOrNull().orEmpty()
        val ext = path.substringAfterLast('.', "")
        if (ext in mediaExts && ext != "ts") return ext.uppercase(Locale.US)
        val lowerMime = mimeType.lowercase(Locale.US)
        return when {
            lowerMime.contains("mpegurl") -> "M3U8"
            lowerMime.contains("dash+xml") -> "MPD"
            lowerMime.startsWith("video/") -> lowerMime.substringAfter("video/").substringBefore(';').uppercase(Locale.US)
            lowerMime.startsWith("audio/") -> lowerMime.substringAfter("audio/").substringBefore(';').uppercase(Locale.US)
            else -> null
        }
    }

    const val JS_HOOK_SCRIPT: String = """
(function() {
  if (window.__proviaSniffed) return;
  window.__proviaSniffed = true;
  function report(u) {
    try {
      if (typeof u === 'string' && /^https?:\/\//i.test(u)) {
        window.__ProviaSniffer.onCandidate(u, document.location.href || '');
      }
    } catch (e) {}
  }
  const origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input) {
      try { report(typeof input === 'string' ? input : (input && input.url)); } catch (e) {}
      return origFetch.apply(this, arguments);
    };
  }
  const origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {
    try { report(url); } catch (e) {}
    return origOpen.apply(this, arguments);
  };
  document.addEventListener('play', function(ev) {
    try {
      const el = ev.target;
      if (el && (el.currentSrc || el.src)) report(el.currentSrc || el.src);
    } catch (e) {}
  }, true);
})();
"""
}

class SnifferBridge(
    private val onUrlCandidate: (url: String, pageUrl: String) -> Unit
) {
    @JavascriptInterface
    fun onCandidate(url: String, pageUrl: String) {
        onUrlCandidate(url, pageUrl)
    }
}
