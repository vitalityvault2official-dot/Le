package com.example

import android.app.Application
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

enum class RouteStatus {
    DIRECT,
    PROXY,
    VPN,
    PROXY_AND_VPN,
}

data class BrowserUiState(
    val isHomeVisible: Boolean = true,
    val addressText: String = "",
    val currentUrl: String = MetaSearchEngine.INTERNAL_HOME_URL,
    val pageTitle: String = "Cinder",
    val isLoading: Boolean = false,
    val loadProgress: Float = 0f,
    val isSecureHttps: Boolean = true,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isJavaScriptEnabled: Boolean = true,
    val blockedCount: Long = 0L,
    val dohProvider: DohProvider = DohProvider.CLOUDFLARE,
    val proxySettings: ProxySettings = ProxySettings(),
    val isVpnActive: Boolean = false,
    val userAgentLabel: String = "",
    val userAgentValue: String = "",
    val isWireGuardInstalled: Boolean = false,
    val isOrbotInstalled: Boolean = false,
    val showMediaSheet: Boolean = false,
    val showNetworkDrawer: Boolean = false,
    val isBurning: Boolean = false,
    val isSearching: Boolean = false,
    val burnCount: Int = 0,
) {
    val routeStatus: RouteStatus
        get() = when {
            proxySettings.enabled && isVpnActive -> RouteStatus.PROXY_AND_VPN
            proxySettings.enabled -> RouteStatus.PROXY
            isVpnActive -> RouteStatus.VPN
            else -> RouteStatus.DIRECT
        }

    val routeBadge: String
        get() = when (routeStatus) {
            RouteStatus.PROXY_AND_VPN -> "VPN + ${proxySettings.protocol.label}"
            RouteStatus.PROXY -> "${proxySettings.protocol.label} ${proxySettings.host}:${proxySettings.port}"
            RouteStatus.VPN -> "VPN + ${dohProvider.shortCode}"
            RouteStatus.DIRECT -> dohProvider.shortCode
        }
}

sealed class BrowserCommand {
    data class LoadUrl(val url: String, val headers: Map<String, String>) : BrowserCommand()
    data class LoadHtml(val baseUrl: String, val html: String) : BrowserCommand()
    data object GoBack : BrowserCommand()
    data object GoForward : BrowserCommand()
    data object Reload : BrowserCommand()
    data object StopLoading : BrowserCommand()
    data class UpdateUserAgent(val userAgent: String) : BrowserCommand()
    data class UpdateJavaScript(val enabled: Boolean) : BrowserCommand()
    data object WipeWebView : BrowserCommand()
}

/**
 * Ephemeral in-memory ViewModel for Cinder.
 * Strictly persists zero browsing history, queries, cookies, or preferences to disk.
 */
