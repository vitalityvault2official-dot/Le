package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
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

data class MetaSearchResponse(
    val query: String,
    val results: List<MetaSearchResult>,
    val engineStatuses: Map<String, String>,
)

sealed class NavigationTarget {
    data class DirectUrl(val url: String) : NavigationTarget()
    data class SearchQuery(val query: String) : NavigationTarget()
    data object Home : NavigationTarget()
}

/**
 * Privacy-respecting meta-search aggregator querying DuckDuckGo HTML/Lite
 * and Mojeek via OkHttp (DoH / Proxy aware) with zero tracking cookies.
 * Parses results with Jsoup and renders an ultra-fast, ad-free dark HTML page.
 */
class MetaSearchEngine(private val proxyManager: ProxyManager) {

    companion object {
        const val INTERNAL_HOME_URL = "cinder://home"
        const val INTERNAL_SEARCH_PREFIX = "cinder://search?q="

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

    suspend fun search(query: String): MetaSearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext MetaSearchResponse(cleanQuery, emptyList(), emptyMap())
        }

        val encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8.name())

        val (ddgOutcome, mojeekOutcome) = coroutineScope {
            val ddgDeferred = async { queryDuckDuckGo(encoded) }
            val mojeekDeferred = async { queryMojeek(encoded) }
            ddgDeferred.await() to mojeekDeferred.await()
        }

        val statuses = linkedMapOf(
            "DuckDuckGo" to ddgOutcome.status,
            "Mojeek" to mojeekOutcome.status,
        )

        // Merge & deduplicate by normalized URL
        val merged = linkedMapOf<String, MetaSearchResult>()
        val allResults = ddgOutcome.results + mojeekOutcome.results
        for (item in allResults) {
            val key = normalizeForDedup(item.url)
            val existing = merged[key]
            if (existing == null) {
                merged[key] = item
            } else {
                val mergedSources = (existing.sources + item.sources).distinct()
                val betterSnippet = if (existing.snippet.length >= item.snippet.length) {
                    existing.snippet
                } else {
                    item.snippet
                }
                merged[key] = existing.copy(
                    snippet = betterSnippet,
                    sources = mergedSources,
                )
            }
        }

        MetaSearchResponse(
            query = cleanQuery,
            results = merged.values.toList(),
            engineStatuses = statuses,
        )
    }

    private data class EngineOutcome(
        val results: List<MetaSearchResult>,
        val status: String,
    )

    private fun queryDuckDuckGo(encodedQuery: String): EngineOutcome {
        val client = proxyManager.getOkHttpClient()
        // Try DuckDuckGo HTML endpoint first, then fall back to Lite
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
                    val parsed = if (endpoint.contains("lite.duckduckgo.com")) {
                        parseDuckDuckGoLite(html)
                    } else {
                        parseDuckDuckGoHtml(html)
                    }
                    if (parsed.isNotEmpty()) {
                        return EngineOutcome(parsed, "${parsed.size} hits")
                    } else {
                        lastError = "0 hits"
                    }
                }
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
            }
        }
        return EngineOutcome(emptyList(), lastError)
    }

    private fun parseDuckDuckGoHtml(html: String): List<MetaSearchResult> {
        val doc = Jsoup.parse(html)
        val items = mutableListOf<MetaSearchResult>()
        val resultBlocks = doc.select("div.result, div.results_links")
        for (block in resultBlocks) {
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
            if (items.size >= 18) break
        }
        return items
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
            if (items.size >= 18) break
        }
        return items
    }

    private fun queryMojeek(encodedQuery: String): EngineOutcome {
        return try {
            val client = proxyManager.getOkHttpClient()
            val request = Request.Builder()
                .url("https://www.mojeek.com/search?q=$encodedQuery&safe=0")
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${response.code}")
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
                    if (items.size >= 15) break
                }
                EngineOutcome(items, if (items.isEmpty()) "0 hits" else "${items.size} hits")
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName)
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

    /**
     * Renders an ultra-fast, zero-JavaScript, ad-free obsidian dark HTML results page
     * directly inside the WebView.
     */
    fun renderResultsHtml(response: MetaSearchResponse, routeBadge: String): String {
        val safeQuery = escapeHtml(response.query)
        val statusChips = response.engineStatuses.entries.joinToString("") { (engine, status) ->
            val ok = status.contains("hits") && !status.startsWith("0 ")
            val dotColor = if (ok) "#22E5A0" else "#FBBF24"
            """<span class="chip"><span class="dot" style="background:$dotColor"></span>${escapeHtml(engine)}: ${escapeHtml(status)}</span>"""
        }

        val cardsHtml = if (response.results.isEmpty()) {
            """
            <div class="empty">
              <div class="empty-title">No unfiltered results returned</div>
              <div class="empty-sub">Your DNS/proxy endpoint may be rate-limited by upstream engines. Try switching DoH provider, toggling a proxy, or entering a direct URL above.</div>
              <div class="fallback-links">
                <a class="fallback-btn" href="https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(response.query, "UTF-8")}">Open DDG Lite directly</a>
                <a class="fallback-btn" href="https://www.mojeek.com/search?q=${URLEncoder.encode(response.query, "UTF-8")}">Open Mojeek directly</a>
              </div>
            </div>
            """.trimIndent()
        } else {
            response.results.joinToString("\n") { result ->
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
              padding: 16px 14px 48px;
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
              margin-top: 18px;
            }
          </style>
        </head>
        <body>
          <div class="hdr">
            <div class="hdr-top">
              <span class="eyebrow">ZERO-TRACE META-SEARCH • NO JS • NO ADS</span>
              <span class="route">${escapeHtml(routeBadge)}</span>
            </div>
            <div class="q">$safeQuery</div>
            <div class="chips">$statusChips</div>
          </div>
          $cardsHtml
          <div class="foot">Cinder stripped all tracking redirects, cookies, and sponsored ads.</div>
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
