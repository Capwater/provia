package com.provia.browser.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.provia.browser.ProviaApp
import com.provia.browser.R
import com.provia.browser.browser.SniffedMedia
import com.provia.browser.browser.SnifferBridge
import com.provia.browser.browser.SnifferRules
import com.provia.browser.browser.TabState
import com.provia.browser.data.SearchEngines
import com.provia.browser.data.ShortcutEntry
import com.provia.browser.databinding.ActivityMainBinding
import com.provia.browser.databinding.ItemMediaBinding
import com.provia.browser.databinding.ItemMenuActionBinding
import com.provia.browser.databinding.ItemShortcutBinding
import com.provia.browser.databinding.ItemSimpleRowBinding
import com.provia.browser.databinding.ItemTabRowBinding
import com.provia.browser.databinding.SheetAdblockBinding
import com.provia.browser.databinding.SheetBottomMenuBinding
import com.provia.browser.databinding.SheetSniffBinding
import com.provia.browser.databinding.SheetTabsBinding
import com.provia.browser.download.DownloadHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val app: ProviaApp get() = application as ProviaApp
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val tabs = mutableListOf<TabState>()
    private var activeIndex = 0
    private var nextTabId = 1L

    private var customVideoView: View? = null
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null

    // Performance caches & smooth progress animation state
    private val mainHandler = Handler(Looper.getMainLooper())
    private val defaultUserAgent: String by lazy { WebSettings.getDefaultUserAgent(this) }
    private var lastAppliedFontScale: Int = -1
    private var lastAppliedDesktopUa: Boolean = false
    private var lastAppliedDarkMode: Boolean = false
    private var lastAppliedWebAuthn: Boolean? = null
    private var cachedSnifferEnabled: Boolean = true
    private var lastRefreshIconLoading: Boolean? = null
    private var progressAnimator: ObjectAnimator? = null
    private var blockedBadgePending = false
    private val blockedBadgeRunnable = Runnable {
        blockedBadgePending = false
        if (!currentTab.isHome && app.prefs.adblockEnabled && !app.adblock.isWhitelisted(currentTab.url)) {
            binding.tvBlockedCount.text = currentTab.blockedCount.get().toString()
        }
    }
    private var sniffDotPending = false
    private val sniffDotRunnable = Runnable {
        sniffDotPending = false
        updateSniffDot()
    }

    private val currentTab: TabState
        get() = tabs[activeIndex.coerceIn(0, tabs.lastIndex)]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.apply(this, binding.rootContainer, app.prefs.darkMode)
        EdgeToEdgeHelper.setFullscreen(this, binding.rootContainer, app.prefs.fullscreen)

        initShortcuts()
        initChromeControls()
        initOmnibox()
        initBackHandler()

        restoreOrCreateInitialTabs(intent)
        refreshUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.takeIf { it.isNotBlank() }?.let { url ->
            openNewTab(url, switchTo = true)
        }
    }

    override fun onResume() {
        super.onResume()
        cachedSnifferEnabled = app.prefs.snifferEnabled
        app.adblock.syncCacheFromPrefs()
        EdgeToEdgeHelper.setFullscreen(this, binding.rootContainer, app.prefs.fullscreen)

        val fontScale = app.prefs.fontScale
        val desktopUa = app.prefs.desktopUa
        val darkMode = app.prefs.darkMode
        val webAuthn = app.prefs.webAuthnEnabled
        if (
            fontScale != lastAppliedFontScale ||
            desktopUa != lastAppliedDesktopUa ||
            darkMode != lastAppliedDarkMode ||
            webAuthn != lastAppliedWebAuthn
        ) {
            tabs.forEach { tab ->
                tab.webView?.let { wv -> applyWebViewSettings(wv) }
            }
            lastAppliedFontScale = fontScale
            lastAppliedDesktopUa = desktopUa
            lastAppliedDarkMode = darkMode
            lastAppliedWebAuthn = webAuthn
        }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        saveTabsState()
    }

    override fun onDestroy() {
        super.onDestroy()
        progressAnimator?.cancel()
        mainHandler.removeCallbacks(blockedBadgeRunnable)
        mainHandler.removeCallbacks(sniffDotRunnable)
        tabs.forEach { it.webView?.destroy() }
        uiScope.cancel()
    }

    // --- Initial Tabs ---
    private fun restoreOrCreateInitialTabs(startIntent: Intent?) {
        val incomingUrl = startIntent?.dataString?.takeIf { it.isNotBlank() }
        if (app.prefs.restoreTabs) {
            runCatching {
                val arr = JSONArray(app.prefs.lastTabsJson)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    tabs.add(
                        TabState(
                            id = nextTabId++,
                            url = o.optString("url", TabState.HOME_URL),
                            title = o.optString("title", "Provia 主页")
                        )
                    )
                }
                activeIndex = app.prefs.activeTabIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
            }
        }
        if (tabs.isEmpty()) {
            tabs.add(TabState(id = nextTabId++, url = TabState.HOME_URL, title = "Provia 主页"))
            activeIndex = 0
        }
        if (incomingUrl != null) {
            openNewTab(incomingUrl, switchTo = true)
        } else {
            attachActiveTab()
        }
    }

    private fun saveTabsState() {
        val arr = JSONArray()
        tabs.forEach {
            arr.put(JSONObject().put("url", it.url).put("title", it.title))
        }
        app.prefs.lastTabsJson = arr.toString()
        app.prefs.activeTabIndex = activeIndex
    }

    // --- Home Shortcuts ---
    private val shortcutItems = mutableListOf<ShortcutEntry>()
    private lateinit var shortcutAdapter: ShortcutAdapter

    private fun initShortcuts() {
        shortcutAdapter = ShortcutAdapter(
            items = shortcutItems,
            onClick = { entry ->
                if (entry.id < 0) showAddShortcutDialog()
                else loadUrlInCurrentTab(entry.url)
            },
            onLongClick = { entry ->
                if (entry.id >= 0) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(entry.title)
                        .setItems(arrayOf("新标签打开", "删除快捷方式")) { _, which ->
                            if (which == 0) openNewTab(entry.url, true)
                            else {
                                app.db.deleteShortcut(entry.id)
                                loadShortcuts()
                            }
                        }.show()
                }
            }
        )
        binding.rvShortcuts.layoutManager = GridLayoutManager(this, 4)
        binding.rvShortcuts.adapter = shortcutAdapter
        binding.homeSearchBox.setOnClickListener { openOmnibox("") }
        loadShortcuts()
    }

    private fun loadShortcuts() {
        uiScope.launch(Dispatchers.IO) {
            val entries = app.db.getShortcuts()
            runOnUiThread {
                shortcutItems.clear()
                shortcutItems.addAll(entries)
                shortcutItems.add(ShortcutEntry(id = -1L, title = "添加", url = "", sortOrder = Int.MAX_VALUE))
                shortcutAdapter.notifyDataSetChanged()
            }
        }
    }

    private fun showAddShortcutDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etTitle = EditText(this).apply { hint = "名称（如 GitHub）" }
        val etUrl = EditText(this).apply { hint = "网址（如 https://github.com）" }
        wrap.addView(etTitle)
        wrap.addView(etUrl)
        MaterialAlertDialogBuilder(this)
            .setTitle("添加主页快捷方式")
            .setView(wrap)
            .setPositiveButton("添加") { _, _ ->
                val rawUrl = etUrl.text.toString().trim()
                if (rawUrl.isNotEmpty()) {
                    val fixed = SearchEngines.resolveInput(rawUrl, app.prefs.searchEngineId)
                    val title = etTitle.text.toString().trim().ifBlank {
                        runCatching { Uri.parse(fixed).host }.getOrNull() ?: rawUrl
                    }
                    app.db.addShortcut(title, fixed)
                    loadShortcuts()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // --- Controls ---
    private fun initChromeControls() {
        binding.tvUrl.setOnClickListener {
            openOmnibox(if (currentTab.isHome) "" else currentTab.url)
        }
        binding.btnSslLock.setOnClickListener {
            val tab = currentTab
            if (tab.isHome) return@setOnClickListener
            SslCertSheet.show(
                context = this,
                scope = uiScope,
                pageUrl = tab.url,
                webViewCert = tab.webView?.certificate,
                sslError = if (tab.hasSslError) tab.lastSslError else null,
                onProceedOnce = {
                    tab.pendingSslHandler?.proceed()
                    tab.pendingSslHandler = null
                },
                onGoBackSafe = {
                    tab.pendingSslHandler?.cancel()
                    tab.pendingSslHandler = null
                    tab.hasSslError = false
                    if (tab.webView?.canGoBack() == true) tab.webView?.goBack()
                    else navigateHome()
                }
            )
        }
        binding.btnAdShield.setOnClickListener { showAdblockSheet() }
        binding.btnRefresh.setOnClickListener {
            val wv = currentTab.webView ?: return@setOnClickListener
            if (currentTab.isLoading) wv.stopLoading() else wv.reload()
        }
        binding.btnBack.setOnClickListener {
            val wv = currentTab.webView
            if (!currentTab.isHome && wv?.canGoBack() == true) wv.goBack()
            else if (!currentTab.isHome) navigateHome()
        }
        binding.btnForward.setOnClickListener {
            val wv = currentTab.webView
            if (!currentTab.isHome && wv?.canGoForward() == true) wv.goForward()
        }
        binding.btnHome.setOnClickListener { navigateHome() }
        binding.btnTabs.setOnClickListener { showTabsSheet() }
        binding.btnMenu.setOnClickListener { showBottomMenuSheet() }
        binding.btnExitFullscreen.setOnClickListener {
            app.prefs.fullscreen = false
            EdgeToEdgeHelper.setFullscreen(this, binding.rootContainer, false)
            refreshUi()
        }
    }

    private fun initBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customVideoView != null) {
                    customVideoCallback?.onCustomViewHidden()
                    return
                }
                if (binding.omniboxOverlay.visibility == View.VISIBLE) {
                    closeOmnibox()
                    return
                }
                val wv = currentTab.webView
                if (!currentTab.isHome && wv?.canGoBack() == true) {
                    wv.goBack()
                } else if (!currentTab.isHome) {
                    navigateHome()
                } else if (tabs.size > 1) {
                    closeTab(activeIndex)
                } else {
                    finish()
                }
            }
        })
    }

    // --- Omnibox ---
    private data class SuggestItem(val badge: String, val title: String, val sub: String, val url: String)
    private val suggestList = mutableListOf<SuggestItem>()
    private lateinit var suggestAdapter: SuggestAdapter

    private fun initOmnibox() {
        suggestAdapter = SuggestAdapter(suggestList) { item ->
            closeOmnibox()
            loadUrlInCurrentTab(item.url)
        }
        binding.rvSuggestions.layoutManager = LinearLayoutManager(this)
        binding.rvSuggestions.adapter = suggestAdapter

        binding.btnOmniCancel.setOnClickListener { closeOmnibox() }
        binding.btnOmniClear.setOnClickListener { binding.etOmnibox.setText("") }

        binding.etOmnibox.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                val input = binding.etOmnibox.text.toString()
                closeOmnibox()
                val target = SearchEngines.resolveInput(input, app.prefs.searchEngineId)
                if (target.isNotBlank()) loadUrlInCurrentTab(target)
                true
            } else false
        }

        binding.etOmnibox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                updateSuggestions(s?.toString().orEmpty())
            }
        })
    }

    private fun renderEngineStrip() {
        binding.engineStrip.removeAllViews()
        val cur = app.prefs.searchEngineId
        SearchEngines.all.forEach { engine ->
            val tv = TextView(this).apply {
                text = engine.name
                textSize = 12f
                val active = engine.id == cur
                setBackgroundResource(if (active) R.drawable.bg_pill_accent else R.drawable.bg_pill_surface)
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (active) R.color.pv_accent else R.color.pv_muted
                    )
                )
                setPadding(30, 12, 30, 12)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 16 }
                setOnClickListener {
                    app.prefs.searchEngineId = engine.id
                    renderEngineStrip()
                    updateSuggestions(binding.etOmnibox.text.toString())
                }
            }
            binding.engineStrip.addView(tv)
        }
    }

    private fun openOmnibox(initialText: String) {
        renderEngineStrip()
        binding.omniboxOverlay.visibility = View.VISIBLE
        binding.etOmnibox.setText(initialText)
        binding.etOmnibox.setSelection(binding.etOmnibox.text.length)
        binding.etOmnibox.requestFocus()
        updateSuggestions(initialText)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(binding.etOmnibox, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeOmnibox() {
        binding.omniboxOverlay.visibility = View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.etOmnibox.windowToken, 0)
    }

    private fun updateSuggestions(query: String) {
        suggestList.clear()
        val q = query.trim()
        if (q.isNotEmpty()) {
            val resolved = SearchEngines.resolveInput(q, app.prefs.searchEngineId)
            val isUrl = resolved.startsWith("http") && !resolved.contains("?q=") && !resolved.contains("?wd=")
            if (isUrl) {
                suggestList.add(SuggestItem("↗", "直接访问 $q", resolved, resolved))
            }
            app.db.getBookmarks(q).take(4).forEach {
                suggestList.add(SuggestItem("★", it.title, it.url, it.url))
            }
            app.db.getHistory(q, 5).forEach {
                suggestList.add(SuggestItem("↺", it.title, it.url, it.url))
            }
            val engine = SearchEngines.byId(app.prefs.searchEngineId)
            suggestList.add(SuggestItem("⌕", "搜索 “$q”", "使用 ${engine.name}", engine.buildUrl(q)))
        } else {
            app.db.getHistory("", 8).forEach {
                suggestList.add(SuggestItem("↺", it.title, it.url, it.url))
            }
        }
        suggestAdapter.notifyDataSetChanged()
    }

    // --- Tab Management ---
    private fun openNewTab(url: String, switchTo: Boolean) {
        val tab = TabState(id = nextTabId++, url = url, title = if (url == TabState.HOME_URL) "Provia 主页" else url)
        tabs.add(tab)
        if (switchTo) {
            activeIndex = tabs.lastIndex
            attachActiveTab()
            if (!tab.isHome) {
                ensureWebView(tab).loadUrl(url)
            }
        }
        refreshUi()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        removed.webView?.destroy()
        if (tabs.isEmpty()) {
            tabs.add(TabState(id = nextTabId++, url = TabState.HOME_URL, title = "Provia 主页"))
            activeIndex = 0
        } else if (activeIndex >= tabs.size) {
            activeIndex = tabs.lastIndex
        }
        attachActiveTab()
        refreshUi()
    }

    private fun navigateHome() {
        val tab = currentTab
        tab.url = TabState.HOME_URL
        tab.title = "Provia 主页"
        tab.blockedCount.set(0)
        tab.cosmeticCount = 0
        tab.lastCosmeticUrl = ""
        tab.hasSslError = false
        tab.lastSslError = null
        tab.pendingSslHandler?.cancel()
        tab.pendingSslHandler = null
        tab.clearSniffed()
        refreshUi()
    }

    private fun loadUrlInCurrentTab(url: String) {
        val tab = currentTab
        tab.url = url
        tab.blockedCount.set(0)
        tab.cosmeticCount = 0
        tab.lastCosmeticUrl = ""
        tab.hasSslError = false
        tab.lastSslError = null
        tab.clearSniffed()
        val wv = ensureWebView(tab)
        attachActiveTab()
        wv.loadUrl(url)
        refreshUi()
    }

    private fun attachActiveTab() {
        binding.webViewHost.removeAllViews()
        val tab = currentTab
        if (!tab.isHome) {
            val wv = ensureWebView(tab)
            (wv.parent as? ViewGroup)?.removeView(wv)
            binding.webViewHost.addView(
                wv,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        // Lightweight memory cap for Snapdragon 710 devices: trim far background WebViews
        if (tabs.size > 6) {
            tabs.forEachIndexed { i, t ->
                if (kotlin.math.abs(i - activeIndex) > 4 && t.webView != null) {
                    t.webView?.destroy()
                    t.webView = null
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyWebViewSettings(wv: WebView) {
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.textZoom = app.prefs.fontScale

        s.userAgentString = if (app.prefs.desktopUa) {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        } else {
            defaultUserAgent.replace("; wv", "")
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, app.prefs.darkMode)
        }

        // Local WebAuthn / Passkey bridge (Android 14+ Credential Manager, e.g. KeePassDX)
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)
        ) {
            runCatching {
                val mode = if (app.prefs.webAuthnEnabled) {
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                } else {
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_NONE
                }
                WebSettingsCompat.setWebAuthenticationSupport(s, mode)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(tab: TabState): WebView {
        tab.webView?.let { return it }

        val wv = WebView(this)
        applyWebViewSettings(wv)

        // Silent JS sniffer bridge (ONLY attached to web tabs; Home is pure native XML!)
        // Cookie is fetched lazily only when the user actually taps Download.
        wv.addJavascriptInterface(
            SnifferBridge { candidateUrl, pageUrl ->
                if (!cachedSnifferEnabled) return@SnifferBridge
                val ext = SnifferRules.detectExt(candidateUrl) ?: return@SnifferBridge
                val added = tab.addSniffed(
                    SniffedMedia(
                        url = candidateUrl,
                        ext = ext,
                        source = "JS Hook",
                        referer = pageUrl,
                        userAgent = "",
                        cookie = ""
                    )
                )
                if (added && currentTab.id == tab.id) {
                    scheduleSniffDotUpdate()
                }
            },
            "__ProviaSniffer"
        )

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(wv, SnifferRules.JS_HOOK_SCRIPT, setOf("*"))
        }

        wv.setDownloadListener { url, ua, contentDisposition, mimeType, _ ->
            DownloadHelper.handleDownload(
                activity = this,
                url = url,
                userAgent = ua,
                referer = tab.url,
                cookie = CookieManager.getInstance().getCookie(url),
                contentDisposition = contentDisposition,
                mimeType = mimeType
            )
        }

        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val extra = hit.extra ?: return@setOnLongClickListener false
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.IMAGE_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    showLongPressMenu(extra, hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE)
                    true
                }
                else -> false
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                tab.progress = newProgress
                tab.isLoading = newProgress in 1..99
                if (currentTab.id == tab.id) refreshProgress()
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                customVideoView = view
                customVideoCallback = callback
                binding.fullscreenVideoHost.visibility = View.VISIBLE
                binding.fullscreenVideoHost.addView(view)
                EdgeToEdgeHelper.setFullscreen(this@MainActivity, binding.rootContainer, true)
            }

            override fun onHideCustomView() {
                customVideoView?.let { binding.fullscreenVideoHost.removeView(it) }
                customVideoView = null
                customVideoCallback = null
                binding.fullscreenVideoHost.visibility = View.GONE
                EdgeToEdgeHelper.setFullscreen(this@MainActivity, binding.rootContainer, app.prefs.fullscreen)
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
                if (scheme == "http" || scheme == "https" || scheme == "about") return false
                // External app scheme (optional safe chooser)
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val reqUrl = request.url.toString()
                val pageUrl = tab.url

                // 1) adblock-rust network blocking (zero SharedPreferences reads on hot path)
                if (!request.isForMainFrame) {
                    val rtype = inferRequestType(reqUrl, request)
                    val method = request.method ?: "GET"
                    if (app.adblock.shouldBlock(reqUrl, pageUrl, rtype, method)) {
                        tab.blockedCount.incrementAndGet()
                        if (currentTab.id == tab.id) {
                            scheduleBlockedBadgeUpdate()
                        }
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }

                // 2) Silent background media sniffing (no Cookie IPC on hot path!)
                if (cachedSnifferEnabled) {
                    val ext = SnifferRules.detectExt(reqUrl)
                    if (ext != null) {
                        val ref = request.requestHeaders["Referer"] ?: pageUrl
                        val ua = request.requestHeaders["User-Agent"] ?: ""
                        val added = tab.addSniffed(
                            SniffedMedia(reqUrl, ext, "网络层", ref, ua, "")
                        )
                        if (added && currentTab.id == tab.id) {
                            scheduleSniffDotUpdate()
                        }
                    }
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                tab.url = url
                tab.isLoading = true
                tab.progress = 5
                tab.blockedCount.set(0)
                tab.cosmeticCount = 0
                tab.lastCosmeticUrl = ""
                tab.hasSslError = false
                tab.lastSslError = null
                tab.clearSniffed()
                if (currentTab.id == tab.id) refreshUi()
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                tab.isLoading = false
                tab.progress = 100
                val histTitle = tab.title
                app.appScope.launch {
                    app.db.addHistory(histTitle, url)
                }

                // Inject JS hook fallback on older WebViews
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
                    cachedSnifferEnabled
                ) {
                    view.evaluateJavascript(SnifferRules.JS_HOOK_SCRIPT, null)
                }

                // Inject adblock-rust cosmetic CSS + uBO scriptlets once per URL inside rAF
                if (app.prefs.adblockEnabled && tab.lastCosmeticUrl != url) {
                    tab.lastCosmeticUrl = url
                    uiScope.launch(Dispatchers.IO) {
                        val css = app.adblock.getCosmeticCss(url)
                        val script = app.adblock.getCosmeticScript(url)
                        if (css.isNotBlank() || script.isNotBlank()) {
                            val selectorCount = if (css.isNotBlank()) css.count { it == ',' } + 1 else 0
                            tab.cosmeticCount = selectorCount
                            val escapedCss = if (css.isNotBlank()) JSONObject.quote(css) else null
                            view.post {
                                if (escapedCss != null) {
                                    view.evaluateJavascript(
                                        "requestAnimationFrame(function(){var s=document.createElement('style');s.textContent=$escapedCss;(document.head||document.documentElement).appendChild(s);});",
                                        null
                                    )
                                }
                                if (script.isNotBlank()) {
                                    view.evaluateJavascript(script, null)
                                }
                            }
                        }
                    }
                }

                if (currentTab.id == tab.id) refreshUi()
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError
            ) {
                tab.hasSslError = true
                tab.lastSslError = error
                tab.pendingSslHandler = handler
                if (!app.prefs.sslErrorWarn) {
                    handler.cancel()
                    return
                }
                if (currentTab.id == tab.id) {
                    refreshUi()
                    SslCertSheet.show(
                        context = this@MainActivity,
                        scope = uiScope,
                        pageUrl = error.url ?: tab.url,
                        webViewCert = error.certificate,
                        sslError = error,
                        onProceedOnce = {
                            tab.pendingSslHandler = null
                            handler.proceed()
                        },
                        onGoBackSafe = {
                            tab.pendingSslHandler = null
                            handler.cancel()
                            if (view.canGoBack()) view.goBack() else navigateHome()
                        }
                    )
                } else {
                    handler.cancel()
                }
            }
        }

        tab.webView = wv
        return wv
    }

    private fun inferRequestType(url: String, req: WebResourceRequest): String {
        val accept = req.requestHeaders["Accept"]?.lowercase(Locale.US).orEmpty()
        val lower = url.lowercase(Locale.US)
        val qIdx = lower.indexOf('?')
        val path = if (qIdx >= 0) lower.substring(0, qIdx) else lower
        return when {
            path.endsWith(".js") || path.endsWith(".mjs") || accept.contains("javascript") -> "script"
            path.endsWith(".css") || accept.contains("text/css") -> "stylesheet"
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".webp") || path.endsWith(".gif") || path.endsWith(".svg") ||
                path.endsWith(".ico") || path.endsWith(".avif") || accept.contains("image/") -> "image"
            path.endsWith(".woff2") || path.endsWith(".woff") || path.endsWith(".ttf") ||
                path.endsWith(".otf") || accept.contains("font/") -> "font"
            path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".webm") ||
                path.endsWith(".mp3") || path.endsWith(".m4a") || accept.contains("video/") ||
                accept.contains("audio/") -> "media"
            accept.contains("text/html") && !req.isForMainFrame -> "sub_frame"
            accept.contains("application/json") || accept.contains("xmlhttprequest") -> "xmlhttprequest"
            else -> "other"
        }
    }

    private fun scheduleBlockedBadgeUpdate() {
        if (!blockedBadgePending) {
            blockedBadgePending = true
            mainHandler.postDelayed(blockedBadgeRunnable, 150L)
        }
    }

    private fun scheduleSniffDotUpdate() {
        if (!sniffDotPending) {
            sniffDotPending = true
            mainHandler.postDelayed(sniffDotRunnable, 150L)
        }
    }

    // --- UI Sync ---
    private fun refreshUi() {
        val tab = currentTab
        val onHome = tab.isHome

        binding.homeContainer.visibility = if (onHome) View.VISIBLE else View.GONE
        binding.webViewHost.visibility = if (onHome) View.GONE else View.VISIBLE
        binding.urlBarContainer.visibility =
            if (!onHome && !app.prefs.fullscreen) View.VISIBLE else View.GONE
        binding.btnExitFullscreen.visibility =
            if (!onHome && app.prefs.fullscreen) View.VISIBLE else View.GONE

        if (!onHome) {
            binding.tvUrl.text = tab.url.removePrefix("https://").removePrefix("http://")
            binding.tvBlockedCount.text =
                if (app.prefs.adblockEnabled && !app.adblock.isWhitelisted(tab.url)) {
                    tab.blockedCount.get().toString()
                } else "关"
            if (tab.hasSslError) {
                binding.btnSslLock.setImageResource(R.drawable.ic_alert_triangle)
                binding.btnSslLock.setColorFilter(ContextCompat.getColor(this, R.color.pv_danger))
            } else {
                binding.btnSslLock.setImageResource(R.drawable.ic_lock)
                binding.btnSslLock.setColorFilter(
                    ContextCompat.getColor(
                        this,
                        if (tab.url.startsWith("https://", true)) R.color.pv_ok else R.color.pv_muted
                    )
                )
            }
        }

        val count = tabs.size
        binding.tvTabCount.text = if (count > 99) "∞" else count.toString()
        binding.tvTabCount.textSize = if (count >= 10) 8f else 9.5f

        binding.btnBack.alpha = 1f
        binding.btnForward.alpha = 1f

        updateSniffDot()
        refreshProgress()
    }

    private fun updateSniffDot() {
        binding.sniffMenuDot.visibility =
            if (!currentTab.isHome && currentTab.sniffedCount() > 0) View.VISIBLE else View.GONE
    }

    private fun refreshProgress() {
        val tab = currentTab
        val showBar = !tab.isHome && !app.prefs.fullscreen
        val loading = tab.isLoading && showBar

        // Update refresh/stop icon ONLY when state actually transitions
        if (lastRefreshIconLoading != tab.isLoading) {
            lastRefreshIconLoading = tab.isLoading
            binding.btnRefresh.setImageResource(
                if (tab.isLoading) R.drawable.ic_close else R.drawable.ic_refresh
            )
        }

        if (!showBar) {
            progressAnimator?.cancel()
            binding.pageProgress.animate().cancel()
            binding.pageProgress.visibility = View.GONE
            return
        }

        val target = (tab.progress.coerceIn(0, 100)) * 10
        if (loading) {
            if (binding.pageProgress.visibility != View.VISIBLE) {
                binding.pageProgress.alpha = 1f
                binding.pageProgress.progress = 0
                binding.pageProgress.visibility = View.VISIBLE
            }
            binding.pageProgress.animate().cancel()
            binding.pageProgress.alpha = 1f
            progressAnimator?.cancel()
            val startVal = binding.pageProgress.progress
            val endVal = if (target > startVal || tab.progress <= 10) target else startVal
            progressAnimator = ObjectAnimator.ofInt(binding.pageProgress, "progress", startVal, endVal).apply {
                duration = 200L
                interpolator = DecelerateInterpolator()
                start()
            }
        } else if (binding.pageProgress.visibility == View.VISIBLE) {
            progressAnimator?.cancel()
            progressAnimator = ObjectAnimator.ofInt(
                binding.pageProgress, "progress", binding.pageProgress.progress, 1000
            ).apply {
                duration = 140L
                interpolator = DecelerateInterpolator()
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        binding.pageProgress.animate()
                            .alpha(0f)
                            .setDuration(180L)
                            .withEndAction {
                                binding.pageProgress.visibility = View.GONE
                                binding.pageProgress.alpha = 1f
                                binding.pageProgress.progress = 0
                            }
                            .start()
                    }
                })
                start()
            }
        }
    }

    // --- Via-style Compact Bottom Menu (5x2 + 3-key footer, NO cert item) ---
    private fun showBottomMenuSheet() {
        val dialog = BottomSheetDialog(this)
        val b = SheetBottomMenuBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        data class MenuAction(
            val iconRes: Int,
            val label: String,
            val badge: String = "",
            val active: Boolean = false,
            val onClick: () -> Unit
        )

        val sniffCount = currentTab.sniffedCount()
        val blockedCount = currentTab.blockedCount.get()
        val actions = listOf(
            MenuAction(R.drawable.ic_bookmark, "书签") {
                startActivity(Intent(this, BookmarksActivity::class.java).putExtra("tab", "bm"))
            },
            MenuAction(R.drawable.ic_history, "历史") {
                startActivity(Intent(this, BookmarksActivity::class.java).putExtra("tab", "hist"))
            },
            MenuAction(R.drawable.ic_download, "下载") {
                startActivity(Intent(this, DownloadsActivity::class.java))
            },
            MenuAction(
                R.drawable.ic_sniff_signal, "嗅探",
                badge = if (sniffCount > 0) sniffCount.toString() else ""
            ) { showSniffSheet() },
            MenuAction(R.drawable.ic_moon, "夜间", active = app.prefs.darkMode) {
                app.prefs.darkMode = !app.prefs.darkMode
                AppCompatDelegate.setDefaultNightMode(
                    if (app.prefs.darkMode) AppCompatDelegate.MODE_NIGHT_YES
                    else AppCompatDelegate.MODE_NIGHT_NO
                )
            },
            MenuAction(R.drawable.ic_bookmark_add, "加书签") {
                if (!currentTab.isHome) {
                    app.db.addBookmark(currentTab.title, currentTab.url)
                    Toast.makeText(this, "已加入书签", Toast.LENGTH_SHORT).show()
                }
            },
            MenuAction(R.drawable.ic_desktop, "电脑版", active = app.prefs.desktopUa) {
                app.prefs.desktopUa = !app.prefs.desktopUa
                currentTab.webView?.let { wv ->
                    applyWebViewSettings(wv)
                    wv.reload()
                }
            },
            MenuAction(R.drawable.ic_fullscreen, "全屏", active = app.prefs.fullscreen) {
                app.prefs.fullscreen = !app.prefs.fullscreen
                EdgeToEdgeHelper.setFullscreen(this, binding.rootContainer, app.prefs.fullscreen)
                refreshUi()
            },
            MenuAction(
                R.drawable.ic_adblock, "拦截",
                badge = if (app.prefs.adblockEnabled && blockedCount > 0) blockedCount.toString() else "",
                active = app.prefs.adblockEnabled
            ) { showAdblockSheet() },
            MenuAction(R.drawable.ic_search, "查找") {
                if (!currentTab.isHome) showFindInPageDialog()
            }
        )

        val normalColor = ContextCompat.getColor(this, R.color.pv_text)
        val accentColor = ContextCompat.getColor(this, R.color.pv_accent)

        actions.forEach { act ->
            val itemB = ItemMenuActionBinding.inflate(layoutInflater, b.menuGrid, false)
            itemB.ivMenuIcon.setImageResource(act.iconRes)
            itemB.ivMenuIcon.setColorFilter(if (act.active) accentColor else normalColor)
            itemB.tvMenuLabel.text = act.label
            itemB.tvMenuLabel.setTextColor(if (act.active) accentColor else normalColor)
            if (act.badge.isNotEmpty()) {
                itemB.tvMenuBadge.visibility = View.VISIBLE
                itemB.tvMenuBadge.text = act.badge
            }
            itemB.root.layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            }
            itemB.root.setOnClickListener {
                dialog.dismiss()
                act.onClick()
            }
            b.menuGrid.addView(itemB.root)
        }

        b.btnMenuSettings.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        b.btnMenuCollapse.setOnClickListener { dialog.dismiss() }
        b.btnMenuExit.setOnClickListener {
            dialog.dismiss()
            exitApp()
        }

        dialog.show()
    }

    // --- Via-style Compact List Tab Switcher ---
    private fun showTabsSheet() {
        val dialog = BottomSheetDialog(this)
        val b = SheetTabsBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val maxH = (resources.displayMetrics.heightPixels * 0.52f).toInt()
        b.rvTabs.layoutManager = LinearLayoutManager(this)

        lateinit var adapter: TabsAdapter
        adapter = TabsAdapter(
            items = tabs,
            activeIndexProvider = { activeIndex },
            onSelect = { idx ->
                activeIndex = idx
                attachActiveTab()
                refreshUi()
                dialog.dismiss()
            },
            onClose = { idx ->
                closeTab(idx)
                adapter.notifyDataSetChanged()
                b.tvTabsSummary.text = "共 ${tabs.size} 个标签"
            }
        )
        b.rvTabs.adapter = adapter
        b.rvTabs.post {
            if (b.rvTabs.height > maxH) {
                b.rvTabs.layoutParams = b.rvTabs.layoutParams.apply { height = maxH }
            }
        }
        b.tvTabsSummary.text = "共 ${tabs.size} 个标签"

        b.btnTabsClear.setOnClickListener {
            tabs.forEach { it.webView?.destroy() }
            tabs.clear()
            tabs.add(TabState(id = nextTabId++, url = TabState.HOME_URL, title = "Provia 主页"))
            activeIndex = 0
            attachActiveTab()
            refreshUi()
            dialog.dismiss()
        }
        b.btnTabsNew.setOnClickListener {
            dialog.dismiss()
            openNewTab(TabState.HOME_URL, switchTo = true)
        }
        dialog.show()
    }

    // --- Silent Sniff Results Sheet (opened manually only) ---
    private fun showSniffSheet() {
        val dialog = BottomSheetDialog(this)
        val b = SheetSniffBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val list = currentTab.snapshotSniffed()
        b.tvSniffTitle.text = "嗅探到的媒体资源 (${list.size})"
        b.tvSniffEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        b.rvSniffItems.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE

        b.rvSniffItems.layoutManager = LinearLayoutManager(this)
        b.rvSniffItems.adapter = MediaAdapter(list) { action, item ->
            when (action) {
                "copy" -> copyToClipboard("媒体直链", item.url)
                "play" -> DownloadHelper.openExternalPlayer(this, item.url)
                "download" -> {
                    // Lazy cookie lookup only when user actually starts a download
                    val cookie = item.cookie.ifBlank {
                        runCatching { CookieManager.getInstance().getCookie(item.url) }.getOrNull().orEmpty()
                    }
                    val ua = item.userAgent.ifBlank {
                        currentTab.webView?.settings?.userAgentString.orEmpty()
                    }
                    DownloadHelper.handleDownload(
                        activity = this,
                        url = item.url,
                        userAgent = ua,
                        referer = item.referer,
                        cookie = cookie,
                        mimeType = item.mimeType
                    )
                }
            }
        }
        b.btnSniffClear.setOnClickListener {
            currentTab.clearSniffed()
            updateSniffDot()
            dialog.dismiss()
        }
        b.btnSniffClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // --- Adblock Sheet ---
    private fun showAdblockSheet() {
        val dialog = BottomSheetDialog(this)
        val b = SheetAdblockBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val tab = currentTab
        val host = runCatching { Uri.parse(tab.url).host }.getOrNull().orEmpty()
        b.tvAdHost.text = if (host.isNotBlank()) "广告拦截 · $host" else "广告拦截"
        b.tvStatBlocked.text = tab.blockedCount.get().toString()
        b.tvStatCosmetic.text = tab.cosmeticCount.toString()
        b.tvStatRules.text = formatCount(app.adblock.ruleCount)
        b.tvAdEngineNote.text = app.adblock.lastStatus

        val siteEnabled = app.prefs.adblockEnabled && (host.isBlank() || !app.adblock.isWhitelisted(tab.url))
        b.swSiteAdblock.isChecked = siteEnabled
        b.swSiteAdblock.isEnabled = host.isNotBlank() && app.prefs.adblockEnabled
        b.swSiteAdblock.setOnCheckedChangeListener { _, _ ->
            if (host.isNotBlank()) {
                val nowOn = app.adblock.toggleWhitelist(host)
                Toast.makeText(
                    this,
                    if (nowOn) "已恢复拦截 $host" else "已将 $host 加入白名单",
                    Toast.LENGTH_SHORT
                ).show()
                tab.webView?.reload()
                refreshUi()
            }
        }

        b.btnOpenFilters.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(this, FiltersActivity::class.java))
        }
        dialog.show()
    }

    private fun showFindInPageDialog() {
        val et = EditText(this).apply { hint = "输入页内查找关键词" }
        MaterialAlertDialogBuilder(this)
            .setTitle("页内查找")
            .setView(et)
            .setPositiveButton("查找") { _, _ ->
                currentTab.webView?.findAllAsync(et.text.toString())
            }
            .setNegativeButton("清除") { _, _ ->
                currentTab.webView?.clearMatches()
            }
            .show()
    }

    private fun showLongPressMenu(targetUrl: String, isImage: Boolean) {
        val options = mutableListOf("新标签页打开", "后台打开", "复制链接")
        if (isImage) options.add("保存图片")
        options.add("屏蔽此域名（写入自定义规则）")

        MaterialAlertDialogBuilder(this)
            .setTitle(targetUrl)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "新标签页打开" -> openNewTab(targetUrl, true)
                    "后台打开" -> openNewTab(targetUrl, false)
                    "复制链接" -> copyToClipboard("链接", targetUrl)
                    "保存图片" -> DownloadHelper.handleDownload(
                        this, targetUrl,
                        userAgent = currentTab.webView?.settings?.userAgentString,
                        referer = currentTab.url
                    )
                    "屏蔽此域名（写入自定义规则）" -> {
                        val host = runCatching { Uri.parse(targetUrl).host }.getOrNull()
                        if (!host.isNullOrBlank()) {
                            app.prefs.customRules = (app.prefs.customRules.trim() + "\n||$host^").trim()
                            app.appScope.launch { app.adblock.rebuildFromLocalFiles() }
                            Toast.makeText(this, "已添加规则 ||$host^", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.show()
    }

    private fun exitApp() {
        if (app.prefs.clearOnExit) {
            app.db.clearHistory()
            CookieManager.getInstance().removeAllCookies(null)
            currentTab.webView?.clearCache(true)
        }
        finishAndRemoveTask()
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "已复制 $label", Toast.LENGTH_SHORT).show()
    }

    private fun formatCount(n: Int): String = when {
        n >= 1000 -> "${n / 1000}k"
        else -> n.toString()
    }

    // --- Adapters ---
    private class ShortcutAdapter(
        private val items: List<ShortcutEntry>,
        private val onClick: (ShortcutEntry) -> Unit,
        private val onLongClick: (ShortcutEntry) -> Unit
    ) : RecyclerView.Adapter<ShortcutAdapter.VH>() {
        class VH(val b: ItemShortcutBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemShortcutBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvShortcutIcon.text =
                if (item.id < 0) "＋" else item.title.take(1).uppercase(Locale.US)
            holder.b.tvShortcutTitle.text = item.title
            holder.b.root.setOnClickListener { onClick(item) }
            holder.b.root.setOnLongClickListener { onLongClick(item); true }
        }
    }

    private class SuggestAdapter(
        private val items: List<SuggestItem>,
        private val onClick: (SuggestItem) -> Unit
    ) : RecyclerView.Adapter<SuggestAdapter.VH>() {
        class VH(val b: ItemSimpleRowBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemSimpleRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvRowBadge.text = item.badge
            holder.b.tvRowTitle.text = item.title
            holder.b.tvRowSub.text = item.sub
            holder.b.root.setOnClickListener { onClick(item) }
        }
    }

    private class TabsAdapter(
        private val items: List<TabState>,
        private val activeIndexProvider: () -> Int,
        private val onSelect: (Int) -> Unit,
        private val onClose: (Int) -> Unit
    ) : RecyclerView.Adapter<TabsAdapter.VH>() {
        class VH(val b: ItemTabRowBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemTabRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val active = position == activeIndexProvider()
            val ctx = holder.b.root.context
            holder.b.tabRowRoot.setBackgroundResource(
                if (active) R.drawable.bg_tab_row_active else 0
            )
            holder.b.tvTabFav.text = if (item.isHome) "P" else item.title.take(1).uppercase(Locale.US)
            holder.b.tvTabFav.setTextColor(
                ContextCompat.getColor(ctx, if (active) R.color.pv_accent else R.color.pv_muted)
            )
            holder.b.tvTabTitle.text = item.title
            holder.b.tvTabTitle.setTextColor(
                ContextCompat.getColor(ctx, if (active) R.color.pv_accent else R.color.pv_text)
            )
            holder.b.root.setOnClickListener { onSelect(holder.bindingAdapterPosition) }
            holder.b.btnTabClose.setOnClickListener { onClose(holder.bindingAdapterPosition) }
        }
    }

    private class MediaAdapter(
        private val items: List<SniffedMedia>,
        private val onAction: (String, SniffedMedia) -> Unit
    ) : RecyclerView.Adapter<MediaAdapter.VH>() {
        class VH(val b: ItemMediaBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvMediaExt.text = item.ext
            holder.b.tvMediaUrl.text = item.url
            holder.b.tvMediaMeta.text = "来源：${item.source} · Referer: ${item.referer.ifBlank { "无" }}"
            holder.b.btnMediaCopy.setOnClickListener { onAction("copy", item) }
            holder.b.btnMediaPlay.setOnClickListener { onAction("play", item) }
            holder.b.btnMediaDownload.setOnClickListener { onAction("download", item) }
        }
    }
}
