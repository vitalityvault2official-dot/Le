package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Hardened zero-trace WebViewClient enforcing:
 * - Embedded Ad & Tracker blocking inside shouldInterceptRequest
 * - Passive open media & document link sniffing
 * - DNT: 1 / Sec-GPC: 1 privacy headers on top-level requests
 * - Strict SSL error cancellation
 * - Full RAM/cookie/storage wipe helper
 */
class PrivacyWebViewClient(
    private val isAdBlockEnabled: () -> Boolean,
    private val mediaSniffer: MediaSniffer,
    private val onBlockedIncrement: () -> Unit,
    private val onPageStartedCallback: (url: String) -> Unit,
    private val onPageFinishedCallback: (url: String, title: String) -> Unit,
    private val onInternalNavigation: (url: String) -> Boolean,
    private val onSslWarning: (host: String) -> Unit,
) : WebViewClient() {

    private val emptyBlockedBytes = ByteArray(0)

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse? {
        val url = request?.url?.toString() ?: return null

        // Block known ad/analytics/tracking domains and tracker paths
        if (isAdBlockEnabled() && AdBlockEngine.isBlocked(url)) {
            AdBlockEngine.recordBlocked()
            onBlockedIncrement()
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                204,
                "Blocked by Cinder",
                mapOf("X-Cinder-Blocked" to "1"),
                ByteArrayInputStream(emptyBlockedBytes),
            )
        }

        // Pass allowed requests to MediaSniffer asynchronously (non-blocking)
        if (url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        ) {
            mediaSniffer.inspectUrl(url)
        }

        return super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView?,
        request: WebResourceRequest?,
    ): Boolean {
        val uri = request?.url ?: return false
        val url = uri.toString()

        if (url.startsWith("cinder://")) {
            return onInternalNavigation(url)
        }

        val scheme = uri.scheme?.lowercase() ?: return true
        // Disallow file:, content:, or arbitrary intent:// escapes from web content
        if (scheme != "http" && scheme != "https" && scheme != "about") {
            return true
        }

        // Attach zero-trace privacy headers on main-frame navigations
        if (request.isForMainFrame && view != null && scheme.startsWith("http")) {
            view.loadUrl(url, privacyHeaders())
            return true
        }
        return false
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        if (!url.isNullOrBlank()) {
            onPageStartedCallback(url)
        }
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        val safeUrl = url.orEmpty()
        val safeTitle = view?.title.orEmpty()
        onPageFinishedCallback(safeUrl, safeTitle)

        // Inspect open DOM for document & <video>/<source> media links
        if (view != null &&
            (safeUrl.startsWith("http://", ignoreCase = true) ||
                safeUrl.startsWith("https://", ignoreCase = true))
        ) {
            view.evaluateJavascript(MediaSniffer.DOM_SCAN_SCRIPT) { jsonResult ->
                if (jsonResult.isNullOrBlank() || jsonResult == "null") return@evaluateJavascript
                try {
                    val array = JSONArray(jsonResult)
                    for (i in 0 until array.length()) {
                        val candidate = array.optString(i)
                        if (candidate.isNotBlank()) {
                            mediaSniffer.inspectUrl(candidate)
                        }
                    }
                } catch (_: Exception) {
                    // Ignore malformed DOM results
                }
            }
        }
    }

    override fun onReceivedSslError(
        view: WebView?,
        handler: SslErrorHandler?,
        error: SslError?,
    ) {
        handler?.cancel()
        val host = error?.url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
            ?: "remote host"
        onSslWarning(host)
    }

    companion object {
        fun privacyHeaders(): Map<String, String> = mapOf(
            "DNT" to "1",
            "Sec-GPC" to "1",
            "Save-Data" to "on",
        )

        /**
         * Configures a WebView for zero-trace ephemeral browsing:
         * no cookies, no disk cache, no history/form data, no geolocation,
         * strict mixed content blocking, and generic rotated User-Agent.
         */
        @SuppressLint("SetJavaScriptEnabled")
        fun configureZeroTraceWebView(
            webView: WebView,
            userAgent: String,
            javaScriptEnabled: Boolean,
        ) {
            webView.settings.apply {
                this.javaScriptEnabled = javaScriptEnabled
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)

                // Zero-trace persistence locks
                cacheMode = WebSettings.LOAD_NO_CACHE
                domStorageEnabled = false
                databaseEnabled = false
                setGeolocationEnabled(false)
                @Suppress("DEPRECATION")
                saveFormData = false
                @Suppress("DEPRECATION")
                savePassword = false

                // Sandboxed access locks
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false

                // Viewport & security defaults
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = true
                userAgentString = userAgent

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    safeBrowsingEnabled = true
                }
            }

            // Disable all first-party and third-party cookies
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(false)
            cookieManager.setAcceptThirdPartyCookies(webView, false)
            cookieManager.removeAllCookies(null)
            cookieManager.flush()

            // Remove Android accessibility/autofill hints where applicable
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                webView.importantForAutofill = WebView.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }

        /**
         * Immediately destroys all WebView RAM cache, cookies, WebStorage,
         * history, SSL preferences, and residual app_webview cache directories.
         */
        fun wipeWebViewSession(webView: WebView?, context: Context) {
            try {
                webView?.apply {
                    stopLoading()
                    clearCache(true)
                    clearFormData()
                    clearHistory()
                    clearSslPreferences()
                    clearMatches()
                    loadUrl("about:blank")
                }
            } catch (_: Exception) {
                // Safe guard against detached WebView states
            }

            try {
                val cookieManager = CookieManager.getInstance()
                cookieManager.removeAllCookies(null)
                cookieManager.removeSessionCookies(null)
                cookieManager.flush()
            } catch (_: Exception) {
                // Ignore
            }

            try {
                WebStorage.getInstance().deleteAllData()
            } catch (_: Exception) {
                // Ignore
            }

            // Scrub residual on-disk WebView caches strictly within app private dir
            val dirsToClean = listOf(
                context.cacheDir,
                File(context.applicationInfo.dataDir, "app_webview/Cache"),
                File(context.applicationInfo.dataDir, "app_webview/Code Cache"),
                File(context.applicationInfo.dataDir, "app_webview/Local Storage"),
                File(context.applicationInfo.dataDir, "app_webview/Session Storage"),
            )
            dirsToClean.forEach { dir ->
                runCatching {
                    if (dir.exists()) {
                        dir.deleteRecursively()
                    }
                }
            }
        }
    }
}
