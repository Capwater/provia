package com.provia.browser.ui

import android.os.Bundle
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.provia.browser.ProviaApp
import com.provia.browser.R
import com.provia.browser.data.FilterSubscription
import com.provia.browser.databinding.ActivityFiltersBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FiltersActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFiltersBinding
    private val app: ProviaApp get() = application as ProviaApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dateFmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFiltersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.apply(this, binding.pageRoot, app.prefs.darkMode)

        binding.btnBack.setOnClickListener { finish() }
        binding.etCustomRules.setText(app.prefs.customRules)
        binding.etWhitelist.setText(app.prefs.whitelist.sorted().joinToString("\n"))

        renderSubscriptions()
        refreshStatus()

        binding.btnAddSubscription.setOnClickListener { showAddSubDialog() }
        binding.btnUpdateAll.setOnClickListener {
            binding.btnUpdateAll.isEnabled = false
            binding.tvFilterStatus.text = "正在下载并编译规则列表…"
            scope.launch {
                val (_, msg) = app.adblock.updateAllSubscriptions()
                binding.tvFilterStatus.text = msg
                binding.btnUpdateAll.isEnabled = true
                renderSubscriptions()
                Toast.makeText(this@FiltersActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnSaveCustom.setOnClickListener {
            app.prefs.customRules = binding.etCustomRules.text.toString()
            app.prefs.whitelist = binding.etWhitelist.text.toString()
                .lines().map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
            scope.launch(Dispatchers.IO) {
                val count = app.adblock.rebuildFromLocalFiles()
                runOnUiThread {
                    refreshStatus()
                    Toast.makeText(this@FiltersActivity, "已保存并编译 $count 条规则", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    private fun refreshStatus() {
        binding.tvFilterStatus.text = if (app.adblock.isNativeAvailable) {
            app.adblock.lastStatus
        } else {
            "提示：当前 APK 未包含 libadblock_jni.so（请通过 GitHub Actions 编译完整 arm64-v8a 包）"
        }
    }

    private fun renderSubscriptions() {
        binding.subscriptionsContainer.removeAllViews()
        val subs = app.prefs.getSubscriptions().toMutableList()
        subs.forEachIndexed { idx, sub ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 22, 0, 22)
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val title = TextView(this).apply {
                text = sub.name
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.pv_text))
            }
            val updated = if (sub.lastUpdated > 0) "更新：${dateFmt.format(Date(sub.lastUpdated))}" else "尚未更新"
            val subtitle = TextView(this).apply {
                text = "$updated · ${sub.url}"
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(ContextCompat.getColor(context, R.color.pv_muted))
            }
            textCol.addView(title)
            textCol.addView(subtitle)

            val sw = MaterialSwitch(this).apply {
                isChecked = sub.enabled
                setOnCheckedChangeListener { _, checked ->
                    subs[idx] = sub.copy(enabled = checked)
                    app.prefs.saveSubscriptions(subs)
                }
            }
            row.addView(textCol)
            row.addView(sw)
            row.setOnLongClickListener {
                MaterialAlertDialogBuilder(this)
                    .setTitle(sub.name)
                    .setPositiveButton("删除订阅") { _, _ ->
                        subs.removeAt(idx)
                        app.prefs.saveSubscriptions(subs)
                        renderSubscriptions()
                    }
                    .setNegativeButton("取消", null)
                    .show()
                true
            }
            binding.subscriptionsContainer.addView(row)
        }
    }

    private fun showAddSubDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etName = EditText(this).apply { hint = "订阅名称（如 uBlock filters）" }
        val etUrl = EditText(this).apply { hint = "规则列表 URL（https://...）" }
        wrap.addView(etName)
        wrap.addView(etUrl)
        MaterialAlertDialogBuilder(this)
            .setTitle("添加订阅")
            .setView(wrap)
            .setPositiveButton("添加") { _, _ ->
                val u = etUrl.text.toString().trim()
                if (u.startsWith("http")) {
                    val list = app.prefs.getSubscriptions().toMutableList()
                    list.add(FilterSubscription(etName.text.toString().trim().ifBlank { u }, u, true))
                    app.prefs.saveSubscriptions(list)
                    renderSubscriptions()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
