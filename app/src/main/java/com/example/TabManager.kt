package com.example

import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

data class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "New Tab",
    val url: String = MetaSearchEngine.INTERNAL_HOME_URL,
    val lastVisitedTime: Long = System.currentTimeMillis(),
    val isSleeping: Boolean = false,
    val isSafeModeEnabled: Boolean = false,
) {
    val isHome: Boolean
        get() = url.isBlank() || url.equals(MetaSearchEngine.INTERNAL_HOME_URL, ignoreCase = true)

    val shortDomain: String
        get() = when {
            isHome -> "cinder://home"
            url.startsWith(MetaSearchEngine.INTERNAL_SEARCH_PREFIX) -> "Meta-Search"
            url.startsWith("https://cinder.local") -> "Meta-Search"
            else -> runCatching {
                Uri.parse(url).host?.removePrefix("www.")?.ifBlank { url.take(28) }
            }.getOrNull() ?: url.take(28)
        }
}

/**
 * Manages unlimited open tabs (99+, 200+, etc.) backed by an LRU
 * (Least Recently Used) Active WebView Pool that keeps only the most
 * recent [MAX_ACTIVE_WEBVIEWS] WebView instances alive in RAM to prevent OOM crashes.
 *
 * Older background tabs are automatically put to sleep (saving id, title, url,
 * lastVisitedTime) and seamlessly woken/reloaded when switched back to.
 */
