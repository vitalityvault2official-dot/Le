package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

enum class DohProvider(val label: String, val endpoint: String, val shortCode: String) {
    CLOUDFLARE("Cloudflare 1.1.1.1", "https://1.1.1.1/dns-query", "CF DoH"),
    QUAD9("Quad9 9.9.9.9", "https://dns.quad9.net/dns-query", "Q9 DoH"),
    SYSTEM("System DNS", "", "Sys DNS"),
}

enum class ProxyProtocol(val label: String, val scheme: String, val javaType: Proxy.Type) {
    SOCKS5("SOCKS5", "socks5", Proxy.Type.SOCKS),
    HTTP("HTTP", "http", Proxy.Type.HTTP),
}

data class ProxySettings(
    val enabled: Boolean = false,
    val protocol: ProxyProtocol = ProxyProtocol.SOCKS5,
    val host: String = "127.0.0.1",
    val port: Int = 9050,
)

data class UserAgentProfile(
    val label: String,
    val value: String,
)

sealed class ProxyApplyResult {
    data object Cleared : ProxyApplyResult()
    data object AppliedFull : ProxyApplyResult()
    data object AppliedOkHttpOnly : ProxyApplyResult()
    data object InvalidInput : ProxyApplyResult()
}

/**
 * Manages DNS over HTTPS (Cloudflare/Quad9), custom SOCKS5/HTTP proxy routing
 * across both OkHttp and WebView (via ProxyController), VPN state detection,
 * WireGuard/Orbot intent triggers, and a consistent session User-Agent so
 * Cloudflare / reCAPTCHA challenges never loop on mismatched headers.
 */
class ProxyManager(private val context: Context) {

    companion object {
        const val PACKAGE_WIREGUARD = "com.wireguard.android"
        const val PACKAGE_ORBOT = "org.torproject.android"

        // Standard, realistic Mobile Chrome Android User-Agent kept consistent per session
        val DEFAULT_USER_AGENT = UserAgentProfile(
            label = "Chrome Android",
            value = "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        )

        val USER_AGENT_PROFILES = listOf(
            DEFAULT_USER_AGENT,
            UserAgentProfile(
                label = "Chrome Pixel",
                value = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36",
            ),
            UserAgentProfile(
                label = "Firefox Android",
                value = "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
            ),
            UserAgentProfile(
                label = "Chrome Desktop",
                value = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            ),
        )
    }

    @Volatile
    var dohProvider: DohProvider = DohProvider.CLOUDFLARE
        private set

    @Volatile
    var proxySettings: ProxySettings = ProxySettings()
        private set

    // Consistent per-session User-Agent (never randomized per request)
    @Volatile
    var currentUserAgentIndex: Int = 0
        private set

    val currentUserAgent: UserAgentProfile
        get() = USER_AGENT_PROFILES[currentUserAgentIndex % USER_AGENT_PROFILES.size]

    private val bootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .cache(null)
            .build()
    }

    @Volatile
    private var cachedClient: OkHttpClient? = null

    fun getOkHttpClient(): OkHttpClient {
        cachedClient?.let { return it }
        return synchronized(this) {
            cachedClient ?: buildClient().also { cachedClient = it }
        }
    }

    private fun buildClient(): OkHttpClient {
        val sessionUa = currentUserAgent.value
        val builder = OkHttpClient.Builder()
            .connectTimeout(14, TimeUnit.SECONDS)
            .readTimeout(22, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .cache(null) // Strictly disable disk caching
            .addNetworkInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("DNT", "1")
                    .header("Sec-GPC", "1")
                    .header("User-Agent", sessionUa)
                    .removeHeader("Cookie")
                    .build()
                chain.proceed(request)
            }

        val proxy = proxySettings
        if (proxy.enabled && proxy.host.isNotBlank() && proxy.port in 1..65535) {
            val socketAddr = InetSocketAddress.createUnresolved(proxy.host.trim(), proxy.port)
            builder.proxy(Proxy(proxy.protocol.javaType, socketAddr))
            // Keep DNS resolution delegated through the proxy / system resolver
            builder.dns(Dns.SYSTEM)
        } else {
            val doh = buildDohDns(dohProvider)
            if (doh != null) {
                builder.dns(doh)
            }
        }

        return builder.build()
    }

