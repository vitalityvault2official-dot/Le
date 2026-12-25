package com.example

import android.app.Application
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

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
    val pageTitle: String = "New Tab",
    val isLoading: Boolean = false,
    val loadProgress: Float = 0f,
    val isSecureHttps: Boolean = true,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isAdBlockEnabled: Boolean = true,
    val isSafeModeEnabled: Boolean = false,
    val isJavaScriptEnabled: Boolean = true,
    val isScriptGuardEnabled: Boolean = false,
    val isTorModeActive: Boolean = false,
    val isTorOrbotConnected: Boolean = false,
    val showTorOrbotPrompt: Boolean = false,
    val scriptGuardWhitelistedHosts: Set<String> = emptySet(),
    val blockedCount: Long = 0L,
    val blockedScriptsCount: Long = 0L,
    val dohProvider: DohProvider = DohProvider.CLOUDFLARE,
    val proxySettings: ProxySettings = ProxySettings(),
    val isVpnActive: Boolean = false,
    val userAgentLabel: String = "",
    val userAgentValue: String = "",
    val isWireGuardInstalled: Boolean = false,
    val isOrbotInstalled: Boolean = false,
    val showMediaSheet: Boolean = false,
    val showNetworkDrawer: Boolean = false,
    val showTabSwitcher: Boolean = false,
    val showHistoryScreen: Boolean = false,
    val historySearchQuery: String = "",
    val isBurning: Boolean = false,
    val isSearching: Boolean = false,
    val isLoadingMoreResults: Boolean = false,
    val burnCount: Int = 0,
    val selectedCategory: SearchCategory = SearchCategory.ALL,
) {
    val isSearchResultsPage: Boolean
        get() = !isHomeVisible && currentUrl.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)

    val effectiveScriptGuard: Boolean
        get() = isTorModeActive || isScriptGuardEnabled

    val currentWebHost: String
        get() = runCatching {
            val uri = Uri.parse(currentUrl)
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
            if (host == "cinder.local") "" else host
        }.getOrDefault("")

    val isCurrentSiteWhitelisted: Boolean
        get() = currentWebHost.isNotEmpty() && currentWebHost in scriptGuardWhitelistedHosts

    val routeStatus: RouteStatus
        get() = when {
            proxySettings.enabled && isVpnActive -> RouteStatus.PROXY_AND_VPN
            proxySettings.enabled -> RouteStatus.PROXY
            isVpnActive -> RouteStatus.VPN
            else -> RouteStatus.DIRECT
        }

    val isDohActive: Boolean
        get() = dohProvider != DohProvider.SYSTEM

    val routeBadge: String
        get() = when {
            isTorModeActive && isTorOrbotConnected -> "TOR 9050"
            isTorModeActive -> "TOR DoH"
            routeStatus == RouteStatus.PROXY_AND_VPN -> "VPN + ${proxySettings.protocol.label}"
            routeStatus == RouteStatus.PROXY -> "${proxySettings.protocol.label} ${proxySettings.host}:${proxySettings.port}"
            routeStatus == RouteStatus.VPN -> "VPN + ${dohProvider.shortCode}"
            else -> dohProvider.shortCode
        }
}

sealed class BrowserCommand {
    data class LoadUrl(val tabId: String, val url: String, val headers: Map<String, String>) : BrowserCommand()
    data class LoadHtml(val tabId: String, val baseUrl: String, val html: String) : BrowserCommand()
    data class EvaluateJs(val tabId: String, val script: String) : BrowserCommand()
    data class GoBack(val tabId: String) : BrowserCommand()
    data class GoForward(val tabId: String) : BrowserCommand()
    data class Reload(val tabId: String) : BrowserCommand()
    data class StopLoading(val tabId: String) : BrowserCommand()
    data class UpdateUserAgent(val userAgent: String) : BrowserCommand()
    data class UpdateJavaScript(val enabled: Boolean) : BrowserCommand()
    data class UpdateScriptGuard(val scriptGuardActive: Boolean, val userJsEnabled: Boolean) : BrowserCommand()
    data object WipeWebViews : BrowserCommand()
}