class TabManager(
    private val maxActiveWebViews: Int = DEFAULT_MAX_ACTIVE_WEBVIEWS,
) {
    companion object {
        const val DEFAULT_MAX_ACTIVE_WEBVIEWS = 4

        fun formatTabBadge(count: Int): String = when {
            count <= 0 -> "1"
            count > 99 -> "99+"
            else -> count.toString()
        }
    }

    private val initialTab = BrowserTab()

    private val _tabs = MutableStateFlow(listOf(initialTab))
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(initialTab.id)
    val activeTabId: StateFlow<String> = _activeTabId.asStateFlow()

    // Access-ordered LRU map keeping at most [maxActiveWebViews] live WebViews in RAM
    private val webViewPool = object : LinkedHashMap<String, WebView>(
        maxActiveWebViews + 2,
        0.75f,
        true,
    ) {}

    val activeTab: BrowserTab
        get() {
            val currentId = _activeTabId.value
            val list = _tabs.value
            return list.firstOrNull { it.id == currentId } ?: list.first()
        }

    val activeWebViewCount: Int
        get() = synchronized(webViewPool) { webViewPool.size }

    fun getTab(tabId: String): BrowserTab? = _tabs.value.firstOrNull { it.id == tabId }

    fun getActiveWebView(tabId: String): WebView? = synchronized(webViewPool) {
        webViewPool[tabId]
    }

    /**
     * Returns the live WebView for [tabId] if awake, or creates one via [factory],
     * stores it in the LRU pool, and evicts/sleeps the oldest background tab if over limit.
     *
     * Returns Pair(webView, wasRecreatedFromSleep).
     */
    fun getOrCreateWebView(
        tabId: String,
        factory: (BrowserTab) -> WebView,
    ): Pair<WebView, Boolean> {
        val existing = synchronized(webViewPool) { webViewPool[tabId] }
        if (existing != null) {
            markSleeping(tabId, false)
            return existing to false
        }

        val tab = getTab(tabId) ?: activeTab
        val created = factory(tab)
        val evictedIds = mutableListOf<String>()
        val evictedViews = mutableListOf<WebView>()

        synchronized(webViewPool) {
            webViewPool[tabId] = created
            // Evict least-recently-used background tabs exceeding pool limit
            val iterator = webViewPool.entries.iterator()
            while (webViewPool.size > maxActiveWebViews && iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key != tabId && entry.key != _activeTabId.value) {
                    evictedIds.add(entry.key)
                    evictedViews.add(entry.value)
                    iterator.remove()
                }
            }
        }

        evictedViews.forEach { destroyWebViewSafely(it) }
        evictedIds.forEach { markSleeping(it, true) }
        markSleeping(tabId, false)

        return created to true
    }

    fun createNewTab(
        initialUrl: String = MetaSearchEngine.INTERNAL_HOME_URL,
        title: String = if (initialUrl == MetaSearchEngine.INTERNAL_HOME_URL) "New Tab" else initialUrl,
        select: Boolean = true,
    ): BrowserTab {
        val newTab = BrowserTab(
            title = title,
            url = initialUrl,
            lastVisitedTime = System.currentTimeMillis(),
            isSleeping = !select,
        )
        _tabs.update { current -> current + newTab }
        if (select) {
            _activeTabId.value = newTab.id
        }
        return newTab
    }

    fun switchToTab(tabId: String): BrowserTab? {
        val target = getTab(tabId) ?: return null
        val now = System.currentTimeMillis()
        _tabs.update { list ->
            list.map { if (it.id == tabId) it.copy(lastVisitedTime = now) else it }
        }
        // Touch LRU entry so it becomes most recently used
        synchronized(webViewPool) { webViewPool[tabId] }
        _activeTabId.value = tabId
        return getTab(tabId)
    }

    fun closeTab(tabId: String): BrowserTab {
        val removedView = synchronized(webViewPool) { webViewPool.remove(tabId) }
        if (removedView != null) {
            destroyWebViewSafely(removedView)
        }

        val currentTabs = _tabs.value
        val index = currentTabs.indexOfFirst { it.id == tabId }
        val remaining = currentTabs.filterNot { it.id == tabId }

        if (remaining.isEmpty()) {
            val fresh = BrowserTab()
            _tabs.value = listOf(fresh)
            _activeTabId.value = fresh.id
            return fresh
        }

        _tabs.value = remaining
        if (_activeTabId.value == tabId) {
            val nextIdx = (index - 1).coerceIn(0, remaining.lastIndex)
            _activeTabId.value = remaining[nextIdx].id
        }
        return activeTab
    }

    fun closeAllTabs(): BrowserTab {
        destroyAllWebViews()
        val fresh = BrowserTab()
        _tabs.value = listOf(fresh)
        _activeTabId.value = fresh.id
        return fresh
    }

    fun updateTabMetadata(
        tabId: String,
        url: String? = null,
        title: String? = null,
        isSafeModeEnabled: Boolean? = null,
        touchTime: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        _tabs.update { list ->
            list.map { tab ->
                if (tab.id == tabId) {
                    val nextUrl = url ?: tab.url
                    val nextTitle = when {
                        !title.isNullOrBlank() && title != "about:blank" -> title
                        nextUrl.equals(MetaSearchEngine.INTERNAL_HOME_URL, ignoreCase = true) -> "New Tab"
                        else -> tab.title
                    }
                    tab.copy(
                        url = nextUrl,
                        title = nextTitle,
                        isSafeModeEnabled = isSafeModeEnabled ?: tab.isSafeModeEnabled,
                        lastVisitedTime = if (touchTime) now else tab.lastVisitedTime,
                    )
                } else {
                    tab
                }
            }
        }
    }

    fun clearAllCaches() {
        val views = synchronized(webViewPool) { webViewPool.values.toList() }
        views.forEach { wv ->
            runCatching { wv.clearCache(true) }
        }
    }

    /** Proactively sleeps background tabs under OS memory pressure to prevent OOM crashes. */
    fun sleepBackgroundTabs() {
        val activeId = _activeTabId.value
        val toSleepIds = mutableListOf<String>()
        val toSleepViews = mutableListOf<WebView>()

        synchronized(webViewPool) {
            val iterator = webViewPool.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key != activeId) {
                    toSleepIds.add(entry.key)
                    toSleepViews.add(entry.value)
                    iterator.remove()
                }
            }
        }

        toSleepViews.forEach { destroyWebViewSafely(it) }
        toSleepIds.forEach { markSleeping(it, true) }
    }

    fun destroyAllWebViews() {
        val views = synchronized(webViewPool) {
            val copy = webViewPool.values.toList()
            webViewPool.clear()
            copy
        }
        views.forEach { destroyWebViewSafely(it) }
        _tabs.update { list -> list.map { it.copy(isSleeping = true) } }
    }

    private fun markSleeping(tabId: String, sleeping: Boolean) {
        _tabs.update { list ->
            list.map { if (it.id == tabId) it.copy(isSleeping = sleeping) else it }
        }
    }

    private fun destroyWebViewSafely(webView: WebView) {
        runCatching {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.stopLoading()
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
        }
    }
}