    private fun buildDohDns(provider: DohProvider): Dns? {
        return try {
            when (provider) {
                DohProvider.CLOUDFLARE -> DnsOverHttps.Builder()
                    .client(bootstrapClient)
                    .url("https://1.1.1.1/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(
                        InetAddress.getByName("1.1.1.1"),
                        InetAddress.getByName("1.0.0.1"),
                    )
                    .includeIPv6(false)
                    .build()

                DohProvider.QUAD9 -> DnsOverHttps.Builder()
                    .client(bootstrapClient)
                    .url("https://dns.quad9.net/dns-query".toHttpUrl())
                    .bootstrapDnsHosts(
                        InetAddress.getByName("9.9.9.9"),
                        InetAddress.getByName("149.112.112.112"),
                    )
                    .includeIPv6(false)
                    .build()

                DohProvider.SYSTEM -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun setDohProvider(provider: DohProvider) {
        synchronized(this) {
            dohProvider = provider
            cachedClient = null
        }
    }

    /** Manually rotates the session User-Agent profile (never called automatically per request). */
    fun rotateUserAgent(): UserAgentProfile {
        synchronized(this) {
            currentUserAgentIndex = (currentUserAgentIndex + 1) % USER_AGENT_PROFILES.size
            cachedClient = null
            return currentUserAgent
        }
    }

    fun applyProxy(
        protocol: ProxyProtocol,
        host: String,
        portText: String,
        onComplete: (ProxyApplyResult) -> Unit = {},
    ): ProxyApplyResult {
        val trimmedHost = host.trim()
        val parsedPort = portText.trim().toIntOrNull()
        if (trimmedHost.isEmpty() || parsedPort == null || parsedPort !in 1..65535) {
            onComplete(ProxyApplyResult.InvalidInput)
            return ProxyApplyResult.InvalidInput
        }

        synchronized(this) {
            proxySettings = ProxySettings(
                enabled = true,
                protocol = protocol,
                host = trimmedHost,
                port = parsedPort,
            )
            cachedClient = null
        }

        return if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            val proxyRule = "${protocol.scheme}://$trimmedHost:$parsedPort"
            val config = ProxyConfig.Builder()
                .addProxyRule(proxyRule)
                .addBypassRule("<-loopback>")
                .build()
            val directExecutor = Executor { command -> command.run() }
            try {
                ProxyController.getInstance().setProxyOverride(config, directExecutor) {
                    onComplete(ProxyApplyResult.AppliedFull)
                }
                ProxyApplyResult.AppliedFull
            } catch (_: Exception) {
                onComplete(ProxyApplyResult.AppliedOkHttpOnly)
                ProxyApplyResult.AppliedOkHttpOnly
            }
        } else {
            onComplete(ProxyApplyResult.AppliedOkHttpOnly)
            ProxyApplyResult.AppliedOkHttpOnly
        }
    }

    fun clearProxy(onComplete: (ProxyApplyResult) -> Unit = {}) {
        synchronized(this) {
            proxySettings = proxySettings.copy(enabled = false)
            cachedClient = null
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            val directExecutor = Executor { command -> command.run() }
            try {
                ProxyController.getInstance().clearProxyOverride(directExecutor) {
                    onComplete(ProxyApplyResult.Cleared)
                }
            } catch (_: Exception) {
                onComplete(ProxyApplyResult.Cleared)
            }
        } else {
            onComplete(ProxyApplyResult.Cleared)
        }
    }

    fun isVpnActive(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        return try {
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (_: Exception) {
            false
        }
    }

    fun isPackageInstalled(packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun launchApp(packageName: String): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openOrbotInstallPage(): Boolean {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("market://details?id=$PACKAGE_ORBOT"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE_ORBOT"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(marketIntent)
            true
        } catch (_: Exception) {
            try {
                context.startActivity(webIntent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun isLocalTorSocksReachable(
        host: String = "127.0.0.1",
        port: Int = 9050,
        timeoutMs: Int = 450,
    ): Boolean {
        return try {
            java.net.Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Resets cached OkHttp client on session wipe while keeping a valid standard Chrome UA. */
    fun wipeSession() {
        synchronized(this) {
            currentUserAgentIndex = 0
            cachedClient = null
        }
    }
}
