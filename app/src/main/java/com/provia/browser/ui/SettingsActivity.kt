package com.provia.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.webkit.WebViewFeature
import java.security.MessageDigest
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.provia.browser.BuildConfig
import com.provia.browser.ProviaApp
import com.provia.browser.data.SearchEngines
import com.provia.browser.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val app: ProviaApp get() = application as ProviaApp

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(app.db.exportAllJson(app.prefs).toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "备份导出成功", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this, "导出失败：${it.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.apply(this, binding.pageRoot, app.prefs.darkMode)

        binding.btnBack.setOnClickListener { finish() }
        binding.tvVersion.text = "Provia ${BuildConfig.VERSION_NAME} arm64"

        syncLabels()

        binding.rowSearchEngine.setOnClickListener {
            val names = SearchEngines.all.map { it.name }.toTypedArray()
            val cur = SearchEngines.all.indexOfFirst { it.id == app.prefs.searchEngineId }.coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("选择默认搜索引擎")
                .setSingleChoiceItems(names, cur) { d, which ->
                    app.prefs.searchEngineId = SearchEngines.all[which].id
                    syncLabels()
                    d.dismiss()
                }.show()
        }

        binding.swRestoreTabs.isChecked = app.prefs.restoreTabs
        binding.swRestoreTabs.setOnCheckedChangeListener { _, checked ->
            app.prefs.restoreTabs = checked
        }

        binding.rowDownloader.setOnClickListener {
            val modes = arrayOf("system", "ask", "external")
            val labels = arrayOf(
                "本机系统下载 (DownloadManager)",
                "每次下载询问",
                "外部下载器 (Intent 唤起 1DM / ADM / Aria2)"
            )
            val cur = modes.indexOf(app.prefs.downloaderMode).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("默认下载器")
                .setSingleChoiceItems(labels, cur) { d, which ->
                    app.prefs.downloaderMode = modes[which]
                    syncLabels()
                    d.dismiss()
                }.show()
        }

        // Font scale SeekBar: progress 0..15 -> 75%..150% (step 5%)
        val currentScale = app.prefs.fontScale
        binding.seekFontScale.progress = (currentScale - 75) / 5
        updateFontPreview(currentScale)
        binding.seekFontScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 75 + progress * 5
                app.prefs.fontScale = pct
                updateFontPreview(pct)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.swFullscreen.isChecked = app.prefs.fullscreen
        binding.swFullscreen.setOnCheckedChangeListener { _, checked ->
            app.prefs.fullscreen = checked
            EdgeToEdgeHelper.setFullscreen(this, binding.pageRoot, checked)
        }

        binding.swDarkMode.isChecked = app.prefs.darkMode
        binding.swDarkMode.setOnCheckedChangeListener { _, checked ->
            app.prefs.darkMode = checked
            AppCompatDelegate.setDefaultNightMode(
                if (checked) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }

        binding.swAdblock.isChecked = app.prefs.adblockEnabled
        binding.swAdblock.setOnCheckedChangeListener { _, checked ->
            app.prefs.adblockEnabled = checked
            app.adblock.syncCacheFromPrefs()
        }

        binding.rowFilters.setOnClickListener {
            startActivity(Intent(this, FiltersActivity::class.java))
        }

        binding.swSslWarn.isChecked = app.prefs.sslErrorWarn
        binding.swSslWarn.setOnCheckedChangeListener { _, checked ->
            app.prefs.sslErrorWarn = checked
        }

        binding.swWebAuthn.isChecked = app.prefs.webAuthnEnabled
        binding.swWebAuthn.setOnCheckedChangeListener { _, checked ->
            app.prefs.webAuthnEnabled = checked
            updateWebAuthnStatus()
        }
        binding.rowWebAuthnInfo.setOnClickListener {
            showWebAuthnSignatureDialog()
        }
        updateWebAuthnStatus()

        binding.swClearOnExit.isChecked = app.prefs.clearOnExit
        binding.swClearOnExit.setOnCheckedChangeListener { _, checked ->
            app.prefs.clearOnExit = checked
        }

        binding.swSniffer.isChecked = app.prefs.snifferEnabled
        binding.swSniffer.setOnCheckedChangeListener { _, checked ->
            app.prefs.snifferEnabled = checked
        }

        binding.rowExportBackup.setOnClickListener {
            exportLauncher.launch("provia-backup.json")
        }
    }

    private fun syncLabels() {
        binding.tvEngineSub.text = SearchEngines.byId(app.prefs.searchEngineId).name
        binding.tvDownloaderSub.text = when (app.prefs.downloaderMode) {
            "ask" -> "每次下载询问"
            "external" -> "外部下载器（Intent 唤起 1DM / ADM / Aria2）"
            else -> "本机系统下载（DownloadManager）"
        }
    }

    private fun updateFontPreview(pct: Int) {
        binding.tvFontScale.text = "$pct%"
        binding.tvFontPreview.textSize = 12f * (pct / 100f)
    }

    private fun updateWebAuthnStatus() {
        val sdkOk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val webViewOk = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)
        binding.tvWebAuthnSub.text = when {
            !sdkOk -> "当前系统低于 Android 14，不支持 Credential Manager"
            !webViewOk -> "当前系统 WebView 不支持 WebAuthn（请更新 WebView）"
            !app.prefs.webAuthnEnabled -> "已关闭（点击查看包名与签名 SHA-256）"
            else -> "已启用 · 点击查看签名 SHA-256（供 KeePassDX 信任）"
        }
    }

    private fun showWebAuthnSignatureDialog() {
        val sha256 = getAppCertSha256() ?: "读取失败"
        val msg = "包名：${packageName}\n\n签名 SHA-256：\n$sha256\n\n提示：在 KeePassDX → 设置 → 表单填充 → 通行密钥设置 → 特权应用 中信任本应用即可使用。"
        MaterialAlertDialogBuilder(this)
            .setTitle("通行密钥（KeePassDX）信息")
            .setMessage(msg)
            .setPositiveButton("复制 SHA-256") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SHA-256", sha256))
                Toast.makeText(this, "已复制 SHA-256", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun getAppCertSha256(): String? = runCatching {
        val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val pi = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            val pi = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            pi.signatures?.firstOrNull()?.toByteArray()
        } ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        digest.joinToString(":") { "%02X".format(it) }
    }.getOrNull()
}