/**
 * Ephemeral ViewModel integrating:
 * - Unlimited (99+) tabs via TabManager's LRU active WebView pool
 * - Chrome-style session HistoryManager with selective Clear Browsing Data
 * - Infinite-scroll meta-search, Safe View DOM cleaner, DoH/Proxy, and media sniffer
 * - One-tap Burn / Wipe Session clearing all tabs, history, cookies, cache, and WebStorage
 */
class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    val proxyManager = ProxyManager(application.applicationContext)
    val metaSearchEngine = MetaSearchEngine(proxyManager)
    val mediaSniffer = MediaSniffer(application.applicationContext, proxyManager, viewModelScope)
    val tabManager = TabManager(maxActiveWebViews = TabManager.DEFAULT_MAX_ACTIVE_WEBVIEWS)
    val historyManager = HistoryManager()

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

    val tabs: StateFlow<List<BrowserTab>> = tabManager.tabs
    val activeTabId: StateFlow<String> = tabManager.activeTabId
    val historyEntries: StateFlow<List<HistoryEntry>> = historyManager.entries
    val detectedMedia: StateFlow<List<DetectedMediaItem>> = mediaSniffer.items

    private val _commands = MutableSharedFlow<BrowserCommand>(extraBufferCapacity = 32)
    val commands: SharedFlow<BrowserCommand> = _commands.asSharedFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 12)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _downloadRequests = MutableSharedFlow<DetectedMediaItem>(extraBufferCapacity = 8)
    val downloadRequests: SharedFlow<DetectedMediaItem> = _downloadRequests.asSharedFlow()

    private var manualScriptGuardEnabled: Boolean = false
    private var autoAppliedTorProxy: Boolean = false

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

    fun selectSearchCategory(category: SearchCategory) {
        val state = _uiState.value
        val wasTor = state.isTorModeActive
        val isNowTor = category == SearchCategory.TOR

        _uiState.update { it.copy(selectedCategory = category) }

        if (isNowTor && !wasTor) {
            activateTorMode(triggerSearchAfter = state.isSearchResultsPage && !state.isSearching && state.addressText.isNotBlank(), query = state.addressText)
        } else if (!isNowTor && wasTor) {
            deactivateTorMode()
            if (state.isSearchResultsPage && !state.isSearching && state.addressText.isNotBlank()) {
                runMetaSearch(state.addressText, category)
            }
        } else if (state.isSearchResultsPage && !state.isSearching && state.addressText.isNotBlank()) {
            runMetaSearch(state.addressText, category)
        }
    }

    private fun activateTorMode(triggerSearchAfter: Boolean = false, query: String = "") {
        manualScriptGuardEnabled = _uiState.value.isScriptGuardEnabled
        _uiState.update { state ->
            state.copy(
                isTorModeActive = true,
                isScriptGuardEnabled = true,
                isOrbotInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_ORBOT),
            )
        }
        syncScriptGuardToWebView()

        viewModelScope.launch {
            val socksReachable = withContext(Dispatchers.IO) {
                proxyManager.isLocalTorSocksReachable("127.0.0.1", 9050)
            }
            if (!_uiState.value.isTorModeActive) return@launch

            if (socksReachable) {
                proxyManager.applyProxy(ProxyProtocol.SOCKS5, "127.0.0.1", "9050") { _ ->
                    autoAppliedTorProxy = true
                    _uiState.update { state ->
                        state.copy(
                            proxySettings = proxyManager.proxySettings,
                            isTorOrbotConnected = true,
                            showTorOrbotPrompt = false,
                        )
                    }
                    _messages.tryEmit("Tor Shield active via Orbot (127.0.0.1:9050) • Safest Mode ON")
                }
            } else {
                if (autoAppliedTorProxy) {
                    proxyManager.clearProxy()
                    autoAppliedTorProxy = false
                }
                _uiState.update { state ->
                    state.copy(
                        proxySettings = proxyManager.proxySettings,
                        isTorOrbotConnected = false,
                        showTorOrbotPrompt = true,
                        isOrbotInstalled = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_ORBOT),
                    )
                }
                _messages.tryEmit("Orbot not running on port 9050 — using DoH + Zero-JS fallback")
            }

            if (triggerSearchAfter && query.isNotBlank()) {
                runMetaSearch(query, SearchCategory.TOR)
            }
        }
    }

    private fun deactivateTorMode() {
        _uiState.update { state ->
            state.copy(
                isTorModeActive = false,
                isTorOrbotConnected = false,
                showTorOrbotPrompt = false,
                isScriptGuardEnabled = manualScriptGuardEnabled,
            )
        }
        if (autoAppliedTorProxy) {
            autoAppliedTorProxy = false
            proxyManager.clearProxy {
                _uiState.update { it.copy(proxySettings = proxyManager.proxySettings) }
            }
        }
        syncScriptGuardToWebView()
    }

    fun retryTorOrbotConnection() {
        if (!_uiState.value.isTorModeActive) return
        activateTorMode(triggerSearchAfter = false)
    }

    fun dismissTorOrbotPrompt() {
        _uiState.update { it.copy(showTorOrbotPrompt = false) }
    }

    fun launchOrInstallOrbot() {
        val installed = proxyManager.isPackageInstalled(ProxyManager.PACKAGE_ORBOT)
        if (installed && proxyManager.launchApp(ProxyManager.PACKAGE_ORBOT)) {
            _messages.tryEmit("Opening Orbot — start Tor then tap Retry")
        } else {
            val openedStore = proxyManager.openOrbotInstallPage()
            if (!openedStore) {
                _messages.tryEmit("Install Orbot from Google Play or F-Droid for Tor routing")
            }
        }
    }

    fun isSiteWhitelisted(host: String): Boolean {
        val normalized = host.lowercase(Locale.ROOT).removePrefix("www.")
        return normalized.isNotEmpty() && normalized in _uiState.value.scriptGuardWhitelistedHosts
    }

    fun isEffectiveScriptGuardForCurrentTab(): Boolean {
        val state = _uiState.value
        if (!state.effectiveScriptGuard) return false
        return !state.isCurrentSiteWhitelisted
    }

    private fun syncScriptGuardToWebView() {
        val state = _uiState.value
        val activeForPage = state.effectiveScriptGuard && !state.isCurrentSiteWhitelisted
        _commands.tryEmit(
            BrowserCommand.UpdateScriptGuard(
                scriptGuardActive = activeForPage,
                userJsEnabled = state.isJavaScriptEnabled,
            ),
        )
    }

    fun submitInput(rawInput: String) {
        refreshNetworkAndCompanionStatus()
        when (val target = MetaSearchEngine.resolveInput(rawInput)) {
            NavigationTarget.Home -> goHome()
            is NavigationTarget.DirectUrl -> navigateToUrl(target.url)
            is NavigationTarget.SearchQuery -> {
                val category = target.category ?: _uiState.value.selectedCategory
                val enteringTor = category == SearchCategory.TOR && !_uiState.value.isTorModeActive
                _uiState.update { it.copy(selectedCategory = category) }
                if (enteringTor) {
                    activateTorMode(triggerSearchAfter = true, query = target.query)
                } else {
                    runMetaSearch(target.query, category)
                }
            }
        }
    }

    fun goHome() {
        val tabId = tabManager.activeTabId.value
        tabManager.updateTabMetadata(
            tabId = tabId,
            url = MetaSearchEngine.INTERNAL_HOME_URL,
            title = "New Tab",
            touchTime = true,
        )
        _commands.tryEmit(BrowserCommand.StopLoading(tabId))
        _uiState.update { state ->
            state.copy(
                isHomeVisible = true,
                addressText = "",
                currentUrl = MetaSearchEngine.INTERNAL_HOME_URL,
                pageTitle = "New Tab",
                isLoading = false,
                isSearching = false,
                isLoadingMoreResults = false,
                loadProgress = 0f,
                isSecureHttps = true,
            )
        }
    }

    fun navigateToUrl(url: String, inNewTab: Boolean = false) {
        if (inNewTab) {
            tabManager.createNewTab(initialUrl = url, select = true)
        }
        val tabId = tabManager.activeTabId.value
        tabManager.updateTabMetadata(tabId = tabId, url = url, touchTime = true)
        mediaSniffer.clear()
        _uiState.update { state ->
            state.copy(
                showTabSwitcher = false,
                showHistoryScreen = false,
                isHomeVisible = false,
                isSearching = false,
                isLoadingMoreResults = false,
                addressText = url,
                currentUrl = url,
                isSecureHttps = url.startsWith("https://", ignoreCase = true),
                isLoading = true,
                loadProgress = 0.08f,
            )
        }
        _commands.tryEmit(
            BrowserCommand.LoadUrl(tabId, url, PrivacyWebViewClient.privacyHeaders()),
        )
    }

    private fun runMetaSearch(query: String, category: SearchCategory = _uiState.value.selectedCategory) {
        val tabId = tabManager.activeTabId.value
        val searchUrl = MetaSearchEngine.buildSearchInternalUrl(query, category)
        tabManager.updateTabMetadata(
            tabId = tabId,
            url = searchUrl,
            title = query,
            touchTime = true,
        )
        mediaSniffer.clear()
        _uiState.update { state ->
            state.copy(
                showTabSwitcher = false,
                showHistoryScreen = false,
                isHomeVisible = false,
                isSearching = true,
                isLoading = true,
                isLoadingMoreResults = false,
                loadProgress = 0.18f,
                addressText = query,
                currentUrl = searchUrl,
                pageTitle = "$query — D Browser",
                isSecureHttps = true,
                selectedCategory = category,
            )
        }

        viewModelScope.launch {
            val response = metaSearchEngine.search(query, category)
            val routeBadge = _uiState.value.routeBadge
            val html = metaSearchEngine.renderResultsHtml(response, routeBadge)
            _commands.tryEmit(
                BrowserCommand.LoadHtml(
                    tabId = tabId,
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

    private fun loadMoreSearchResults(tabId: String) {
        if (_uiState.value.isLoadingMoreResults) return
        _uiState.update { it.copy(isLoadingMoreResults = true, isLoading = true, loadProgress = 0.4f) }

        viewModelScope.launch {
            val delta = metaSearchEngine.loadNextPage()
            val state = _uiState.value
            val jsDisabled = state.effectiveScriptGuard || !state.isJavaScriptEnabled

            if (jsDisabled) {
                val accumulated = metaSearchEngine.getAccumulatedResponse()
                val html = metaSearchEngine.renderResultsHtml(accumulated, state.routeBadge)
                _commands.tryEmit(
                    BrowserCommand.LoadHtml(
                        tabId = tabId,
                        baseUrl = "https://cinder.local/search",
                        html = html,
                    ),
                )
            } else {
                val newCardsHtml = metaSearchEngine.renderResultCardsHtml(delta.newResults, delta.category)
                val newChipsHtml = metaSearchEngine.renderStatusChipsHtml(
                    delta.engineStatuses,
                    delta.totalResults,
                    delta.pageLoaded,
                )

                val jsCards = JSONObject.quote(newCardsHtml)
                val jsChips = JSONObject.quote(newChipsHtml)
                val jsHasMore = if (delta.hasMore) "true" else "false"
                val script = "if (window.__cinderAppendResults) { window.__cinderAppendResults($jsCards, $jsChips, $jsHasMore); }"
                _commands.tryEmit(BrowserCommand.EvaluateJs(tabId, script))
            }

            _uiState.update {
                it.copy(
                    isLoadingMoreResults = false,
                    isLoading = false,
                    loadProgress = 1f,
                )
            }
        }
    }

    // --- Tab Management Actions ---

    fun setShowTabSwitcher(show: Boolean) {
        _uiState.update {
            it.copy(
                showTabSwitcher = show,
                showHistoryScreen = if (show) false else it.showHistoryScreen,
                showMediaSheet = if (show) false else it.showMediaSheet,
                showNetworkDrawer = if (show) false else it.showNetworkDrawer,
            )
        }
    }

    fun createNewTab() {
        val tab = tabManager.createNewTab(select = true)
        syncUiToTab(tab)
        _uiState.update { it.copy(showTabSwitcher = false) }
    }

    fun selectTab(tabId: String) {
        val target = tabManager.switchToTab(tabId) ?: return
        syncUiToTab(target)
        _uiState.update { it.copy(showTabSwitcher = false) }
    }

    fun closeTab(tabId: String) {
        val nextActive = tabManager.closeTab(tabId)
        syncUiToTab(nextActive)
    }

    fun closeAllTabs() {
        val fresh = tabManager.closeAllTabs()
        syncUiToTab(fresh)
        _uiState.update { it.copy(showTabSwitcher = false) }
        _messages.tryEmit("All tabs closed")
    }

    private fun syncUiToTab(tab: BrowserTab) {
        val activeView = tabManager.getActiveWebView(tab.id)
        val isSearchUrl = tab.url.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)
        val parsedSearch = if (isSearchUrl) {
            MetaSearchEngine.resolveInput(tab.url) as? NavigationTarget.SearchQuery
        } else {
            null
        }
        val displayText = when {
            tab.isHome -> ""
            isSearchUrl -> parsedSearch?.query ?: tab.title
            else -> tab.url
        }
        _uiState.update { state ->
            state.copy(
                isHomeVisible = tab.isHome,
                currentUrl = tab.url,
                addressText = displayText,
                pageTitle = tab.title,
                isSafeModeEnabled = tab.isSafeModeEnabled,
                isSecureHttps = tab.isHome || isSearchUrl || tab.url.startsWith("https://", ignoreCase = true),
                isLoading = false,
                isSearching = false,
                isLoadingMoreResults = false,
                loadProgress = 0f,
                canGoBack = activeView?.canGoBack() ?: false,
                canGoForward = activeView?.canGoForward() ?: false,
                selectedCategory = parsedSearch?.category ?: state.selectedCategory,
            )
        }
    }

    // --- History & Selective Clear Browsing Data Actions ---

    fun setShowHistoryScreen(show: Boolean) {
        _uiState.update {
            it.copy(
                showHistoryScreen = show,
                showTabSwitcher = if (show) false else it.showTabSwitcher,
                showMediaSheet = if (show) false else it.showMediaSheet,
                showNetworkDrawer = if (show) false else it.showNetworkDrawer,
            )
        }
    }

    fun onHistorySearchQueryChange(query: String) {
        _uiState.update { it.copy(historySearchQuery = query) }
    }

    fun deleteHistoryEntry(entryId: String) {
        historyManager.deleteEntry(entryId)
    }

    fun openHistoryEntry(entry: HistoryEntry) {
        _uiState.update { it.copy(showHistoryScreen = false) }
        navigateToUrl(entry.url)
    }

    fun clearBrowsingData(
        range: HistoryTimeRange,
        clearHistory: Boolean,
        clearCookies: Boolean,
        clearCache: Boolean,
    ) {
        val appContext = getApplication<Application>().applicationContext
        val clearedParts = mutableListOf<String>()

        if (clearHistory) {
            val count = historyManager.clearHistory(range)
            clearedParts.add("$count history")
        }

        if (clearCookies) {
            runCatching {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.removeSessionCookies(null)
                cm.flush()
            }
            runCatching { WebStorage.getInstance().deleteAllData() }
            val dataDir = appContext.applicationInfo.dataDir
            listOf(
                File(dataDir, "app_webview/Cookies"),
                File(dataDir, "app_webview/Cookies-journal"),
                File(dataDir, "app_webview/Default/Cookies"),
                File(dataDir, "app_webview/Default/Cookies-journal"),
                File(dataDir, "app_webview/Local Storage"),
                File(dataDir, "app_webview/Session Storage"),
            ).forEach { target -> runCatching { if (target.exists()) target.deleteRecursively() } }
            clearedParts.add("cookies & site data")
        }

        if (clearCache) {
            tabManager.clearAllCaches()
            PrivacyWebViewClient.clearCachePreservingWebView(appContext)
            clearedParts.add("cache")
        }

        if (clearedParts.isNotEmpty()) {
            _messages.tryEmit("Cleared (${range.label}): ${clearedParts.joinToString(", ")}")
        }
    }

    // --- WebView Callbacks (tab-scoped) ---

    fun onBlockedIncrement() {
        _uiState.update { it.copy(blockedCount = AdBlockEngine.blockedCount) }
    }

    fun onScriptBlockedIncrement() {
        _uiState.update { it.copy(blockedScriptsCount = it.blockedScriptsCount + 1L) }
    }

    fun onTabPageStarted(tabId: String, url: String) {
        if (url == "about:blank" || url.startsWith("https://cinder.local")) return
        tabManager.updateTabMetadata(tabId = tabId, url = url, touchTime = true)
        if (tabId == tabManager.activeTabId.value) {
            _uiState.update { state ->
                state.copy(
                    isHomeVisible = false,
                    currentUrl = url,
                    addressText = url,
                    isSecureHttps = url.startsWith("https://", ignoreCase = true),
                    isLoading = true,
                )
            }
            syncScriptGuardToWebView()
        }
    }

    fun onTabPageFinished(tabId: String, url: String, title: String) {
        if (url == "about:blank") return
        if (!url.startsWith("https://cinder.local")) {
            tabManager.updateTabMetadata(tabId = tabId, url = url, title = title, touchTime = true)
            historyManager.recordVisit(rawUrl = url, rawTitle = title)
        }
        if (tabId == tabManager.activeTabId.value) {
            val wv = tabManager.getActiveWebView(tabId)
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
    }

    fun onTabProgressChanged(tabId: String, progress: Int) {
        if (tabId == tabManager.activeTabId.value) {
            _uiState.update { state ->
                state.copy(
                    loadProgress = (progress / 100f).coerceIn(0f, 1f),
                    isLoading = progress in 1..99,
                )
            }
        }
    }

    fun onSslWarning(host: String) {
        _messages.tryEmit("Blocked insecure TLS certificate from $host")
    }

    fun handleInternalNavigation(tabId: String, url: String): Boolean {
        return when {
            url.equals(MetaSearchEngine.INTERNAL_HOME_URL, ignoreCase = true) -> {
                goHome()
                true
            }
            url.equals(MetaSearchEngine.INTERNAL_SEARCH_MORE_URL, ignoreCase = true) -> {
                loadMoreSearchResults(tabId)
                true
            }
            url.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX) -> {
                submitInput(url)
                true
            }
            url.startsWith(MetaSearchEngine.INTERNAL_DOWNLOAD_PREFIX) -> {
                val rawQueryPart = url.removePrefix(MetaSearchEngine.INTERNAL_DOWNLOAD_PREFIX)
                val rawUrlPart = rawQueryPart.substringBefore("&title=")
                val rawTitlePart = if (rawQueryPart.contains("&title=")) {
                    rawQueryPart.substringAfter("&title=").substringBefore("&")
                } else {
                    null
                }
                val targetUrl = runCatching {
                    URLDecoder.decode(rawUrlPart, StandardCharsets.UTF_8.name())
                }.getOrDefault("")
                val targetTitle = rawTitlePart?.let {
                    runCatching { URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }.getOrNull()
                }
                if (targetUrl.startsWith("http://", ignoreCase = true) ||
                    targetUrl.startsWith("https://", ignoreCase = true)
                ) {
                    val item = buildDirectDownloadItem(targetUrl, targetTitle)
                    _downloadRequests.tryEmit(item)
                } else {
                    _messages.tryEmit("Invalid download link")
                }
                true
            }
            else -> false
        }
    }

    private fun buildDirectDownloadItem(targetUrl: String, titleHint: String? = null): DetectedMediaItem {
        val pathOnly = targetUrl.substringBefore('?').substringBefore('#')
        val rawSeg = pathOnly.substringAfterLast('/', "")
        val detectedExt = rawSeg.substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
            .takeIf { it.isNotEmpty() && it.length <= 5 && rawSeg.contains('.') }

        val fallbackExt = when (_uiState.value.selectedCategory) {
            SearchCategory.PDF -> "pdf"
            SearchCategory.IMAGES -> "jpg"
            SearchCategory.VIDEOS -> "mp4"
            SearchCategory.MUSIC -> "mp3"
            SearchCategory.ALL, SearchCategory.TOR -> "bin"
        }
        val ext = detectedExt ?: fallbackExt
        val isAudio = ext in MediaSniffer.AUDIO_EXTENSIONS || _uiState.value.selectedCategory == SearchCategory.MUSIC
        val cleanTitle = MediaSniffer.cleanPageTitle(titleHint)
            ?: rawSeg.substringBeforeLast('.').takeIf { it.isNotBlank() && !MediaSniffer.isGarbageOrNumericName(it) }
            ?: "D Browser Download"
        val safeFileName = MediaSniffer.buildSanitizedFileNameWithExtension(cleanTitle, ext)
        val category = when {
            ext == "m3u8" -> MediaCategory.HLS_PLAYLIST
            ext in MediaSniffer.MEDIA_EXTENSIONS || _uiState.value.selectedCategory == SearchCategory.VIDEOS || _uiState.value.selectedCategory == SearchCategory.MUSIC ->
                MediaCategory.MEDIA_STREAM
            else -> MediaCategory.DOCUMENT
        }
        return DetectedMediaItem(
            id = targetUrl,
            url = targetUrl,
            displayTitle = cleanTitle,
            fileName = safeFileName,
            extension = ext.uppercase(Locale.ROOT),
            category = category,
            isAudio = isAudio,
            sizeProbed = true,
            nameSource = if (titleHint != null) NameSource.DOM_ATTR else NameSource.URL_SLUG,
        )
    }

    fun goBack() {
        val tabId = tabManager.activeTabId.value
        val wv = tabManager.getActiveWebView(tabId)
        if (wv != null && wv.canGoBack() && !_uiState.value.isHomeVisible) {
            _commands.tryEmit(BrowserCommand.GoBack(tabId))
        } else {
            goHome()
        }
    }

    fun goForward() {
        val tabId = tabManager.activeTabId.value
        if (!_uiState.value.isHomeVisible) {
            _commands.tryEmit(BrowserCommand.GoForward(tabId))
        }
    }

    fun reloadOrStop() {
        val state = _uiState.value
        if (state.isHomeVisible) return
        val tabId = tabManager.activeTabId.value
        if (state.isLoading) {
            _commands.tryEmit(BrowserCommand.StopLoading(tabId))
            _uiState.update { it.copy(isLoading = false, isLoadingMoreResults = false, loadProgress = 0f) }
        } else if (state.currentUrl.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)) {
            submitInput(state.addressText)
        } else {
            _commands.tryEmit(BrowserCommand.Reload(tabId))
        }
    }

    fun toggleAdBlock() {
        val next = !_uiState.value.isAdBlockEnabled
        _uiState.update { it.copy(isAdBlockEnabled = next) }
        _messages.tryEmit(
            if (next) "Ad & tracker blocker armed" else "Ad & tracker blocker paused",
        )
    }

    fun toggleSafeMode() {
        val tabId = tabManager.activeTabId.value
        val next = !_uiState.value.isSafeModeEnabled
        tabManager.updateTabMetadata(tabId = tabId, isSafeModeEnabled = next)
        _uiState.update { it.copy(isSafeModeEnabled = next) }

        val state = _uiState.value
        if (!state.isHomeVisible &&
            !state.currentUrl.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)
        ) {
            if (next) {
                _commands.tryEmit(BrowserCommand.EvaluateJs(tabId, SafeModeScripts.CLEANER_JS))
                _messages.tryEmit("Safe View ON — banners, popups & overlays stripped")
            } else {
                _commands.tryEmit(BrowserCommand.Reload(tabId))
                _messages.tryEmit("Safe View OFF — loading original page")
            }
        } else {
            _messages.tryEmit(
                if (next) "Safe View armed for this tab" else "Safe View disabled",
            )
        }
    }

    fun toggleJavaScript() {
        val state = _uiState.value
        if (state.effectiveScriptGuard && !state.isCurrentSiteWhitelisted) {
            _messages.tryEmit("Safest Mode is locking JavaScript OFF — disable Safest Mode or whitelist site")
            return
        }
        val next = !state.isJavaScriptEnabled
        _uiState.update { it.copy(isJavaScriptEnabled = next) }
        _commands.tryEmit(BrowserCommand.UpdateJavaScript(next))
        _messages.tryEmit(
            if (next) "JavaScript enabled (CAPTCHA compatible)" else "JavaScript disabled",
        )
    }

    fun toggleScriptGuard() {
        val state = _uiState.value
        if (state.isTorModeActive) {
            _messages.tryEmit("Safest Mode stays active in Tor Shield (use Allow JS to whitelist a site)")
            return
        }
        val next = !state.isScriptGuardEnabled
        manualScriptGuardEnabled = next
        _uiState.update { it.copy(isScriptGuardEnabled = next) }
        syncScriptGuardToWebView()
        if (!state.isHomeVisible && !state.isSearchResultsPage) {
            _commands.tryEmit(BrowserCommand.Reload(tabManager.activeTabId.value))
        }
        _messages.tryEmit(
            if (next) "Safest Mode ON — JS, popups & exploit scripts blocked"
            else "Safest Mode OFF",
        )
    }

    fun toggleWhitelistCurrentSite() {
        val state = _uiState.value
        val host = state.currentWebHost
        if (host.isEmpty()) return
        val updated = if (host in state.scriptGuardWhitelistedHosts) {
            state.scriptGuardWhitelistedHosts - host
        } else {
            state.scriptGuardWhitelistedHosts + host
        }
        _uiState.update { it.copy(scriptGuardWhitelistedHosts = updated) }
        syncScriptGuardToWebView()
        _commands.tryEmit(BrowserCommand.Reload(tabManager.activeTabId.value))
        _messages.tryEmit(
            if (host in updated) "Scripts temporarily allowed for $host"
            else "Safest Mode re-locked for $host",
        )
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
                _messages.tryEmit("Returned to direct DoH routing")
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
        _messages.tryEmit("User-Agent switched → ${next.label}")
    }

    fun launchWireGuard() {
        if (!proxyManager.launchApp(ProxyManager.PACKAGE_WIREGUARD)) {
            _messages.tryEmit("WireGuard is not installed on this device")
        }
    }

    fun launchOrbot() {
        if (!proxyManager.launchApp(ProxyManager.PACKAGE_ORBOT)) {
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

    fun onMemoryPressure() {
        tabManager.sleepBackgroundTabs()
    }

    /**
     * Burn / Wipe Session:
     * Immediately clears ALL tabs, history, cookies, RAM cache, WebStorage,
     * IndexedDB, search cursors, and resets to one clean zero-trace tab.
     */
    fun burnSession() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBurning = true,
                    showMediaSheet = false,
                    showNetworkDrawer = false,
                    showTabSwitcher = false,
                    showHistoryScreen = false,
                    historySearchQuery = "",
                )
            }

            _commands.tryEmit(BrowserCommand.WipeWebViews)
            tabManager.closeAllTabs()
            historyManager.clearAll()
            mediaSniffer.clear()
            metaSearchEngine.clearSession()
            AdBlockEngine.resetCounter()
            proxyManager.wipeSession()
            manualScriptGuardEnabled = false
            if (autoAppliedTorProxy) {
                autoAppliedTorProxy = false
                proxyManager.clearProxy()
            }
            val resetUa = proxyManager.currentUserAgent
            _commands.tryEmit(BrowserCommand.UpdateUserAgent(resetUa.value))
            _commands.tryEmit(
                BrowserCommand.UpdateScriptGuard(
                    scriptGuardActive = false,
                    userJsEnabled = _uiState.value.isJavaScriptEnabled,
                ),
            )

            delay(380L)

            _uiState.update { state ->
                state.copy(
                    isHomeVisible = true,
                    addressText = "",
                    currentUrl = MetaSearchEngine.INTERNAL_HOME_URL,
                    pageTitle = "New Tab",
                    isLoading = false,
                    isSearching = false,
                    isLoadingMoreResults = false,
                    loadProgress = 0f,
                    isSecureHttps = true,
                    canGoBack = false,
                    canGoForward = false,
                    isSafeModeEnabled = false,
                    isScriptGuardEnabled = false,
                    isTorModeActive = false,
                    isTorOrbotConnected = false,
                    showTorOrbotPrompt = false,
                    scriptGuardWhitelistedHosts = emptySet(),
                    blockedCount = 0L,
                    blockedScriptsCount = 0L,
                    proxySettings = proxyManager.proxySettings,
                    userAgentLabel = resetUa.label,
                    userAgentValue = resetUa.value,
                    selectedCategory = SearchCategory.ALL,
                    isBurning = false,
                    burnCount = state.burnCount + 1,
                )
            }
            _messages.tryEmit("Zero-trace wipe complete — all tabs, history, cookies & cache burned")
        }
    }
}
