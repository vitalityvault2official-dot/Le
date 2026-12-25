package com.example

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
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
import java.util.Locale

/**
 * Hardened session-scoped privacy WebViewClient supporting:
 * - Native deep linking (intent://, tg://, whatsapp://, mailto:, tel:, Instagram,
 *   Facebook, Telegram, YouTube) with graceful WebView fallback
 * - Ad & tracker blocking inside shouldInterceptRequest (without blocking CAPTCHAs)
 * - Passive open media & document link sniffing
 * - Consistent session cookies & DOM storage so Cloudflare/reCAPTCHA pass cleanly
 *   (wiped completely on Burn Session or app exit)
 * - Automatic Safe / Reader Mode DOM cleaning injection when toggled ON
 * - Strict SSL error cancellation
 */
class PrivacyWebViewClient(
    private val context: Context,
    private val isAdBlockEnabled: () -> Boolean,
    private val isSafeModeEnabled: () -> Boolean,
    private val isScriptGuardEnabled: () -> Boolean,
    private val isTorModeActive: () -> Boolean,
    private val isSiteWhitelisted: (host: String) -> Boolean,
    private val mediaSniffer: MediaSniffer,
    private val onBlockedIncrement: () -> Unit,
    private val onScriptBlockedIncrement: () -> Unit,
    private val onPageStartedCallback: (url: String) -> Unit,
    private val onPageFinishedCallback: (url: String, title: String) -> Unit,
    private val onInternalNavigation: (url: String) -> Boolean,
    private val onExternalAppLaunched: (label: String) -> Unit,
    private val onBlockedRedirect: (label: String) -> Unit,
    private val onSslWarning: (host: String) -> Unit,
) : WebViewClient() {

    private val emptyBlockedBytes = ByteArray(0)

    // Guard against re-firing failed native app intents when falling back in WebView
    @Volatile
    private var lastFallbackUrl: String? = null

    @Volatile
    private var activePageHost: String = ""

    // Updated on Main thread (onPageStarted / onReceivedTitle / onPageFinished) and read safely on IO thread
    @Volatile
    private var currentPageTitle: String = ""

    fun updatePageTitle(title: String?) {
        if (!title.isNullOrBlank()) {
            currentPageTitle = title.trim()
        }
    }

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse? {
        val url = request?.url?.toString() ?: return null

        // Block known ad/analytics/tracking domains (never blocks reCAPTCHA/Turnstile/hCaptcha)
        if (isAdBlockEnabled() && AdBlockEngine.isBlocked(url)) {
            AdBlockEngine.recordBlocked()
            onBlockedIncrement()
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                204,
                "Blocked by D Browser",
                mapOf("X-Cinder-Blocked" to "1"),
                ByteArrayInputStream(emptyBlockedBytes),
            )
        }

        // Anti-Script / Anti-Exploit Shield ("Safest Mode")
        val guardActive = isScriptGuardEnabled() && !isSiteWhitelisted(activePageHost)
        if (guardActive) {
            val secDest = request.requestHeaders?.get("Sec-Fetch-Dest")
            val acceptHeader = request.requestHeaders?.get("Accept")
            val isScriptOrExploit = AdBlockEngine.isSuspiciousScriptOrExecutable(
                url = url,
                secFetchDest = secDest,
                acceptHeader = acceptHeader,
            )
            if (isScriptOrExploit && (!request.isForMainFrame || AdBlockEngine.isCryptoMiner(url))) {
                onScriptBlockedIncrement()
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    204,
                    "Blocked by Safest Mode",
                    mapOf("X-Cinder-ScriptGuard" to "1"),
                    ByteArrayInputStream(emptyBlockedBytes),
                )
            }
        }

        // Pass allowed requests to MediaSniffer asynchronously (non-blocking) with active pageTitle
        if (url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        ) {
            mediaSniffer.inspectUrl(rawUrl = url, pageTitle = currentPageTitle)
        }

        return super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView?,
        request: WebResourceRequest?,
    ): Boolean {
        val uri = request?.url ?: return false
        val url = uri.toString()

        // 1. Handle internal Cinder browser commands (home, search-more pagination, etc.)
        if (url.startsWith("cinder://")) {
            return onInternalNavigation(url)
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return true
        val torActive = isTorModeActive()
        val guardActive = torActive || (isScriptGuardEnabled() && !isSiteWhitelisted(activePageHost))

        // 2. Block intent:// URIs in Tor Shield / Safest Mode; otherwise handle with fallback
        if (scheme == "intent") {
            if (guardActive) {
                onBlockedRedirect("Blocked intent:// redirect in Safest / Tor Shield mode")
                return true
            }
            return handleIntentUri(view, url)
        }

        // 3. Handle direct native schemes (tg://, whatsapp://, mailto:, tel:)
        if (scheme in EXTERNAL_SCHEMES) {
            if (torActive) {
                onBlockedRedirect("Blocked external $scheme:// app launch in Tor Shield mode")
                return true
            }
            val launched = launchExternalIntent(uri, preferredPackages = emptyList(), label = scheme.uppercase(Locale.ROOT))
            if (!launched) {
                onExternalAppLaunched("No app found to handle $scheme:// link")
            }
            return true
        }

        // 4. Disallow unsafe local/script schemes from untrusted web pages
        if (scheme != "http" && scheme != "https" && scheme != "about") {
            return true
        }

        val targetHost = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: ""
        if (torActive && request.isForMainFrame && !request.hasGesture()) {
            val prevHost = activePageHost
            if (prevHost.isNotEmpty() && !isSameSiteHost(prevHost, targetHost)) {
                onBlockedRedirect("Blocked automatic redirect to $targetHost in Tor Shield mode")
                return true
            }
        }

        // 5. Deep-link known social/video domains into installed native apps (disabled in Tor Shield mode)
        if (!torActive && request.isForMainFrame && scheme.startsWith("http") && url != lastFallbackUrl) {
            val currentHost = view?.url?.let {
                runCatching { Uri.parse(it).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull()
            }.orEmpty()

            val targetApp = matchExternalAppDomain(targetHost)
            // Avoid hijacking internal sub-navigation inside the same web app if user fell back to WebView
            val isSameAppNavigation = targetApp != null && matchExternalAppDomain(currentHost)?.label == targetApp.label
            if (targetApp != null && !isSameAppNavigation) {
                val launched = launchExternalIntent(
                    uri = uri,
                    preferredPackages = targetApp.packages,
                    label = targetApp.label,
                )
                if (launched) {
                    return true
                }
                // App not installed: record fallback and let WebView load the URL normally
                lastFallbackUrl = url
                return false
            }
        }

        if (request.isForMainFrame && targetHost.isNotEmpty()) {
            activePageHost = targetHost
        }

        // IMPORTANT: Return false for normal HTTP/HTTPS navigations so cookies, Referer,
        // POST callbacks, and Cloudflare/reCAPTCHA redirects complete without looping!
        if (url == lastFallbackUrl) {
            lastFallbackUrl = null
        }
        return false
    }

    private fun handleIntentUri(view: WebView?, intentUrl: String): Boolean {
        return try {
            val parsed = Intent.parseUri(intentUrl, Intent.URI_INTENT_SCHEME)
            parsed.addCategory(Intent.CATEGORY_BROWSABLE)
            parsed.component = null
            parsed.selector = null
            parsed.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // Prevent routing back into our own browser package
            if (parsed.`package` == context.packageName) {
                return false
            }

            if (parsed.resolveActivity(context.packageManager) != null) {
                context.startActivity(parsed)
                onExternalAppLaunched("Opened link in external app")
                true
            } else {
                val fallback = parsed.getStringExtra("browser_fallback_url")
                if (!fallback.isNullOrBlank() &&
                    (fallback.startsWith("http://", ignoreCase = true) ||
                        fallback.startsWith("https://", ignoreCase = true))
                ) {
                    lastFallbackUrl = fallback
                    view?.loadUrl(fallback)
                }
                true
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun launchExternalIntent(
        uri: Uri,
        preferredPackages: List<String>,
        label: String,
    ): Boolean {
        // First try preferred native packages explicitly (avoids chooser resolving to browsers)
        for (pkg in preferredPackages) {
            if (pkg == context.packageName) continue
            try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage(pkg)
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (intent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(intent)
                    onExternalAppLaunched("Opened in $label")
                    return true
                }
            } catch (_: ActivityNotFoundException) {
                // Try next package
            } catch (_: Exception) {
                // Try next package
            }
        }

        // For non-HTTP schemes (tg:, whatsapp:, mailto:, tel:), allow general system resolution
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val resolved = intent.resolveActivity(context.packageManager)
                if (resolved != null && resolved.packageName != context.packageName) {
                    context.startActivity(intent)
                    onExternalAppLaunched("Opened in $label")
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
        }

        return false
    }

    private fun isSameSiteHost(hostA: String, hostB: String): Boolean {
        if (hostA.isEmpty() || hostB.isEmpty()) return true
        val a = hostA.removePrefix("www.")
        val b = hostB.removePrefix("www.")
        return a == b || a.endsWith(".$b") || b.endsWith(".$a")
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        currentPageTitle = ""
        if (!url.isNullOrBlank()) {
            val parsedHost = runCatching {
                Uri.parse(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.")
            }.getOrNull().orEmpty()
            if (parsedHost.isNotEmpty() && parsedHost != "cinder.local") {
                activePageHost = parsedHost
            } else if (url == "about:blank" || parsedHost == "cinder.local") {
                activePageHost = ""
            }
            onPageStartedCallback(url)
        }
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        val safeUrl = url.orEmpty()
        val safeTitle = view?.title.orEmpty()
        if (safeTitle.isNotBlank()) {
            currentPageTitle = safeTitle
        }
        onPageFinishedCallback(safeUrl, safeTitle)

        if (view != null &&
            (safeUrl.startsWith("http://", ignoreCase = true) ||
                safeUrl.startsWith("https://", ignoreCase = true)) &&
            !safeUrl.startsWith("https://cinder.local")
        ) {
            // 1. Passive DOM scan for open media & document links with human-readable HTML attributes
            view.evaluateJavascript(MediaSniffer.DOM_SCAN_SCRIPT) { jsonResult ->
                if (jsonResult.isNullOrBlank() || jsonResult == "null") return@evaluateJavascript
                try {
                    val array = JSONArray(jsonResult)
                    for (i in 0 until array.length()) {
                        val entry = array.optJSONObject(i)
                        if (entry != null) {
                            val candidate = entry.optString("url")
                            val domLabel = entry.optString("label")
                            val domPageTitle = entry.optString("pageTitle").ifBlank { safeTitle }
                            if (candidate.isNotBlank()) {
                                mediaSniffer.inspectUrl(
                                    rawUrl = candidate,
                                    domLabel = domLabel,
                                    pageTitle = domPageTitle,
                                )
                            }
                        } else {
                            val candidate = array.optString(i)
                            if (candidate.isNotBlank()) {
                                mediaSniffer.inspectUrl(rawUrl = candidate, pageTitle = safeTitle)
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Ignore malformed DOM results
                }
            }

            // 2. Automatically inject Safe / Reader Mode DOM cleaner if toggled ON
            if (isSafeModeEnabled()) {
                view.evaluateJavascript(SafeModeScripts.CLEANER_JS, null)
            }
        }
    }

    override fun onReceivedSslError(
        view: WebView?,
        handler: SslErrorHandler?,
        error: SslError?,
    ) {
        handler?.cancel()
        val host = error?.url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
            ?: "remote host"
        onSslWarning(host)
    }

    companion object {
        private val EXTERNAL_SCHEMES = setOf("tg", "whatsapp", "mailto", "tel")

        private data class ExternalAppRule(
            val label: String,
            val domains: Set<String>,
            val packages: List<String>,
        )

        private val EXTERNAL_APP_RULES = listOf(
            ExternalAppRule(
                label = "Instagram",
                domains = setOf("instagram.com", "instagr.am"),
                packages = listOf("com.instagram.android"),
            ),
            ExternalAppRule(
                label = "Facebook",
                domains = setOf("facebook.com", "fb.com", "m.facebook.com", "fb.watch"),
                packages = listOf("com.facebook.katana", "com.facebook.lite"),
            ),
            ExternalAppRule(
                label = "Telegram",
                domains = setOf("t.me", "telegram.me", "telegram.org"),
                packages = listOf("org.telegram.messenger"),
            ),
            ExternalAppRule(
                label = "YouTube",
                domains = setOf("youtube.com", "youtu.be", "m.youtube.com"),
                packages = listOf("com.google.android.youtube"),
            ),
        )

        private fun matchExternalAppDomain(host: String): ExternalAppRule? {
            if (host.isEmpty()) return null
            for (rule in EXTERNAL_APP_RULES) {
                for (domain in rule.domains) {
                    if (host == domain || host.endsWith(".$domain")) {
                        return rule
                    }
                }
            }
            return null
        }

        fun privacyHeaders(): Map<String, String> = mapOf(
            "DNT" to "1",
            "Sec-GPC" to "1",
        )

        /**
         * Configures a hardened session-scoped WebView:
         * - Enables JS, DOM storage, and session/third-party cookies strictly in-session
         *   so Cloudflare Turnstile, reCAPTCHA, and hCaptcha succeed without infinite loops
         * - Blocks disk caching, form saving, geolocation, file access, and popups
         * - Uses a single consistent standard Mobile Chrome UA per session
         * - All cookies/storage/cache are scrubbed completely on Burn Session or app exit
         */
        @SuppressLint("SetJavaScriptEnabled")
        fun configureZeroTraceWebView(
            webView: WebView,
            userAgent: String,
            javaScriptEnabled: Boolean = true,
            scriptGuardActive: Boolean = false,
        ) {
            webView.settings.apply {
                this.javaScriptEnabled = if (scriptGuardActive) false else javaScriptEnabled
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)

                // Session-friendly anti-bot compatibility (wiped on Burn / onDestroy)
                domStorageEnabled = !scriptGuardActive
                databaseEnabled = !scriptGuardActive

                // No disk cache / no saved forms / no geolocation
                cacheMode = WebSettings.LOAD_NO_CACHE
                setGeolocationEnabled(false)
                @Suppress("DEPRECATION")
                saveFormData = false
                @Suppress("DEPRECATION")
                savePassword = false

                // Sandboxed file/content locks
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false

                // Standard modern browser rendering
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

            // Allow session cookies (including third-party CAPTCHA iframes) during active browsing;
            // wipe them completely on Burn Session or app exit (onDestroy).
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, !scriptGuardActive)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                webView.importantForAutofill = WebView.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
        }

        @SuppressLint("SetJavaScriptEnabled")
        fun applyScriptGuardSettings(
            webView: WebView,
            scriptGuardActive: Boolean,
            userJavaScriptEnabled: Boolean,
        ) {
            webView.settings.apply {
                javaScriptEnabled = if (scriptGuardActive) false else userJavaScriptEnabled
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                domStorageEnabled = !scriptGuardActive
                databaseEnabled = !scriptGuardActive
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, !scriptGuardActive)
        }

        /**
         * Immediately destroys all WebView RAM cache, session cookies, WebStorage,
         * IndexedDB, history, SSL preferences, and residual app_webview directories.
         *
         * When [initializeWebViewIfNeeded] is false (e.g., cold launch before any page
         * is opened), residual storage files are scrubbed directly on disk without booting
         * Chromium's AwBrowserProcess on the Home screen.
         */
        fun wipeWebViewSession(
            webView: WebView?,
            context: Context,
            initializeWebViewIfNeeded: Boolean = true,
        ) {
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

            if (initializeWebViewIfNeeded || webView != null) {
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
            }

            // Never delete cacheDir or cacheDir/WebView itself — Chromium's AwBrowserProcess
            // requires cache/WebView to remain a valid directory for Crashpad/minidump startup.
            clearCachePreservingWebView(context)

            val dataDir = context.applicationInfo.dataDir
            val storageTargetsToClean = listOf(
                File(dataDir, "app_webview/Cache"),
                File(dataDir, "app_webview/Code Cache"),
                File(dataDir, "app_webview/Local Storage"),
                File(dataDir, "app_webview/Session Storage"),
                File(dataDir, "app_webview/IndexedDB"),
                File(dataDir, "app_webview/Cookies"),
                File(dataDir, "app_webview/Cookies-journal"),
                File(dataDir, "app_webview/Default/Cookies"),
                File(dataDir, "app_webview/Default/Cookies-journal"),
                File(dataDir, "app_webview/Default/Local Storage"),
                File(dataDir, "app_webview/Default/Session Storage"),
                File(dataDir, "app_webview/Default/IndexedDB"),
            )
            storageTargetsToClean.forEach { target ->
                runCatching {
                    if (target.exists()) {
                        target.deleteRecursively()
                    }
                }
            }
        }

        /**
         * Safely clears app cache files without deleting `cacheDir` itself or Chromium's
         * `cacheDir/WebView` directory structure (which causes AwBrowserProcess startup crashes).
         */
        fun clearCachePreservingWebView(context: Context) {
            runCatching {
                val cacheRoot = context.cacheDir
                if (!cacheRoot.exists()) {
                    cacheRoot.mkdirs()
                }
                cacheRoot.listFiles()?.forEach { child ->
                    if (child.name == "WebView" || child.name == "webview") {
                        // Clean only WebView's HTTP/Code cache children, leaving Crashpad/internal dirs intact
                        listOf("Default/HTTP Cache", "Default/Code Cache", "HTTP Cache", "Code Cache")
                            .forEach { sub ->
                                val subDir = File(child, sub)
                                if (subDir.exists()) {
                                    subDir.listFiles()?.forEach { it.deleteRecursively() }
                                }
                            }
                    } else {
                        child.deleteRecursively()
                    }
                }
                val webViewCacheDir = File(cacheRoot, "WebView")
                if (!webViewCacheDir.exists()) {
                    webViewCacheDir.mkdirs()
                }
            }
        }
    }
}