class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    val proxyManager = ProxyManager(application.applicationContext)
    val metaSearchEngine = MetaSearchEngine(proxyManager)
    val mediaSniffer = MediaSniffer(application.applicationContext, proxyManager, viewModelScope)

    private val _uiState = MutableStateFlow(
        BrowserUiState(
            userAgentLabel = proxyManager.currentUserAgent.label,
            userAgentValue = proxyManager.currentUserAgent.value,
            isVpnActive = proxyManager.isVpnActive(),
            isWireGuardInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_WIREGUARD),
            isOrbotInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_ORBOT),
        ),
    )
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    val detectedMedia: StateFlow<List<DetectedMediaItem>> = mediaSniffer.items

    private val _commands = MutableSharedFlow<BrowserCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<BrowserCommand> = _commands.asSharedFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var activeWebView: WebView? = null

    fun attachWebView(webView: WebView?) {
        activeWebView = webView
    }

    fun refreshNetworkAndCompanionStatus() {
        _uiState.update { state ->
            state.copy(
                isVpnActive = proxyManager.isVpnActive(),
                isWireGuardInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_WIREGUARD),
                isOrbotInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_ORBOT),
            )
        }
    }

    fun onAddressTextChanged(value: String) {
        _uiState.update { it.copy(addressText = value) }
    }

    fun submitInput(rawInput: String) {
        refreshNetworkAndCompanionStatus()
        when (val target = MetaSearchEngine.resolveInput(rawInput)) {
            NavigationTarget.Home -> goHome()
            is NavigationTarget.DirectUrl -> navigateToUrl(target.url)
            is NavigationTarget.SearchQuery -> runMetaSearch(target.query)
        }
    }

    fun goHome() {
        _commands.tryEmit(BrowserCommand.StopLoading)
        _uiState.update { state ->
            state.copy(
                isHomeVisible = true,
                addressText = "",
                currentUrl = MetaSearchEngine.INTERNAL_HOME_URL,
                pageTitle = "Cinder",
                isLoading = false,
                isSearching = false,
                loadProgress = 0f,
                isSecureHttps = true,
            )
        }
    }

    fun navigateToUrl(url: String) {
        mediaSniffer.clear()
        _uiState.update { state ->
            state.copy(
                isHomeVisible = false,
                isSearching = false,
                addressText = url,
                currentUrl = url,
                isSecureHttps = url.startsWith("https://", ignoreCase = true),
                isLoading = true,
                loadProgress = 0.08f,
            )
        }
        _commands.tryEmit(
            BrowserCommand.LoadUrl(url, PrivacyWebViewClient.privacyHeaders()),
        )
    }

    private fun runMetaSearch(query: String) {
        val searchUrl = MetaSearchEngine.INTERNAL_SEARCH_PREFIX +
            URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        mediaSniffer.clear()
        _uiState.update { state ->
            state.copy(
                isHomeVisible = false,
                isSearching = true,
                isLoading = true,
                loadProgress = 0.18f,
                addressText = query,
                currentUrl = searchUrl,
                pageTitle = "$query — Cinder",
                isSecureHttps = true,
            )
        }

        viewModelScope.launch {
            val response = metaSearchEngine.search(query)
            val routeBadge = _uiState.value.routeBadge
            val html = metaSearchEngine.renderResultsHtml(response, routeBadge)
            _commands.tryEmit(
                BrowserCommand.LoadHtml(
                    baseUrl = "https://cinder.local/search",
                    html = html,
                ),
            )
            _uiState.update { state ->
                state.copy(
                    isSearching = false,
                    isLoading = false,
                    loadProgress = 1f,
                )
            }
        }
    }

    fun onBlockedIncrement() {
        _uiState.update { it.copy(blockedCount = AdBlockEngine.blockedCount) }
    }

    fun onPageStarted(url: String) {
        if (url == "about:blank" || url.startsWith("https://cinder.local")) return
        _uiState.update { state ->
            state.copy(
                isHomeVisible = false,
                currentUrl = url,
                addressText = url,
                isSecureHttps = url.startsWith("https://", ignoreCase = true),
                isLoading = true,
            )
        }
    }

    fun onPageFinished(url: String, title: String) {
        if (url == "about:blank") return
        val wv = activeWebView
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                loadProgress = 1f,
                pageTitle = title.ifBlank { state.pageTitle },
                canGoBack = wv?.canGoBack() ?: false,
                canGoForward = wv?.canGoForward() ?: false,
            )
        }
    }

    fun onProgressChanged(progress: Int) {
        _uiState.update { state ->
            state.copy(
                loadProgress = (progress / 100f).coerceIn(0f, 1f),
                isLoading = progress in 1..99,
            )
        }
    }

    fun onSslWarning(host: String) {
        _messages.tryEmit("Blocked insecure TLS certificate from $host")
    }

    fun handleInternalNavigation(url: String): Boolean {
        return when {
            url.equals(MetaSearchEngine.INTERNAL_HOME_URL, ignoreCase = true) -> {
                goHome()
                true
            }
            url.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX) -> {
                submitInput(url)
                true
            }
            else -> false
        }
    }

    fun goBack() {
        val wv = activeWebView
        if (wv != null && wv.canGoBack() && !_uiState.value.isHomeVisible) {
            _commands.tryEmit(BrowserCommand.GoBack)
        } else {
            goHome()
        }
    }

    fun goForward() {
        if (!_uiState.value.isHomeVisible) {
            _commands.tryEmit(BrowserCommand.GoForward)
        }
    }

    fun reloadOrStop() {
        val state = _uiState.value
        if (state.isHomeVisible) return
        if (state.isLoading) {
            _commands.tryEmit(BrowserCommand.StopLoading)
            _uiState.update { it.copy(isLoading = false, loadProgress = 0f) }
        } else if (state.currentUrl.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)) {
            submitInput(state.addressText)
        } else {
            _commands.tryEmit(BrowserCommand.Reload)
        }
    }

    fun toggleAdBlock() {
        val next = !_uiState.value.isAdBlockEnabled
        _uiState.update { it.copy(isAdBlockEnabled = next) }
        _messages.tryEmit(
            if (next) "Ad & tracker blocker armed" else "Ad & tracker blocker paused",
        )
    }

    fun toggleJavaScript() {
        val next = !_uiState.value.isJavaScriptEnabled
        _uiState.update { it.copy(isJavaScriptEnabled = next) }
        _commands.tryEmit(BrowserCommand.UpdateJavaScript(next))
        _messages.tryEmit(if (next) "JavaScript enabled" else "JavaScript disabled (hardened)")
    }

    fun setDohProvider(provider: DohProvider) {
        proxyManager.setDohProvider(provider)
        _uiState.update { it.copy(dohProvider = provider) }
        _messages.tryEmit("DNS switched to ${provider.label}")
    }

    fun applyProxy(protocol: ProxyProtocol, host: String, portText: String) {
        proxyManager.applyProxy(protocol, host, portText) { result ->
            viewModelScope.launch {
                when (result) {
                    ProxyApplyResult.AppliedFull -> {
                        _uiState.update { it.copy(proxySettings = proxyManager.proxySettings) }
                        _messages.tryEmit("Proxy active: ${protocol.label} $host:$portText")
                    }
                    ProxyApplyResult.AppliedOkHttpOnly -> {
                        _uiState.update { it.copy(proxySettings = proxyManager.proxySettings) }
                        _messages.tryEmit(
                            "WebView ProxyController unavailable; applied to OkHttp engine",
                        )
                    }
                    ProxyApplyResult.InvalidInput -> {
                        _messages.tryEmit("Enter a valid host and port (1–65535)")
                    }
                    ProxyApplyResult.Cleared -> Unit
                }
            }
        }
    }

    fun disableProxy() {
        proxyManager.clearProxy {
            viewModelScope.launch {
                _uiState.update { it.copy(proxySettings = proxyManager.proxySettings) }
                _messages.tryEmit("Returned to direct routing")
            }
        }
    }

    fun rotateUserAgent() {
        val next = proxyManager.rotateUserAgent()
        _uiState.update { state ->
            state.copy(
                userAgentLabel = next.label,
                userAgentValue = next.value,
            )
        }
        _commands.tryEmit(BrowserCommand.UpdateUserAgent(next.value))
        _messages.tryEmit("User-Agent rotated → ${next.label}")
    }

    fun launchWireGuard() {
        val launched = proxyManager.launchApp(ProxyManager.PACKAGE_WIREGUARD)
        if (!launched) {
            _messages.tryEmit("WireGuard is not installed on this device")
        }
    }

    fun launchOrbot() {
        val launched = proxyManager.launchApp(ProxyManager.PACKAGE_ORBOT)
        if (!launched) {
            _messages.tryEmit("Orbot (Tor) is not installed on this device")
        }
    }

    fun setShowMediaSheet(show: Boolean) {
        _uiState.update { it.copy(showMediaSheet = show) }
    }

    fun setShowNetworkDrawer(show: Boolean) {
        if (show) refreshNetworkAndCompanionStatus()
        _uiState.update { it.copy(showNetworkDrawer = show) }
    }

    fun downloadMediaItem(item: DetectedMediaItem) {
        if (item.category == MediaCategory.HLS_PLAYLIST) {
            _messages.tryEmit("Merging open HLS segments…")
            mediaSniffer.downloadAndMergeHls(item) { _, msg ->
                _messages.tryEmit(msg)
            }
        } else {
            val ok = mediaSniffer.enqueueDownload(item)
            _messages.tryEmit(
                if (ok) "Queued in DownloadManager: ${item.fileName}"
                else "Could not start download for ${item.fileName}",
            )
        }
    }

    fun notifyMessage(msg: String) {
        _messages.tryEmit(msg)
    }

    /**
     * Burn / Wipe Session:
     * Immediately flushes RAM cache, cookies, WebStorage, form data,
     * AdBlock counters, detected media list, rotates User-Agent,
     * and resets WebView back to zero-trace Home.
     */
    fun burnSession() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBurning = true,
                    showMediaSheet = false,
                    showNetworkDrawer = false,
                )
            }

            _commands.tryEmit(BrowserCommand.WipeWebView)
            mediaSniffer.clear()
            AdBlockEngine.resetCounter()
            proxyManager.wipeSession()
            val newUa = proxyManager.currentUserAgent

            delay(380L)

            _uiState.update { state ->
                state.copy(
                    isHomeVisible = true,
                    addressText = "",
                    currentUrl = MetaSearchEngine.INTERNAL_HOME_URL,
                    pageTitle = "Cinder",
                    isLoading = false,
                    isSearching = false,
                    loadProgress = 0f,
                    isSecureHttps = true,
                    canGoBack = false,
                    canGoForward = false,
                    blockedCount = 0L,
                    userAgentLabel = newUa.label,
                    userAgentValue = newUa.value,
                    isBurning = false,
                    burnCount = state.burnCount + 1,
                )
            }
            _messages.tryEmit("Zero-trace wipe complete — RAM, cookies & storage burned")
        }
    }
}
