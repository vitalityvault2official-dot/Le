package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.BrowserBottomBar
import com.example.ui.components.BrowserTopBar
import com.example.ui.components.HistoryScreen
import com.example.ui.components.MediaSnifferSheet
import com.example.ui.components.NetworkPrivacyDrawer
import com.example.ui.components.SearchShimmerOverlay
import com.example.ui.components.TabSwitcherScreen
import com.example.ui.components.ZeroTraceHomeScreen
import com.example.ui.theme.CinderTheme
import com.example.ui.theme.CyberMint
import com.example.ui.theme.EmberCoral
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SlateContainerHigh
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim
import com.example.ui.theme.VoidBlack

class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )

        // Scrub residual session files directly on disk without booting Chromium prematurely
        if (savedInstanceState == null) {
            PrivacyWebViewClient.wipeWebViewSession(
                webView = null,
                context = applicationContext,
                initializeWebViewIfNeeded = false,
            )
        }

        handleExternalIntent(intent)

        setContent {
            CinderTheme {
                CinderBrowserApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExternalIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshNetworkAndCompanionStatus()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            viewModel.onMemoryPressure()
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            val hadWebViews = viewModel.tabManager.activeWebViewCount > 0
            viewModel.tabManager.destroyAllWebViews()
            PrivacyWebViewClient.wipeWebViewSession(
                webView = null,
                context = applicationContext,
                initializeWebViewIfNeeded = hadWebViews,
            )
        }
        super.onDestroy()
    }

    private fun handleExternalIntent(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (intent.action == Intent.ACTION_VIEW &&
            (data.startsWith("http://", ignoreCase = true) ||
                data.startsWith("https://", ignoreCase = true))
        ) {
            viewModel.navigateToUrl(data)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CinderBrowserApp(viewModel: BrowserViewModel) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val activeTabId by viewModel.activeTabId.collectAsStateWithLifecycle()
    val historyEntries by viewModel.historyEntries.collectAsStateWithLifecycle()
    val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var pendingDownloadItem by remember { mutableStateOf<DetectedMediaItem?>(null) }
    val webViewContainer = remember {
        FrameLayout(context).apply {
            setBackgroundColor(AndroidColor.parseColor("#090C10"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
    }

    val createTabWebView: (BrowserTab) -> WebView = remember(viewModel, context) {
        { tab ->
            WebView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(AndroidColor.parseColor("#090C10"))
                PrivacyWebViewClient.configureZeroTraceWebView(
                    webView = this,
                    userAgent = viewModel.proxyManager.currentUserAgent.value,
                    javaScriptEnabled = viewModel.uiState.value.isJavaScriptEnabled,
                    scriptGuardActive = viewModel.isEffectiveScriptGuardForCurrentTab(),
                )
                val privacyClient = PrivacyWebViewClient(
                    context = context,
                    isAdBlockEnabled = { viewModel.uiState.value.isAdBlockEnabled },
                    isSafeModeEnabled = { viewModel.tabManager.getTab(tab.id)?.isSafeModeEnabled ?: false },
                    isScriptGuardEnabled = { viewModel.uiState.value.effectiveScriptGuard },
                    isTorModeActive = { viewModel.uiState.value.isTorModeActive },
                    isSiteWhitelisted = { host -> viewModel.isSiteWhitelisted(host) },
                    mediaSniffer = viewModel.mediaSniffer,
                    onBlockedIncrement = { viewModel.onBlockedIncrement() },
                    onScriptBlockedIncrement = { viewModel.onScriptBlockedIncrement() },
                    onPageStartedCallback = { url -> viewModel.onTabPageStarted(tab.id, url) },
                    onPageFinishedCallback = { url, title ->
                        viewModel.onTabPageFinished(tab.id, url, title)
                    },
                    onInternalNavigation = { url -> viewModel.handleInternalNavigation(tab.id, url) },
                    onExternalAppLaunched = { msg -> viewModel.notifyMessage(msg) },
                    onBlockedRedirect = { msg -> viewModel.notifyMessage(msg) },
                    onSslWarning = { host -> viewModel.onSslWarning(host) },
                )
                webViewClient = privacyClient
                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView?, title: String?) {
                        super.onReceivedTitle(view, title)
                        privacyClient.updatePageTitle(title)
                    }

                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        viewModel.onTabProgressChanged(tab.id, newProgress)
                    }

                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request?.deny()
                        viewModel.notifyMessage("Blocked site camera/mic permission request")
                    }

                    override fun onGeolocationPermissionsShowPrompt(
                        origin: String?,
                        callback: GeolocationPermissions.Callback?,
                    ) {
                        callback?.invoke(origin, false, false)
                    }

                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean = false

                    override fun onJsAlert(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        if (viewModel.tabManager.getTab(tab.id)?.isSafeModeEnabled == true) {
                            result?.cancel()
                            return true
                        }
                        return super.onJsAlert(view, url, message, result)
                    }

                    override fun onJsConfirm(
                        view: WebView?,
                        url: String?,
                        message: String?,
                        result: JsResult?,
                    ): Boolean {
                        if (viewModel.tabManager.getTab(tab.id)?.isSafeModeEnabled == true) {
                            result?.cancel()
                            return true
                        }
                        return super.onJsConfirm(view, url, message, result)
                    }
                }
            }
        }
    }

    // Mount active tab's WebView from LRU pool only when browsing; keep Home ultra-fast
    LaunchedEffect(activeTabId) {
        val activeTab = viewModel.tabManager.getTab(activeTabId)
        val existingWebView = viewModel.tabManager.getActiveWebView(activeTabId)
        if (activeTab == null || (activeTab.isHome && existingWebView == null)) {
            webViewContainer.removeAllViews()
            return@LaunchedEffect
        }

        val (wv, wasRecreated) = viewModel.tabManager.getOrCreateWebView(activeTabId, createTabWebView)
        if (wv.parent !== webViewContainer) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            webViewContainer.removeAllViews()
            webViewContainer.addView(wv)
        }
        PrivacyWebViewClient.applyScriptGuardSettings(
            webView = wv,
            scriptGuardActive = viewModel.isEffectiveScriptGuardForCurrentTab(),
            userJavaScriptEnabled = viewModel.uiState.value.isJavaScriptEnabled,
        )
        wv.onResume()

        if (wasRecreated && !activeTab.isHome) {
            if (activeTab.url.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX)) {
                viewModel.submitInput(activeTab.url)
            } else if (activeTab.url.startsWith("http://", ignoreCase = true) ||
                activeTab.url.startsWith("https://", ignoreCase = true)
            ) {
                wv.loadUrl(activeTab.url, PrivacyWebViewClient.privacyHeaders())
            }
        }
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val item = pendingDownloadItem
        pendingDownloadItem = null
        if (granted && item != null) {
            viewModel.downloadMediaItem(item)
        } else if (!granted) {
            viewModel.notifyMessage(context.getString(R.string.storage_permission_required))
        }
    }

    val startDownloadSafely: (DetectedMediaItem) -> Unit = { item ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadItem = item
            legacyStorageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            viewModel.downloadMediaItem(item)
        }
    }

    val copyUrlToClipboard: (String) -> Unit = { url ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("D Browser URL", url))
        viewModel.notifyMessage(context.getString(R.string.url_copied))
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        }
    }

    LaunchedEffect(Unit) {
        viewModel.downloadRequests.collect { item ->
            startDownloadSafely(item)
        }
    }

    // Drive active/targeted tab WebView commands cleanly from ViewModel
    LaunchedEffect(Unit) {
        viewModel.commands.collect { command ->
            when (command) {
                is BrowserCommand.LoadUrl -> {
                    val (wv, _) = viewModel.tabManager.getOrCreateWebView(command.tabId, createTabWebView)
                    if (command.tabId == viewModel.tabManager.activeTabId.value && wv.parent !== webViewContainer) {
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        webViewContainer.removeAllViews()
                        webViewContainer.addView(wv)
                    }
                    wv.loadUrl(command.url, command.headers)
                }
                is BrowserCommand.LoadHtml -> {
                    val (wv, _) = viewModel.tabManager.getOrCreateWebView(command.tabId, createTabWebView)
                    if (command.tabId == viewModel.tabManager.activeTabId.value && wv.parent !== webViewContainer) {
                        (wv.parent as? ViewGroup)?.removeView(wv)
                        webViewContainer.removeAllViews()
                        webViewContainer.addView(wv)
                    }
                    wv.loadDataWithBaseURL(command.baseUrl, command.html, "text/html", "UTF-8", null)
                }
                is BrowserCommand.EvaluateJs -> {
                    viewModel.tabManager.getActiveWebView(command.tabId)
                        ?.evaluateJavascript(command.script, null)
                }
                is BrowserCommand.GoBack -> viewModel.tabManager.getActiveWebView(command.tabId)?.goBack()
                is BrowserCommand.GoForward -> viewModel.tabManager.getActiveWebView(command.tabId)?.goForward()
                is BrowserCommand.Reload -> viewModel.tabManager.getActiveWebView(command.tabId)?.reload()
                is BrowserCommand.StopLoading -> viewModel.tabManager.getActiveWebView(command.tabId)?.stopLoading()
                is BrowserCommand.UpdateUserAgent -> {
                    viewModel.tabManager.getActiveWebView(viewModel.tabManager.activeTabId.value)
                        ?.settings?.userAgentString = command.userAgent
                }
                is BrowserCommand.UpdateJavaScript -> {
                    viewModel.tabManager.getActiveWebView(viewModel.tabManager.activeTabId.value)
                        ?.settings?.javaScriptEnabled = command.enabled
                }
                is BrowserCommand.UpdateScriptGuard -> {
                    viewModel.tabManager.getActiveWebView(viewModel.tabManager.activeTabId.value)?.let { wv ->
                        PrivacyWebViewClient.applyScriptGuardSettings(
                            webView = wv,
                            scriptGuardActive = command.scriptGuardActive,
                            userJavaScriptEnabled = command.userJsEnabled,
                        )
                    }
                }
                BrowserCommand.WipeWebViews -> {
                    webViewContainer.removeAllViews()
                    PrivacyWebViewClient.wipeWebViewSession(null, context)
                }
            }
        }
    }

    BackHandler(
        enabled = uiState.showTabSwitcher ||
            uiState.showHistoryScreen ||
            uiState.showMediaSheet ||
            uiState.showNetworkDrawer ||
            !uiState.isHomeVisible,
    ) {
        when {
            uiState.showTabSwitcher -> viewModel.setShowTabSwitcher(false)
            uiState.showHistoryScreen -> viewModel.setShowHistoryScreen(false)
            uiState.showMediaSheet -> viewModel.setShowMediaSheet(false)
            uiState.showNetworkDrawer -> viewModel.setShowNetworkDrawer(false)
            !uiState.isHomeVisible -> viewModel.goBack()
        }
    }

    val groupedHistory = remember(historyEntries, uiState.historySearchQuery) {
        viewModel.historyManager.groupAndFilter(uiState.historySearchQuery)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = VoidBlack,
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = SlateContainerHigh,
                        contentColor = TextPrimary,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            },
            topBar = {
                BrowserTopBar(
                    addressText = uiState.addressText,
                    isHomeVisible = uiState.isHomeVisible,
                    isSearchResultsPage = uiState.isSearchResultsPage,
                    selectedCategory = uiState.selectedCategory,
                    isSecureHttps = uiState.isSecureHttps,
                    isLoading = uiState.isLoading,
                    loadProgress = uiState.loadProgress,
                    routeStatus = uiState.routeStatus,
                    isDohActive = uiState.isDohActive,
                    isSafeModeEnabled = uiState.isSafeModeEnabled,
                    isTorModeActive = uiState.isTorModeActive,
                    isTorOrbotConnected = uiState.isTorOrbotConnected,
                    isScriptGuardEnabled = uiState.effectiveScriptGuard,
                    isCurrentSiteWhitelisted = uiState.isCurrentSiteWhitelisted,
                    currentWebHost = uiState.currentWebHost,
                    blockedScriptsCount = uiState.blockedScriptsCount,
                    tabCount = tabs.size,
                    mediaCount = detectedMedia.size,
                    onAddressChange = viewModel::onAddressTextChanged,
                    onSubmit = viewModel::submitInput,
                    onSelectCategory = viewModel::selectSearchCategory,
                    onToggleWhitelistSite = viewModel::toggleWhitelistCurrentSite,
                    onNetworkDotClick = { viewModel.setShowNetworkDrawer(true) },
                    onTabBadgeClick = { viewModel.setShowTabSwitcher(true) },
                    onMediaBadgeClick = { viewModel.setShowMediaSheet(true) },
                    onBurnClick = viewModel::burnSession,
                )
            },
            bottomBar = {
                BrowserBottomBar(
                    canGoBack = uiState.canGoBack,
                    canGoForward = uiState.canGoForward,
                    isHomeVisible = uiState.isHomeVisible,
                    isLoading = uiState.isLoading,
                    isAdBlockEnabled = uiState.isAdBlockEnabled,
                    isSafeModeEnabled = uiState.isSafeModeEnabled,
                    isScriptGuardEnabled = uiState.isScriptGuardEnabled,
                    isTorModeActive = uiState.isTorModeActive,
                    blockedCount = uiState.blockedCount,
                    blockedScriptsCount = uiState.blockedScriptsCount,
                    onBack = viewModel::goBack,
                    onForward = viewModel::goForward,
                    onReloadOrStop = viewModel::reloadOrStop,
                    onHome = viewModel::goHome,
                    onToggleSafeMode = viewModel::toggleSafeMode,
                    onToggleScriptGuard = viewModel::toggleScriptGuard,
                    onToggleAdBlock = viewModel::toggleAdBlock,
                    onOpenHistory = { viewModel.setShowHistoryScreen(true) },
                    onOpenSettings = { viewModel.setShowNetworkDrawer(true) },
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(VoidBlack),
            ) {
                AndroidView(
                    factory = { webViewContainer },
                    modifier = Modifier.fillMaxSize(),
                )

                AnimatedVisibility(
                    visible = uiState.isHomeVisible,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(160)),
                ) {
                    ZeroTraceHomeScreen(
                        uiState = uiState,
                        onSubmitQuery = viewModel::submitInput,
                        onSelectCategory = viewModel::selectSearchCategory,
                        onOpenNetworkDrawer = { viewModel.setShowNetworkDrawer(true) },
                        onToggleAdBlock = viewModel::toggleAdBlock,
                        onRotateUserAgent = viewModel::rotateUserAgent,
                        onNotifyMessage = viewModel::notifyMessage,
                    )
                }

                AnimatedVisibility(
                    visible = uiState.isSearching,
                    enter = fadeIn(tween(140)),
                    exit = fadeOut(tween(140)),
                ) {
                    SearchShimmerOverlay(
                        categoryLabel = uiState.selectedCategory.label,
                        routeBadge = uiState.routeBadge,
                    )
                }

                // Non-blocking Orbot launch/install prompt banner when port 9050 is not running
                AnimatedVisibility(
                    visible = uiState.showTorOrbotPrompt,
                    enter = expandVertically(tween(160)) + fadeIn(tween(160)),
                    exit = shrinkVertically(tween(140)) + fadeOut(tween(140)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ObsidianSurface,
                        border = BorderStroke(1.dp, VioletTor.copy(alpha = 0.55f)),
                        tonalElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Security,
                                        contentDescription = null,
                                        tint = VioletTor,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.orbot_not_running_banner),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = TextPrimary,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    )
                                }
                                IconButton(onClick = viewModel::dismissTorOrbotPrompt) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.close),
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Button(
                                    onClick = viewModel::launchOrInstallOrbot,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = VioletTor,
                                        contentColor = VoidBlack,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = if (uiState.isOrbotInstalled) {
                                            stringResource(R.string.launch_orbot)
                                        } else {
                                            stringResource(R.string.install_orbot)
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                OutlinedButton(
                                    onClick = viewModel::retryTorOrbotConnection,
                                    border = BorderStroke(1.dp, VioletTor.copy(alpha = 0.55f)),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.retry),
                                        style = MaterialTheme.typography.labelMedium.copy(color = VioletTor),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Full-Screen Chrome-Style 2-Column Grid Tab Switcher
        AnimatedVisibility(
            visible = uiState.showTabSwitcher,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            TabSwitcherScreen(
                tabs = tabs,
                activeTabId = activeTabId,
                activeWebViewCount = viewModel.tabManager.activeWebViewCount,
                onDismiss = { viewModel.setShowTabSwitcher(false) },
                onSelectTab = viewModel::selectTab,
                onCloseTab = viewModel::closeTab,
                onNewTab = viewModel::createNewTab,
                onCloseAllTabs = viewModel::closeAllTabs,
            )
        }

        // Full-Screen Chrome-Style History Screen
        AnimatedVisibility(
            visible = uiState.showHistoryScreen,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            HistoryScreen(
                groupedHistory = groupedHistory,
                totalHistoryCount = historyEntries.size,
                searchQuery = uiState.historySearchQuery,
                countForRange = { range -> viewModel.historyManager.countInRange(range) },
                onSearchQueryChange = viewModel::onHistorySearchQueryChange,
                onDismiss = { viewModel.setShowHistoryScreen(false) },
                onOpenEntry = viewModel::openHistoryEntry,
                onDeleteEntry = viewModel::deleteHistoryEntry,
                onClearBrowsingData = viewModel::clearBrowsingData,
            )
        }

        // Dramatic Ember Wipe Animation Overlay
        AnimatedVisibility(
            visible = uiState.isBurning,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(240)),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                VoidBlack.copy(alpha = 0.96f),
                                EmberCoral.copy(alpha = 0.32f),
                                VoidBlack.copy(alpha = 0.96f),
                            ),
                        ),
                    ),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.LocalFireDepartment,
                        contentDescription = "Burning session",
                        tint = EmberCoral,
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Wiping Session…",
                        style = MaterialTheme.typography.headlineSmall.copy(color = EmberCoral),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "TABS • HISTORY • COOKIES • CACHE",
                        style = MaterialTheme.typography.labelSmall.copy(color = TextPrimary),
                    )
                }
            }
        }
    }

    if (uiState.showMediaSheet) {
        MediaSnifferSheet(
            items = detectedMedia,
            onDismiss = { viewModel.setShowMediaSheet(false) },
            onDownload = startDownloadSafely,
            onCopyUrl = copyUrlToClipboard,
        )
    }

    if (uiState.showNetworkDrawer) {
        NetworkPrivacyDrawer(
            uiState = uiState,
            onDismiss = { viewModel.setShowNetworkDrawer(false) },
            onSelectDoh = viewModel::setDohProvider,
            onApplyProxy = viewModel::applyProxy,
            onDisableProxy = viewModel::disableProxy,
            onLaunchWireGuard = viewModel::launchWireGuard,
            onLaunchOrbot = viewModel::launchOrbot,
            onToggleAdBlock = viewModel::toggleAdBlock,
            onToggleScriptGuard = viewModel::toggleScriptGuard,
            onToggleJavaScript = viewModel::toggleJavaScript,
            onRotateUserAgent = viewModel::rotateUserAgent,
        )
    }
}
