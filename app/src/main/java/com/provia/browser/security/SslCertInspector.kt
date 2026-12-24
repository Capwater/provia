package com.provia.browser.security

import android.net.http.SslCertificate
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class SslDetails(
    val host: String,
    val subjectCn: String,
    val issuerCn: String,
    val sanList: List<String>,
    val validFrom: Date?,
    val validTo: Date?,
    val remainingDays: Long?,
    val publicKeyInfo: String,
    val sigAlg: String,
    val serialHex: String,
    val sha256Fingerprint: String,
    val pem: String,
    val tlsVersion: String? = null,
    val cipherName: String? = null,
    val keyExchange: String? = null,
    val chain: List<Pair<String, String>> = emptyList()
)

object SslCertInspector {
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    fun formatDate(date: Date?): String = date?.let { dateFmt.format(it) } ?: "未知"

    /**
     * Extract X509Certificate from WebView.getCertificate(), supporting both:
     * - API 29+ (`cert.x509Certificate`)
     * - API 26–28 (`SslCertificate.saveState()` fallback for Realme X)
     */
    @Suppress("DEPRECATION")
    fun extractX509(cert: SslCertificate?): X509Certificate? {
        if (cert == null) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cert.x509Certificate?.let { return it }
        }
        return runCatching {
            val bundle = SslCertificate.saveState(cert)
            val bytes = bundle.getByteArray("x509-certificate") ?: return null
            val factory = CertificateFactory.getInstance("X.509")
            factory.generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
        }.getOrNull()
    }

    fun fromWebViewCert(host: String, sslCert: SslCertificate?): SslDetails? {
        if (sslCert == null) return null
        val x509 = extractX509(sslCert)
        val validFrom = x509?.notBefore ?: sslCert.validNotBeforeDate
        val validTo = x509?.notAfter ?: sslCert.validNotAfterDate
        val remaining = validTo?.let {
            TimeUnit.MILLISECONDS.toDays(it.time - System.currentTimeMillis())
        }
        val subjectCn = sslCert.issuedTo?.cName?.takeIf { it.isNotBlank() }
            ?: x509?.subjectX500Principal?.name ?: host
        val issuerCn = sslCert.issuedBy?.cName?.takeIf { it.isNotBlank() }
            ?: sslCert.issuedBy?.oName?.takeIf { it.isNotBlank() }
            ?: x509?.issuerX500Principal?.name ?: "未知颁发机构"

        val sans = x509?.let { extractSans(it) }.orEmpty()
        val pkInfo = x509?.publicKey?.let { pk ->
            "${pk.algorithm} (${pk.encoded.size * 8} bits approx.)"
        } ?: "未知"
        val sigAlg = x509?.sigAlgName ?: "未知"
        val serial = x509?.serialNumber?.toString(16)?.uppercase(Locale.US)
            ?.chunked(2)?.joinToString(":") ?: "未知"
        val sha256 = x509?.encoded?.let { sha256Colon(it) } ?: "不可用"
        val pem = x509?.encoded?.let { toPem(it) } ?: ""

        return SslDetails(
            host = host,
            subjectCn = subjectCn,
            issuerCn = issuerCn,
            sanList = sans,
            validFrom = validFrom,
            validTo = validTo,
            remainingDays = remaining,
            publicKeyInfo = pkInfo,
            sigAlg = sigAlg,
            serialHex = serial,
            sha256Fingerprint = sha256,
            pem = pem
        )
    }

    /**
     * Performs a lightweight TLS handshake on IO thread to fetch:
     * - Protocol version (e.g. TLS 1.3 / TLS 1.2)
     * - Cipher name & key exchange mechanism
     * - Complete certificate chain (Leaf -> Intermediate CA -> Root CA)
     */
    suspend fun enrichWithHandshake(base: SslDetails?, host: String, port: Int = 443): SslDetails? =
        withContext(Dispatchers.IO) {
            runCatching {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (factory.createSocket(host, port) as SSLSocket).use { socket ->
                    socket.soTimeout = 5000
                    val params = socket.sslParameters
                    params.serverNames = listOf(SNIHostName(host))
                    socket.sslParameters = params
                    socket.startHandshake()

                    val session = socket.session
                    val rawProto = session.protocol ?: "TLS"
                    val prettyProto = rawProto.replace("TLSv", "TLS ")
                    val rawSuite = session.cipherSuite ?: ""
                    val (cipher, kex) = parseCipherSuite(rawProto, rawSuite)

                    val peerCerts = session.peerCertificates.filterIsInstance<X509Certificate>()
                    val chainList = peerCerts.mapIndexed { idx, c ->
                        val cn = extractCn(c.subjectX500Principal.name)
                        val role = when {
                            idx == 0 -> "叶证书 · 网站服务器"
                            idx == peerCerts.lastIndex && c.subjectX500Principal == c.issuerX500Principal ->
                                "根证书（系统受信任）"
                            else -> "中间 CA"
                        }
                        cn to role
                    }

                    val current = base ?: peerCerts.firstOrNull()?.let { leaf ->
                        fromX509(host, leaf)
                    }
                    current?.copy(
                        tlsVersion = prettyProto,
                        cipherName = cipher,
                        keyExchange = kex,
                        chain = chainList
                    )
                }
            }.getOrElse { base }
        }

    private fun fromX509(host: String, x509: X509Certificate): SslDetails {
        val remaining = TimeUnit.MILLISECONDS.toDays(x509.notAfter.time - System.currentTimeMillis())
        return SslDetails(
            host = host,
            subjectCn = extractCn(x509.subjectX500Principal.name),
            issuerCn = extractCn(x509.issuerX500Principal.name),
            sanList = extractSans(x509),
            validFrom = x509.notBefore,
            validTo = x509.notAfter,
            remainingDays = remaining,
            publicKeyInfo = x509.publicKey.algorithm,
            sigAlg = x509.sigAlgName,
            serialHex = x509.serialNumber.toString(16).uppercase(Locale.US).chunked(2).joinToString(":"),
            sha256Fingerprint = sha256Colon(x509.encoded),
            pem = toPem(x509.encoded)
        )
    }

    private fun parseCipherSuite(protocol: String, suite: String): Pair<String, String> {
        if (protocol.contains("1.3")) {
            val cipher = suite.removePrefix("TLS_")
                .replace("_SHA384", "")
                .replace("_SHA256", "")
            // Standard Java SSLSession does not expose the negotiated TLS 1.3 named group directly
            return cipher.ifBlank { suite } to "ECDHE (TLS 1.3)"
        }
        val parts = suite.split("_WITH_")
        return if (parts.size == 2) {
            val kex = parts[0].removePrefix("TLS_").removePrefix("SSL_")
            val cipher = parts[1].replace("_SHA384", "").replace("_SHA256", "").replace("_SHA", "")
            cipher to kex
        } else {
            suite to "ECDHE"
        }
    }

    private fun extractSans(cert: X509Certificate): List<String> = runCatching {
        cert.subjectAlternativeNames
            ?.filter { it.size >= 2 && (it[0] == 2 || it[0] == 7) }
            ?.mapNotNull { it[1]?.toString() }
            ?: emptyList()
    }.getOrDefault(emptyList())

    private fun extractCn(dn: String): String =
        dn.split(',')
            .map { it.trim() }
            .firstOrNull { it.startsWith("CN=", ignoreCase = true) }
            ?.substring(3)
            ?: dn

    private fun sha256Colon(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }

    private fun toPem(der: ByteArray): String {
        val b64 = Base64.encodeToString(der, Base64.NO_WRAP).chunked(64).joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----"
    }
}
