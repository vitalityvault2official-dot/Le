package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class MetaSearchResult(
    val title: String,
    val url: String,
    val displayDomain: String,
    val snippet: String,
    val sources: List<String>,
)

data class MetaSearchPageDelta(
    val query: String,
    val pageLoaded: Int,
    val newResults: List<MetaSearchResult>,
    val totalResults: Int,
    val hasMore: Boolean,
    val engineStatuses: Map<String, String>,
)

data class MetaSearchResponse(
    val query: String,
    val results: List<MetaSearchResult>,
    val engineStatuses: Map<String, String>,
    val page: Int = 1,
    val hasMore: Boolean = true,
)

sealed class NavigationTarget {
    data class DirectUrl(val url: String) : NavigationTarget()
    data class SearchQuery(val query: String) : NavigationTarget()
    data object Home : NavigationTarget()
}

/**
 * Privacy-respecting meta-search aggregator with true multi-page pagination
 * and infinite scroll support. Combines DuckDuckGo HTML/Lite (with hidden
 * form pagination cursors) and Mojeek (offset pagination) via OkHttp DoH/Proxy
 * with zero tracking cookies, deduplicating globally across all fetched pages.
 */
class MetaSearchEngine(private val proxyManager: ProxyManager) {

    companion object {
        const val INTERNAL_HOME_URL = "cinder://home"
        const val INTERNAL_SEARCH_PREFIX = "cinder://search?q="
        const val INTERNAL_SEARCH_MORE_URL = "cinder://search-more"

        private val DOMAIN_REGEX = Regex(
            pattern = "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d{1,5})?(/.*)?$",
        )
        private val IPV4_REGEX = Regex(
            pattern = "^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?(/.*)?$",
        )

        fun resolveInput(rawInput: String): NavigationTarget {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty() || trimmed.equals(INTERNAL_HOME_URL, ignoreCase = true)) {
                return NavigationTarget.Home
            }
            if (trimmed.startsWith(INTERNAL_SEARCH_PREFIX)) {
                val query = URLDecoder.decode(
                    trimmed.removePrefix(INTERNAL_SEARCH_PREFIX),
                    StandardCharsets.UTF_8.name(),
                )
                return NavigationTarget.SearchQuery(query)
            }
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return NavigationTarget.DirectUrl(trimmed)
            }
            if (trimmed.startsWith("localhost", ignoreCase = true) && !trimmed.contains(' ')) {
                return NavigationTarget.DirectUrl("http://$trimmed")
            }
            if (!trimmed.contains(' ') &&
                (DOMAIN_REGEX.matches(trimmed) || IPV4_REGEX.matches(trimmed))
            ) {
                return NavigationTarget.DirectUrl("https://$trimmed")
            }
            return NavigationTarget.SearchQuery(trimmed)
        }
    }

    // In-memory pagination cursor state for the current active query (wiped on Burn)
    @Volatile
    private var activeQuery: String = ""
    @Volatile
    private var currentPage: Int = 0
    @Volatile
    private var ddgNextFormParams: Map<String, String> = emptyMap()
    @Volatile
    private var ddgHasNext: Boolean = true
    @Volatile
    private var mojeekHasNext: Boolean = true

    private val seenKeys = LinkedHashSet<String>()
    private val accumulatedResults = mutableListOf<MetaSearchResult>()
    private val lastEngineStatuses = linkedMapOf<String, String>()

    fun clearSession() {
        synchronized(this) {
            activeQuery = ""
            currentPage = 0
            ddgNextFormParams = emptyMap()
            ddgHasNext = true
            mojeekHasNext = true
            seenKeys.clear()
            accumulatedResults.clear()
            lastEngineStatuses.clear()
        }
    }

    /** Executes page 1 of a fresh meta-search query and returns the full response. */
    suspend fun search(query: String): MetaSearchResponse {
        val cleanQuery = query.trim()
        synchronized(this) {
            activeQuery = cleanQuery
            currentPage = 0
            ddgNextFormParams = emptyMap()
            ddgHasNext = true
            mojeekHasNext = true
            seenKeys.clear()
            accumulatedResults.clear()
            lastEngineStatuses.clear()
        }

        val delta = loadNextPage()
        return MetaSearchResponse(
            query = cleanQuery,
            results = synchronized(this) { accumulatedResults.toList() },
            engineStatuses = delta.engineStatuses,
            page = delta.pageLoaded,
            hasMore = delta.hasMore,
        )
    }

    /** Fetches the next page (2, 3, 4...) for the active query and returns only new unique hits. */
    suspend fun loadNextPage(): MetaSearchPageDelta = withContext(Dispatchers.IO) {
        val (query, nextPage, ddgParams, allowDdg, allowMojeek) = synchronized(this@MetaSearchEngine) {
            PaginationRequest(
                query = activeQuery,
                page = currentPage + 1,
                ddgFormParams = ddgNextFormParams,
                allowDdg = ddgHasNext,
                allowMojeek = mojeekHasNext,
            )
        }

        if (query.isEmpty()) {
            return@withContext MetaSearchPageDelta("", 0, emptyList(), 0, false, emptyMap())
        }

        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())

        val (ddgOutcome, mojeekOutcome) = coroutineScope {
            val ddgDeferred = async {
                if (allowDdg) queryDuckDuckGo(encoded, nextPage, ddgParams)
                else EngineOutcome(emptyList(), "end", emptyMap(), false)
            }
            val mojeekDeferred = async {
                if (allowMojeek) queryMojeek(encoded, nextPage)
                else EngineOutcome(emptyList(), "end", emptyMap(), false)
            }
            ddgDeferred.await() to mojeekDeferred.await()
        }

        val statuses = linkedMapOf(
            "DuckDuckGo" to ddgOutcome.status,
            "Mojeek" to mojeekOutcome.status,
        )

        val newlyAdded = mutableListOf<MetaSearchResult>()
        val totalCount: Int
        val hasMore: Boolean

        synchronized(this@MetaSearchEngine) {
            currentPage = nextPage
            ddgNextFormParams = ddgOutcome.nextFormParams
            ddgHasNext = ddgOutcome.hasNext
            mojeekHasNext = mojeekOutcome.hasNext
            lastEngineStatuses.clear()
            lastEngineStatuses.putAll(statuses)

            // Interleave DDG & Mojeek results for balanced diversity
            val maxLen = maxOf(ddgOutcome.results.size, mojeekOutcome.results.size)
            for (i in 0 until maxLen) {
                ddgOutcome.results.getOrNull(i)?.let { item ->
                    val key = normalizeForDedup(item.url)
                    if (seenKeys.add(key)) {
                        accumulatedResults.add(item)
                        newlyAdded.add(item)
                    }
                }
                mojeekOutcome.results.getOrNull(i)?.let { item ->
                    val key = normalizeForDedup(item.url)
                    if (seenKeys.add(key)) {
                        accumulatedResults.add(item)
                        newlyAdded.add(item)
                    }
                }
            }

            totalCount = accumulatedResults.size
            // Allow continuing pagination if either upstream reports more or returned hits
            hasMore = (ddgHasNext || mojeekHasNext) && nextPage < 15
        }

        MetaSearchPageDelta(
            query = query,
            pageLoaded = nextPage,
            newResults = newlyAdded,
            totalResults = totalCount,
            hasMore = hasMore,
            engineStatuses = statuses,
        )
    }

    fun getAccumulatedSnapshot(): MetaSearchResponse = synchronized(this) {
        MetaSearchResponse(
            query = activeQuery,
            results = accumulatedResults.toList(),
            engineStatuses = LinkedHashMap(lastEngineStatuses),
            page = currentPage,
            hasMore = (ddgHasNext || mojeekHasNext) && currentPage < 15,
        )
    }

    private data class PaginationRequest(
        val query: String,
        val page: Int,
        val ddgFormParams: Map<String, String>,
        val allowDdg: Boolean,
        val allowMojeek: Boolean,
    )

    private data class EngineOutcome(
        val results: List<MetaSearchResult>,
        val status: String,
        val nextFormParams: Map<String, String> = emptyMap(),
        val hasNext: Boolean = false,
    )

    private fun queryDuckDuckGo(
        encodedQuery: String,
        page: Int,
        prevFormParams: Map<String, String>,
    ): EngineOutcome {
        val client = proxyManager.getOkHttpClient()
        val decodedQuery = URLDecoder.decode(encodedQuery, StandardCharsets.UTF_8.name())

        // Page 2+ uses DuckDuckGo's HTML POST pagination form tokens (or offset fallback)
        if (page > 1) {
            try {
                val formBuilder = FormBody.Builder()
                if (prevFormParams.isNotEmpty()) {
                    prevFormParams.forEach { (k, v) -> formBuilder.add(k, v) }
                } else {
                    val offset = (page - 1) * 30
                    formBuilder.add("q", decodedQuery)
                    formBuilder.add("s", offset.toString())
                    formBuilder.add("dc", (offset + 1).toString())
                    formBuilder.add("v", "l")
                    formBuilder.add("o", "json")
                    formBuilder.add("api", "d.js")
                }

                val postReq = Request.Builder()
                    .url("https://html.duckduckgo.com/html/")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", "https://html.duckduckgo.com/html/")
                    .post(formBuilder.build())
                    .build()

                client.newCall(postReq).execute().use { response ->
                    if (response.isSuccessful) {
                        val html = response.body?.string().orEmpty()
                        val (parsed, nextParams) = parseDuckDuckGoHtmlWithPagination(html)
                        if (parsed.isNotEmpty()) {
                            return EngineOutcome(
                                results = parsed,
                                status = "p$page • ${parsed.size} hits",
                                nextFormParams = nextParams,
                                hasNext = nextParams.isNotEmpty() || parsed.size >= 8,
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // Fall through to Lite fallback below
            }

            // Fallback: DuckDuckGo Lite pagination via POST offset
            return try {
                val offset = (page - 1) * 20
                val liteForm = FormBody.Builder()
                    .add("q", decodedQuery)
                    .add("s", offset.toString())
                    .build()
                val liteReq = Request.Builder()
                    .url("https://lite.duckduckgo.com/lite/")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .header("Referer", "https://lite.duckduckgo.com/lite/")
                    .post(liteForm)
                    .build()
                client.newCall(liteReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return EngineOutcome(emptyList(), "HTTP ${resp.code}", emptyMap(), false)
                    }
                    val html = resp.body?.string().orEmpty()
                    val parsed = parseDuckDuckGoLite(html)
                    EngineOutcome(
                        results = parsed,
                        status = if (parsed.isEmpty()) "end" else "p$page • ${parsed.size} hits",
                        nextFormParams = emptyMap(),
                        hasNext = parsed.size >= 8,
                    )
                }
            } catch (e: Exception) {
                EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
            }
        }

        // Page 1 GET request
        val endpoints = listOf(
            "https://html.duckduckgo.com/html/?q=$encodedQuery&kp=-1",
            "https://lite.duckduckgo.com/lite/?q=$encodedQuery",
        )
        var lastError = "unavailable"
        for (endpoint in endpoints) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "text/html,application/xhtml+xml")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", "https://duckduckgo.com/")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        lastError = "HTTP ${response.code}"
                        return@use
                    }
                    val html = response.body?.string().orEmpty()
                    if (endpoint.contains("lite.duckduckgo.com")) {
                        val parsed = parseDuckDuckGoLite(html)
                        if (parsed.isNotEmpty()) {
                            return EngineOutcome(
                                results = parsed,
                                status = "${parsed.size} hits",
                                nextFormParams = emptyMap(),
                                hasNext = parsed.size >= 8,
                            )
                        } else {
                            lastError = "0 hits"
                        }
                    } else {
                        val (parsed, nextParams) = parseDuckDuckGoHtmlWithPagination(html)
                        if (parsed.isNotEmpty()) {
                            return EngineOutcome(
                                results = parsed,
                                status = "${parsed.size} hits",
                                nextFormParams = nextParams,
                                hasNext = nextParams.isNotEmpty() || parsed.size >= 8,
                            )
                        } else {
                            lastError = "0 hits"
                        }
                    }
                }
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
            }
        }
        return EngineOutcome(emptyList(), lastError, emptyMap(), false)
    }

    private fun parseDuckDuckGoHtmlWithPagination(html: String): Pair<List<MetaSearchResult>, Map<String, String>> {
        val doc = Jsoup.parse(html)
        val items = mutableListOf<MetaSearchResult>()
        val resultBlocks = doc.select("div.result, div.results_links")
        for (block in resultBlocks) {
            if (block.hasClass("result--ad") || block.selectFirst(".badge--ad") != null) continue
            val linkEl = block.selectFirst("a.result__a") ?: continue
            val title = linkEl.text().trim()
            val rawHref = linkEl.attr("href").trim()
            val cleanUrl = unwrapDuckDuckGoRedirect(rawHref)
            if (title.isEmpty() || !isHttpUrl(cleanUrl)) continue
            if (AdBlockEngine.isBlocked(cleanUrl)) continue

            val snippet = block.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            items.add(
                MetaSearchResult(
                    title = title,
                    url = cleanUrl,
                    displayDomain = extractDisplayDomain(cleanUrl),
                    snippet = snippet,
                    sources = listOf("DDG"),
                ),
            )
        }

        // Capture DDG's hidden "Next" form parameters for true pagination
        val nextFormParams = linkedMapOf<String, String>()
        val nextForm = doc.select("div.nav-link form").lastOrNull()
            ?: doc.select("form").firstOrNull { form ->
                form.selectFirst("input[name=s]") != null &&
                    form.selectFirst("input[type=submit]")?.attr("value")?.contains("Next", ignoreCase = true) == true
            }
        if (nextForm != null) {
            for (input in nextForm.select("input[name]")) {
                val name = input.attr("name").trim()
                val value = input.attr("value")
                if (name.isNotEmpty()) {
                    nextFormParams[name] = value
                }
            }
        }

        return items to nextFormParams
    }

    private fun parseDuckDuckGoLite(html: String): List<MetaSearchResult> {
        val doc = Jsoup.parse(html)
        val items = mutableListOf<MetaSearchResult>()
        val links = doc.select("a.result-link")
        for (link in links) {
            val title = link.text().trim()
            val cleanUrl = unwrapDuckDuckGoRedirect(link.attr("href").trim())
            if (title.isEmpty() || !isHttpUrl(cleanUrl)) continue
            if (AdBlockEngine.isBlocked(cleanUrl)) continue

            val snippet = link.parent()?.parent()?.nextElementSibling()
                ?.selectFirst("td.result-snippet")?.text()?.trim().orEmpty()

            items.add(
                MetaSearchResult(
                    title = title,
                    url = cleanUrl,
                    displayDomain = extractDisplayDomain(cleanUrl),
                    snippet = snippet,
                    sources = listOf("DDG"),
                ),
            )
        }
        return items
    }

    private fun queryMojeek(encodedQuery: String, page: Int): EngineOutcome {
        return try {
            val startOffset = ((page - 1) * 10) + 1
            val url = if (page <= 1) {
                "https://www.mojeek.com/search?q=$encodedQuery&safe=0"
            } else {
                "https://www.mojeek.com/search?q=$encodedQuery&safe=0&s=$startOffset"
            }

            val client = proxyManager.getOkHttpClient()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${response.code}", emptyMap(), false)
                }
                val html = response.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()
                for (block in doc.select("ul.results-standard > li")) {
                    val linkEl = block.selectFirst("a.title") ?: continue
                    val title = linkEl.text().trim()
                    val cleanUrl = linkEl.attr("href").trim()
                    if (title.isEmpty() || !isHttpUrl(cleanUrl)) continue
                    if (AdBlockEngine.isBlocked(cleanUrl)) continue

                    val snippet = block.selectFirst("p.s")?.text()?.trim().orEmpty()
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = cleanUrl,
                            displayDomain = extractDisplayDomain(cleanUrl),
                            snippet = snippet,
                            sources = listOf("Mojeek"),
                        ),
                    )
                }

                val hasNextLink = doc.select("a.pagination__next, a:contains(Next)").isNotEmpty()
                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "end" else "p$page • ${items.size} hits",
                    hasNext = hasNextLink || items.size >= 8,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    private fun unwrapDuckDuckGoRedirect(href: String): String {
        val normalized = if (href.startsWith("//")) "https:$href" else href
        return try {
            val uri = URI(normalized)
            val query = uri.rawQuery ?: return normalized
            val params = query.split("&")
            for (param in params) {
                val pair = param.split("=", limit = 2)
                if (pair.size == 2 && pair[0] == "uddg") {
                    return URLDecoder.decode(pair[1], StandardCharsets.UTF_8.name())
                }
            }
            normalized
        } catch (_: Exception) {
            normalized
        }
    }

    private fun isHttpUrl(url: String): Boolean {
        return url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
    }

    private fun extractDisplayDomain(url: String): String {
        return try {
            val uri = URI(url)
            val host = uri.host?.removePrefix("www.").orEmpty()
            val path = uri.path?.takeIf { it.length > 1 }?.let {
                if (it.length > 36) it.take(36) + "…" else it
            }.orEmpty()
            host + path
        } catch (_: Exception) {
            url.take(48)
        }
    }

    private fun normalizeForDedup(url: String): String {
        return url.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
            .trimEnd('/')
            .lowercase()
    }

    /** Renders individual result cards HTML so page 2, 3, 4... can append seamlessly in-place. */
    fun renderResultCardsHtml(results: List<MetaSearchResult>): String {
        return results.joinToString("\n") { result ->
            val badges = result.sources.joinToString("") { src ->
                val cls = if (src == "DDG") "src-ddg" else "src-mojeek"
                """<span class="src $cls">${escapeHtml(src)}</span>"""
            }
            val snippetHtml = if (result.snippet.isNotBlank()) {
                """<p class="snippet">${escapeHtml(result.snippet)}</p>"""
            } else {
                ""
            }
            """
            <a class="card" href="${escapeHtml(result.url)}">
              <div class="meta">
                <span class="domain">${escapeHtml(result.displayDomain)}</span>
                <span class="badges">$badges</span>
              </div>
              <div class="title">${escapeHtml(result.title)}</div>
              $snippetHtml
            </a>
            """.trimIndent()
        }
    }

    fun renderStatusChipsHtml(engineStatuses: Map<String, String>, totalCount: Int, page: Int): String {
        val totalChip = """<span class="chip"><span class="dot" style="background:#38BDF8"></span>$totalCount results • Page $page</span>"""
        val engineChips = engineStatuses.entries.joinToString("") { (engine, status) ->
            val ok = status.contains("hits") && !status.startsWith("0 ")
            val dotColor = if (ok) "#22E5A0" else "#FBBF24"
            """<span class="chip"><span class="dot" style="background:$dotColor"></span>${escapeHtml(engine)}: ${escapeHtml(status)}</span>"""
        }
        return totalChip + engineChips
    }

    /**
     * Renders an ultra-fast, ad-free obsidian dark HTML results page supporting
     * both automatic Infinite Scroll and manual "Load More Results" pagination.
     */
    fun renderResultsHtml(response: MetaSearchResponse, routeBadge: String): String {
        val safeQuery = escapeHtml(response.query)
        val statusChips = renderStatusChipsHtml(response.engineStatuses, response.results.size, response.page)

        val cardsHtml = if (response.results.isEmpty()) {
            """
            <div class="empty">
              <div class="empty-title">No unfiltered results returned</div>
              <div class="empty-sub">Your DNS/proxy endpoint may be rate-limited by upstream engines. Try switching DoH provider, toggling a proxy, or opening directly below.</div>
              <div class="fallback-links">
                <a class="fallback-btn" href="https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(response.query, "UTF-8")}">Open DDG Lite directly</a>
                <a class="fallback-btn" href="https://www.mojeek.com/search?q=${URLEncoder.encode(response.query, "UTF-8")}">Open Mojeek directly</a>
              </div>
            </div>
            """.trimIndent()
        } else {
            renderResultCardsHtml(response.results)
        }

        val loadMoreDisplay = if (response.hasMore && response.results.isNotEmpty()) "block" else "none"
        val endDisplay = if (!response.hasMore && response.results.isNotEmpty()) "block" else "none"

        return """
        <!DOCTYPE html>
        <html lang="en">
        <head>
          <meta charset="utf-8"/>
          <meta name="viewport" content="width=device-width,initial-scale=1"/>
          <style>
            :root { color-scheme: dark; }
            * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
            body {
              margin: 0;
              padding: 16px 14px 56px;
              background: #090C10;
              color: #F1F5F9;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            }
            .hdr {
              padding: 12px 14px;
              border-radius: 14px;
              background: #10151C;
              border: 1px solid #1F2A37;
              margin-bottom: 14px;
            }
            .hdr-top {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 8px;
              margin-bottom: 8px;
            }
            .eyebrow {
              font-family: monospace;
              font-size: 10px;
              letter-spacing: 1px;
              color: #22E5A0;
              text-transform: uppercase;
            }
            .route {
              font-family: monospace;
              font-size: 10px;
              color: #38BDF8;
              background: #0E2F44;
              padding: 2px 7px;
              border-radius: 99px;
            }
            .q {
              font-size: 18px;
              font-weight: 700;
              color: #F1F5F9;
              word-break: break-word;
            }
            .chips {
              display: flex;
              flex-wrap: wrap;
              gap: 6px;
              margin-top: 10px;
            }
            .chip {
              display: inline-flex;
              align-items: center;
              gap: 5px;
              font-family: monospace;
              font-size: 10px;
              color: #94A3B8;
              background: #161D26;
              border: 1px solid #2A3646;
              padding: 4px 8px;
              border-radius: 99px;
            }
            .dot {
              width: 6px;
              height: 6px;
              border-radius: 50%;
              display: inline-block;
            }
            .card {
              display: block;
              text-decoration: none;
              background: #10151C;
              border: 1px solid #1F2A37;
              border-radius: 14px;
              padding: 13px 14px;
              margin-bottom: 10px;
            }
            .card:active {
              background: #161D26;
              border-color: #22E5A0;
            }
            .meta {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 8px;
              margin-bottom: 5px;
            }
            .domain {
              font-family: monospace;
              font-size: 11px;
              color: #22E5A0;
              overflow: hidden;
              text-overflow: ellipsis;
              white-space: nowrap;
            }
            .badges { display: flex; gap: 4px; flex-shrink: 0; }
            .src {
              font-family: monospace;
              font-size: 9px;
              font-weight: 600;
              padding: 2px 6px;
              border-radius: 6px;
            }
            .src-ddg { color: #FF5C3A; background: #3E1912; }
            .src-mojeek { color: #38BDF8; background: #0E2F44; }
            .title {
              font-size: 15px;
              font-weight: 600;
              line-height: 1.32;
              color: #F1F5F9;
              margin-bottom: 5px;
            }
            .snippet {
              margin: 0;
              font-size: 13px;
              line-height: 1.45;
              color: #94A3B8;
            }
            .load-more-btn {
              display: block;
              width: 100%;
              text-align: center;
              text-decoration: none;
              margin: 14px 0 8px;
              padding: 13px 16px;
              border-radius: 12px;
              background: #161D26;
              border: 1px solid #22E5A0;
              color: #22E5A0;
              font-weight: 600;
              font-size: 14px;
              cursor: pointer;
            }
            .load-more-btn.loading {
              border-color: #2A3646;
              color: #94A3B8;
            }
            .end-banner {
              text-align: center;
              font-family: monospace;
              font-size: 11px;
              color: #64748B;
              padding: 14px 0;
            }
            .empty {
              background: #10151C;
              border: 1px solid #2A3646;
              border-radius: 16px;
              padding: 24px 18px;
              text-align: center;
            }
            .empty-title {
              font-size: 16px;
              font-weight: 600;
              color: #F1F5F9;
              margin-bottom: 8px;
            }
            .empty-sub {
              font-size: 13px;
              color: #94A3B8;
              line-height: 1.5;
              margin-bottom: 16px;
            }
            .fallback-links {
              display: flex;
              flex-direction: column;
              gap: 8px;
            }
            .fallback-btn {
              display: block;
              text-decoration: none;
              padding: 11px 14px;
              border-radius: 10px;
              background: #161D26;
              border: 1px solid #2A3646;
              color: #38BDF8;
              font-weight: 600;
              font-size: 13px;
            }
            .foot {
              text-align: center;
              font-family: monospace;
              font-size: 10px;
              color: #64748B;
              margin-top: 10px;
            }
          </style>
        </head>
        <body>
          <div class="hdr">
            <div class="hdr-top">
              <span class="eyebrow">ZERO-TRACE META-SEARCH • INFINITE SCROLL</span>
              <span class="route">${escapeHtml(routeBadge)}</span>
            </div>
            <div class="q">$safeQuery</div>
            <div class="chips" id="cinder-chips">$statusChips</div>
          </div>

          <div id="cinder-results">
            $cardsHtml
          </div>

          <a id="cinder-load-more" class="load-more-btn" href="$INTERNAL_SEARCH_MORE_URL" style="display:$loadMoreDisplay;">
            Load More Results
          </a>
          <div id="cinder-end" class="end-banner" style="display:$endDisplay;">
            End of unfiltered results
          </div>
          <div class="foot">Cinder stripped tracking redirects and sponsored ads.</div>

          <script>
            (function() {
              var loading = false;
              var hasMore = ${if (response.hasMore && response.results.isNotEmpty()) "true" else "false"};
              var btn = document.getElementById('cinder-load-more');
              var endEl = document.getElementById('cinder-end');
              var container = document.getElementById('cinder-results');
              var chipsEl = document.getElementById('cinder-chips');

              function triggerMore() {
                if (loading || !hasMore) return;
                loading = true;
                if (btn) {
                  btn.classList.add('loading');
                  btn.textContent = 'Loading next page from DDG + Mojeek…';
                }
                location.href = '$INTERNAL_SEARCH_MORE_URL';
              }

              window.__cinderAppendResults = function(newHtml, newChipsHtml, moreAvailable) {
                loading = false;
                hasMore = !!moreAvailable;
                if (newHtml && container) {
                  var tmp = document.createElement('div');
                  tmp.innerHTML = newHtml;
                  while (tmp.firstChild) {
                    container.appendChild(tmp.firstChild);
                  }
                }
                if (newChipsHtml && chipsEl) {
                  chipsEl.innerHTML = newChipsHtml;
                }
                if (btn) {
                  btn.classList.remove('loading');
                  btn.textContent = 'Load More Results';
                  btn.style.display = hasMore ? 'block' : 'none';
                }
                if (endEl) {
                  endEl.style.display = hasMore ? 'none' : 'block';
                }
              };

              window.addEventListener('scroll', function() {
                if (!hasMore || loading) return;
                var scrollPos = window.innerHeight + window.scrollY;
                var threshold = document.documentElement.scrollHeight - 280;
                if (scrollPos >= threshold) {
                  triggerMore();
                }
              }, { passive: true });
            })();
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    private fun escapeHtml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
    }
}
