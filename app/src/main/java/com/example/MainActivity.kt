package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.BrowserBottomBar
import com.example.ui.components.BrowserTopBar
import com.example.ui.components.MediaSnifferSheet
import com.example.ui.components.NetworkPrivacyDrawer
import com.example.ui.components.ZeroTraceHomeScreen
import com.example.ui.theme.CinderTheme
import com.example.ui.theme.CyberMint
import com.example.ui.theme.EmberCoral
import com.example.ui.theme.SlateContainerHigh
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.VoidBlack

class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )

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

    override fun onDestroy() {
        if (isFinishing) {
            // Wipe all session cookies, cache, storage & WebStorage automatically on exit
            PrivacyWebViewClient.wipeWebViewSession(null, applicationContext)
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
    val detectedMedia by viewModel.detectedMedia.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var pendingDownloadItem by remember { mutableStateOf<DetectedMediaItem?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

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
        clipboard?.setPrimaryClip(ClipData.newPlainText("Cinder URL", url))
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

    LaunchedEffect(webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        viewModel.commands.collect { command ->
            when (command) {
                is BrowserCommand.LoadUrl -> wv.loadUrl(command.url, command.headers)
                is BrowserCommand.LoadHtml -> wv.loadDataWithBaseURL(
                    command.baseUrl,
                    command.html,
                    "text/html",
                    "UTF-8",
                    null,
                )
                is BrowserCommand.EvaluateJs -> wv.evaluateJavascript(command.script, null)
                BrowserCommand.GoBack -> wv.goBack()
                BrowserCommand.GoForward -> wv.goForward()
                BrowserCommand.Reload -> wv.reload()
                BrowserCommand.StopLoading -> wv.stopLoading()
                is BrowserCommand.UpdateUserAgent -> wv.settings.userAgentString = command.userAgent
                is BrowserCommand.UpdateJavaScript -> wv.settings.javaScriptEnabled = command.enabled
                BrowserCommand.WipeWebView -> PrivacyWebViewClient.wipeWebViewSession(wv, context)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.attachWebView(null)
        }
    }

    BackHandler(enabled = uiState.showMediaSheet || uiState.showNetworkDrawer || !uiState.isHomeVisible) {
        when {
            uiState.showMediaSheet -> viewModel.setShowMediaSheet(false)
            uiState.showNetworkDrawer -> viewModel.setShowNetworkDrawer(false)
            !uiState.isHomeVisible -> viewModel.goBack()
        }
    }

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
                isSecureHttps = uiState.isSecureHttps,
                isLoading = uiState.isLoading,
                loadProgress = uiState.loadProgress,
                routeStatus = uiState.routeStatus,
                isDohActive = uiState.isDohActive,
                isSafeModeEnabled = uiState.isSafeModeEnabled,
                mediaCount = detectedMedia.size,
                onAddressChange = viewModel::onAddressTextChanged,
                onSubmit = viewModel::submitInput,
                onNetworkDotClick = { viewModel.setShowNetworkDrawer(true) },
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
                blockedCount = uiState.blockedCount,
                onBack = viewModel::goBack,
                onForward = viewModel::goForward,
                onReloadOrStop = viewModel::reloadOrStop,
                onHome = viewModel::goHome,
                onToggleSafeMode = viewModel::toggleSafeMode,
                onToggleAdBlock = viewModel::toggleAdBlock,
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
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(AndroidColor.parseColor("#090C10"))
                        PrivacyWebViewClient.configureZeroTraceWebView(
                            webView = this,
                            userAgent = uiState.userAgentValue,
                            javaScriptEnabled = uiState.isJavaScriptEnabled,
                        )
                        webViewClient = PrivacyWebViewClient(
                            context = ctx,
                            isAdBlockEnabled = { viewModel.uiState.value.isAdBlockEnabled },
                            isSafeModeEnabled = { viewModel.uiState.value.isSafeModeEnabled },
                            mediaSniffer = viewModel.mediaSniffer,
                            onBlockedIncrement = { viewModel.onBlockedIncrement() },
                            onPageStartedCallback = { url -> viewModel.onPageStarted(url) },
                            onPageFinishedCallback = { url, title ->
                                viewModel.onPageFinished(url, title)
                            },
                            onInternalNavigation = { url -> viewModel.handleInternalNavigation(url) },
                            onExternalAppLaunched = { msg -> viewModel.notifyMessage(msg) },
                            onSslWarning = { host -> viewModel.onSslWarning(host) },
                        )
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                viewModel.onProgressChanged(newProgress)
                            }

                            // Automatically deny all untrusted hardware/media permission prompts
                            override fun onPermissionRequest(request: PermissionRequest?) {
                                request?.deny()
                                viewModel.notifyMessage("Blocked site camera/mic permission request")
                            }

                            // Automatically deny all geolocation prompts
                            override fun onGeolocationPermissionsShowPrompt(
                                origin: String?,
                                callback: GeolocationPermissions.Callback?,
                            ) {
                                callback?.invoke(origin, false, false)
                            }
                        }
                        viewModel.attachWebView(this)
                        webViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Zero-Trace Home Overlay
            AnimatedVisibility(
                visible = uiState.isHomeVisible,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(160)),
            ) {
                ZeroTraceHomeScreen(
                    uiState = uiState,
                    onSubmitQuery = viewModel::submitInput,
                    onOpenNetworkDrawer = { viewModel.setShowNetworkDrawer(true) },
                    onToggleAdBlock = viewModel::toggleAdBlock,
                    onRotateUserAgent = viewModel::rotateUserAgent,
                )
            }

            // Meta-Search Aggregator In-Flight Overlay (initial query only; pagination appends inline)
            AnimatedVisibility(
                visible = uiState.isSearching,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(VoidBlack.copy(alpha = 0.94f)),
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                        ) {
                            CircularProgressIndicator(
                                color = CyberMint,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(34.dp),
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Querying DDG + Mojeek",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Zero cookies • ${uiState.routeBadge}",
                                style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                            )
                        }
                    }
                }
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
                            text = "RAM • COOKIES • STORAGE • HISTORY",
                            style = MaterialTheme.typography.labelSmall.copy(color = TextPrimary),
                        )
                    }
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
            onToggleJavaScript = viewModel::toggleJavaScript,
            onRotateUserAgent = viewModel::rotateUserAgent,
        )
    }
}
