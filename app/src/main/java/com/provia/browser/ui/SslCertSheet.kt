package com.provia.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.provia.browser.R
import com.provia.browser.databinding.SheetSslBinding
import com.provia.browser.security.SslCertInspector
import com.provia.browser.security.SslDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 2-state SSL/TLS Inspector Sheet:
 * - Safe HTTPS (shows exact requested protocol summary + core fields + collapsible fingerprints)
 * - Error Warning (expired / self-signed / mismatch)
 * NOTE: Plain HTTP is intentionally allowed normally without nagging warnings.
 */
object SslCertSheet {

    fun show(
        context: Context,
        scope: CoroutineScope,
        pageUrl: String,
        webViewCert: SslCertificate?,
        sslError: SslError? = null,
        onProceedOnce: (() -> Unit)? = null,
        onGoBackSafe: (() -> Unit)? = null
    ) {
        val host = runCatching { Uri.parse(pageUrl).host }.getOrNull().orEmpty().ifBlank { pageUrl }
        val dialog = BottomSheetDialog(context)
        val b = SheetSslBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(b.root)

        b.btnSslClose.setOnClickListener { dialog.dismiss() }

        var techExpanded = false
        b.btnToggleSslTech.setOnClickListener {
            techExpanded = !techExpanded
            b.tvSslTechInfo.visibility = if (techExpanded) View.VISIBLE else View.GONE
            b.btnToggleSslTech.text = if (techExpanded) "收起指纹/公钥" else "展开指纹/公钥"
        }

        val initialCert = sslError?.certificate ?: webViewCert
        var details: SslDetails? = SslCertInspector.fromWebViewCert(host, initialCert)

        fun bindDetails(d: SslDetails?) {
            if (d == null) {
                b.tvSslCoreInfo.text = "当前页面未提供 HTTPS 证书（普通 HTTP 连接可正常浏览）。"
                b.tvProtocolCipher.text = "当前连接未使用 TLS 加密"
                b.tvProtocolVersion.visibility = View.GONE
                b.tvSslChain.text = "无证书链"
                return
            }

            val daysText = d.remainingDays?.let {
                if (it >= 0) "剩余 $it 天到期" else "已过期 ${-it} 天"
            }.orEmpty()

            if (sslError == null) {
                b.sslHeroCard.setBackgroundResource(R.drawable.bg_card_ok)
                b.ivSslHero.setImageResource(R.drawable.ic_lock)
                b.ivSslHero.setColorFilter(ContextCompat.getColor(context, R.color.pv_ok))
                b.tvSslHeroTitle.text = "连接安全 · 证书有效"
                b.tvSslHeroTitle.setTextColor(ContextCompat.getColor(context, R.color.pv_ok))
                b.tvSslHeroSub.text = "$host · $daysText"
                b.tvSslWarningDetails.visibility = View.GONE
                b.sslSafeActions.visibility = View.VISIBLE
                b.sslErrorActions.visibility = View.GONE
            } else {
                b.sslHeroCard.setBackgroundResource(R.drawable.bg_card_danger)
                b.ivSslHero.setImageResource(R.drawable.ic_alert_triangle)
                b.ivSslHero.setColorFilter(ContextCompat.getColor(context, R.color.pv_danger))
                b.tvSslHeroTitle.text = "证书异常 · 连接不受信任"
                b.tvSslHeroTitle.setTextColor(ContextCompat.getColor(context, R.color.pv_danger))
                b.tvSslHeroSub.text = "$host · ${primaryErrorLabel(sslError.primaryError)}"
                b.tvSslWarningDetails.visibility = View.VISIBLE
                b.tvSslWarningDetails.text = buildWarningText(sslError)
                b.sslSafeActions.visibility = View.GONE
                b.sslErrorActions.visibility = View.VISIBLE
            }

            val sanPreview = if (d.sanList.isEmpty()) "无" else d.sanList.take(4).joinToString(", ") +
                if (d.sanList.size > 4) " 等 ${d.sanList.size} 个" else ""

            b.tvSslCoreInfo.text = buildString {
                append("颁发给：${d.subjectCn}\n")
                append("备用域名：$sanPreview\n")
                append("颁发机构：${d.issuerCn}\n")
                append("有效期：${SslCertInspector.formatDate(d.validFrom)} 至 ${SslCertInspector.formatDate(d.validTo)}")
                if (daysText.isNotEmpty()) append("（$daysText）")
            }

            b.tvSslTechInfo.text = buildString {
                append("公钥规格：${d.publicKeyInfo}\n")
                append("签名算法：${d.sigAlg}\n")
                append("序列号：${d.serialHex}\n")
                append("SHA-256：${d.sha256Fingerprint}")
            }

            if (!d.tlsVersion.isNullOrBlank() && !d.cipherName.isNullOrBlank()) {
                val kex = d.keyExchange ?: "ECDHE"
                b.tvProtocolCipher.text = Html.fromHtml(
                    "你的“<b>$host</b>”连接使用 <b>${d.cipherName}</b> 加密，并设有 <b>$kex</b> 密钥交换机制。",
                    Html.FROM_HTML_MODE_LEGACY
                )
                b.tvProtocolVersion.visibility = View.VISIBLE
                b.tvProtocolVersion.text = Html.fromHtml(
                    "这个连接使用 <b>${d.tlsVersion}</b>",
                    Html.FROM_HTML_MODE_LEGACY
                )
            }

            if (d.chain.isNotEmpty()) {
                b.tvSslChain.text = d.chain.mapIndexed { idx, (cn, role) ->
                    val prefix = if (idx == 0) "● " else "│\n● "
                    "$prefix$cn\n   $role"
                }.joinToString("\n")
            } else if (sslError != null) {
                b.tvSslChain.text = "● ${d.subjectCn}\n   无法溯源到受信任的根证书"
            }

            b.btnCopySha256.setOnClickListener {
                copyText(context, "SHA-256", d.sha256Fingerprint)
            }
            b.btnCopyPem.setOnClickListener {
                if (d.pem.isNotBlank()) copyText(context, "PEM 证书", d.pem)
                else Toast.makeText(context, "暂无可导出的 PEM 数据", Toast.LENGTH_SHORT).show()
            }
        }

        b.btnSslProceed.setOnClickListener {
            dialog.dismiss()
            onProceedOnce?.invoke()
        }
        b.btnSslGoBack.setOnClickListener {
            dialog.dismiss()
            onGoBackSafe?.invoke()
        }

        bindDetails(details)
        dialog.show()

        // Deep handshake for protocol version, cipher suite, key exchange, and full cert chain
        if (sslError == null && pageUrl.startsWith("https://", ignoreCase = true) && host.isNotBlank()) {
            val port = Uri.parse(pageUrl).port.let { if (it > 0) it else 443 }
            scope.launch(Dispatchers.Main) {
                val enriched = SslCertInspector.enrichWithHandshake(details, host, port)
                if (enriched != null && dialog.isShowing) {
                    details = enriched
                    bindDetails(enriched)
                }
            }
        } else if (sslError != null) {
            b.sslProtocolSection.visibility = View.GONE
        }
    }

    private fun primaryErrorLabel(code: Int): String = when (code) {
        SslError.SSL_EXPIRED -> "证书已过期"
        SslError.SSL_NOTYETVALID -> "证书尚未生效"
        SslError.SSL_IDMISMATCH -> "域名不匹配"
        SslError.SSL_UNTRUSTED -> "自签名或不受信任 CA"
        SslError.SSL_DATE_INVALID -> "日期校验失败"
        else -> "TLS 证书错误"
    }

    private fun buildWarningText(err: SslError): String = buildString {
        append("检测到以下风险，已暂停加载：\n")
        if (err.hasError(SslError.SSL_UNTRUSTED)) append("• 颁发机构不在系统受信任根证书列表中（自签名或被抓包代理替换）\n")
        if (err.hasError(SslError.SSL_EXPIRED)) append("• 服务器证书已过期\n")
        if (err.hasError(SslError.SSL_IDMISMATCH)) append("• 证书域名与当前访问域名不匹配\n")
        if (err.hasError(SslError.SSL_NOTYETVALID)) append("• 证书尚未生效，请检查手机系统时间\n")
        if (err.hasError(SslError.SSL_DATE_INVALID)) append("• 证书日期无效")
    }.trimEnd()

    private fun copyText(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "已复制 $label", Toast.LENGTH_SHORT).show()
    }
}
