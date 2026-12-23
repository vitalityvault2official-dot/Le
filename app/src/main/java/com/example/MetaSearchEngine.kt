package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class SearchCategory(
    val label: String,
    val hintText: String,
    val badgeText: String?,
    val queryTag: String,
) {
    ALL(
        label = "All",
        hintText = "Ask DDG + Mojeek or enter URL…",
        badgeText = null,
        queryTag = "all",
    ),
    VIDEOS(
        label = "Videos",
        hintText = "Search direct videos…",
        badgeText = "VIDEO",
        queryTag = "videos",
    ),
    IMAGES(
        label = "Images",
        hintText = "Search images…",
        badgeText = "IMAGE",
        queryTag = "images",
    ),
    PDF(
        label = "PDF",
        hintText = "Search direct PDF files…",
        badgeText = "PDF",
        queryTag = "pdf",
    ),
    MUSIC(
        label = "Music",
        hintText = "Search music & audio…",
        badgeText = "MUSIC",
        queryTag = "music",
    );

    companion object {
        fun fromTag(tag: String?): SearchCategory {
            return entries.firstOrNull { it.queryTag.equals(tag, ignoreCase = true) } ?: ALL
        }
    }
}

data class MetaSearchResult(
    val title: String,
    val url: String,
    val displayDomain: String,
    val snippet: String,
    val sources: List<String>,
    val categoryBadge: String? = null,
    val thumbnailUrl: String? = null,
    val isDirectDownloadable: Boolean = false,
)

data class MetaSearchPageDelta(
    val query: String,
    val category: SearchCategory,
    val pageLoaded: Int,
    val newResults: List<MetaSearchResult>,
    val totalResults: Int,
    val hasMore: Boolean,
    val engineStatuses: Map<String, String>,
)

data class MetaSearchResponse(
    val query: String,
    val category: SearchCategory,
    val results: List<MetaSearchResult>,
    val engineStatuses: Map<String, String>,
    val page: Int = 1,
    val hasMore: Boolean = true,
)

sealed class NavigationTarget {
    data class DirectUrl(val url: String) : NavigationTarget()
    data class SearchQuery(val query: String, val category: SearchCategory? = null) : NavigationTarget()
    data object Home : NavigationTarget()
}

/**
 * Privacy-respecting, category-aware meta-search aggregator with true multi-page
 * pagination and infinite scroll support.
 *
 * Routes queries across DuckDuckGo HTML/Lite, DuckDuckGo Images (vqd/i.js), and
 * Mojeek Web/Images via OkHttp DoH/Proxy with zero tracking cookies.
 */
class MetaSearchEngine(private val proxyManager: ProxyManager) {

    companion object {
        const val INTERNAL_HOME_URL = "cinder://home"
        const val INTERNAL_SEARCH_PREFIX = "cinder://search?q="
        const val INTERNAL_SEARCH_MORE_URL = "cinder://search-more"
        const val INTERNAL_DOWNLOAD_PREFIX = "cinder://download?url="

        private val DOMAIN_REGEX = Regex(
            pattern = "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d{1,5})?(/.*)?$",
        )
        private val IPV4_REGEX = Regex(
            pattern = "^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?(/.*)?$",
        )

        fun buildSearchInternalUrl(query: String, category: SearchCategory): String {
            val encodedQ = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            return "${INTERNAL_SEARCH_PREFIX}$encodedQ&cat=${category.queryTag}"
        }

        fun resolveInput(rawInput: String): NavigationTarget {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty() || trimmed.equals(INTERNAL_HOME_URL, ignoreCase = true)) {
                return NavigationTarget.Home
            }
            if (trimmed.startsWith(INTERNAL_SEARCH_PREFIX)) {
                val queryPart = trimmed.removePrefix(INTERNAL_SEARCH_PREFIX)
                val rawQ = queryPart.substringBefore("&cat=")
                val rawCat = if (queryPart.contains("&cat=")) {
                    queryPart.substringAfter("&cat=").substringBefore("&")
                } else {
                    null
                }
                val decodedQ = URLDecoder.decode(rawQ, StandardCharsets.UTF_8.name())
                val cat = rawCat?.let { SearchCategory.fromTag(it) }
                return NavigationTarget.SearchQuery(decodedQ, cat)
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
            return NavigationTarget.SearchQuery(trimmed, null)
        }
    }

    // In-memory pagination cursor state for the current active query (wiped on Burn)
    @Volatile
    private var activeQuery: String = ""
    @Volatile
    private var activeCategory: SearchCategory = SearchCategory.ALL
    @Volatile
    private var currentPage: Int = 0
    @Volatile
    private var ddgNextFormParams: Map<String, String> = emptyMap()
    @Volatile
    private var ddgImageVqd: String? = null
    @Volatile
    private var ddgImageNextOffset: Int = 0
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
            activeCategory = SearchCategory.ALL
            currentPage = 0
            ddgNextFormParams = emptyMap()
            ddgImageVqd = null
            ddgImageNextOffset = 0
            ddgHasNext = true
            mojeekHasNext = true
            seenKeys.clear()
            accumulatedResults.clear()
            lastEngineStatuses.clear()
        }
    }

    /** Executes page 1 of a fresh category-aware meta-search query. */
    suspend fun search(
        query: String,
        category: SearchCategory = SearchCategory.ALL,
    ): MetaSearchResponse {
        val cleanQuery = query.trim()
        synchronized(this) {
            activeQuery = cleanQuery
            activeCategory = category
            currentPage = 0
            ddgNextFormParams = emptyMap()
            ddgImageVqd = null
            ddgImageNextOffset = 0
            ddgHasNext = true
            mojeekHasNext = true
            seenKeys.clear()
            accumulatedResults.clear()
            lastEngineStatuses.clear()
        }

        val delta = loadNextPage()
        return MetaSearchResponse(
            query = cleanQuery,
            category = category,
            results = synchronized(this) { accumulatedResults.toList() },
            engineStatuses = delta.engineStatuses,
            page = delta.pageLoaded,
            hasMore = delta.hasMore,
        )
    }

    /** Fetches page 2, 3, 4... for the active query & category, returning only new unique hits. */
    suspend fun loadNextPage(): MetaSearchPageDelta = withContext(Dispatchers.IO) {
        val req = synchronized(this@MetaSearchEngine) {
            PaginationRequest(
                query = activeQuery,
                category = activeCategory,
                page = currentPage + 1,
                ddgFormParams = ddgNextFormParams,
                ddgImageVqd = ddgImageVqd,
                ddgImageOffset = ddgImageNextOffset,
                allowDdg = ddgHasNext,
                allowMojeek = mojeekHasNext,
            )
        }

        if (req.query.isEmpty()) {
            return@withContext MetaSearchPageDelta(
                "", req.category, 0, emptyList(), 0, false, emptyMap(),
            )
        }

        if (req.category == SearchCategory.IMAGES) {
            return@withContext loadImageSearchPage(req)
        }

        val effectiveQuery = buildEffectiveQuery(req.query, req.category)
        val encodedEffective = URLEncoder.encode(effectiveQuery, StandardCharsets.UTF_8.name())

        val (ddgOutcome, mojeekOutcome) = coroutineScope {
            val ddgDeferred = async {
                if (req.allowDdg) {
                    queryDuckDuckGo(encodedEffective, req.page, req.ddgFormParams, req.category)
                } else {
                    EngineOutcome(emptyList(), "end", emptyMap(), false)
                }
            }
            val mojeekDeferred = async {
                if (req.allowMojeek) {
                    queryMojeek(encodedEffective, req.page, req.category)
                } else {
                    EngineOutcome(emptyList(), "end", emptyMap(), false)
                }
            }
            ddgDeferred.await() to mojeekDeferred.await()
        }

        val statuses = linkedMapOf(
            "DuckDuckGo" to ddgOutcome.status,
            "Mojeek" to mojeekOutcome.status,
        )

        val rawCombined = mutableListOf<MetaSearchResult>()
        val maxLen = maxOf(ddgOutcome.results.size, mojeekOutcome.results.size)
        for (i in 0 until maxLen) {
            ddgOutcome.results.getOrNull(i)?.let { rawCombined.add(it) }
            mojeekOutcome.results.getOrNull(i)?.let { rawCombined.add(it) }
        }

        // Apply category prioritization/enrichment
        val processed = postProcessByCategory(rawCombined, req.category)

        val newlyAdded = mutableListOf<MetaSearchResult>()
        val totalCount: Int
        val hasMore: Boolean

        synchronized(this@MetaSearchEngine) {
            currentPage = req.page
            ddgNextFormParams = ddgOutcome.nextFormParams
            ddgHasNext = ddgOutcome.hasNext
            mojeekHasNext = mojeekOutcome.hasNext
            lastEngineStatuses.clear()
            lastEngineStatuses.putAll(statuses)

            for (item in processed) {
                val key = normalizeForDedup(item.url)
                if (seenKeys.add(key)) {
                    accumulatedResults.add(item)
                    newlyAdded.add(item)
                }
            }

            totalCount = accumulatedResults.size
            hasMore = (ddgHasNext || mojeekHasNext) && req.page < 15
        }

        MetaSearchPageDelta(
            query = req.query,
            category = req.category,
            pageLoaded = req.page,
            newResults = newlyAdded,
            totalResults = totalCount,
            hasMore = hasMore,
            engineStatuses = statuses,
        )
    }

    private suspend fun loadImageSearchPage(req: PaginationRequest): MetaSearchPageDelta {
        val encoded = URLEncoder.encode(req.query, StandardCharsets.UTF_8.name())
        val (ddgOutcome, mojeekOutcome) = coroutineScope {
            val ddgDeferred = async {
                if (req.allowDdg) queryDuckDuckGoImages(req.query, encoded, req.page, req.ddgImageVqd, req.ddgImageOffset)
                else ImageEngineOutcome(emptyList(), "end", null, 0, false)
            }
            val mojeekDeferred = async {
                if (req.allowMojeek) queryMojeekImages(encoded, req.page)
                else EngineOutcome(emptyList(), "end", emptyMap(), false)
            }
            ddgDeferred.await() to mojeekDeferred.await()
        }

        val statuses = linkedMapOf(
            "DDG Images" to ddgOutcome.status,
            "Mojeek Images" to mojeekOutcome.status,
        )

        val newlyAdded = mutableListOf<MetaSearchResult>()
        val totalCount: Int
        val hasMore: Boolean

        synchronized(this@MetaSearchEngine) {
            currentPage = req.page
            ddgImageVqd = ddgOutcome.vqd ?: ddgImageVqd
            ddgImageNextOffset = ddgOutcome.nextOffset
            ddgHasNext = ddgOutcome.hasNext
            mojeekHasNext = mojeekOutcome.hasNext
            lastEngineStatuses.clear()
            lastEngineStatuses.putAll(statuses)

            val maxLen = maxOf(ddgOutcome.results.size, mojeekOutcome.results.size)
            for (i in 0 until maxLen) {
                ddgOutcome.results.getOrNull(i)?.let { item ->
                    val key = normalizeForDedup(item.thumbnailUrl ?: item.url)
                    if (seenKeys.add(key)) {
                        accumulatedResults.add(item)
                        newlyAdded.add(item)
                    }
                }
                mojeekOutcome.results.getOrNull(i)?.let { item ->
                    val key = normalizeForDedup(item.thumbnailUrl ?: item.url)
                    if (seenKeys.add(key)) {
                        accumulatedResults.add(item)
                        newlyAdded.add(item)
                    }
                }
            }

            totalCount = accumulatedResults.size
            hasMore = (ddgHasNext || mojeekHasNext) && req.page < 15
        }

        return MetaSearchPageDelta(
            query = req.query,
            category = SearchCategory.IMAGES,
            pageLoaded = req.page,
            newResults = newlyAdded,
            totalResults = totalCount,
            hasMore = hasMore,
            engineStatuses = statuses,
        )
    }

    private fun buildEffectiveQuery(rawQuery: String, category: SearchCategory): String {
        val clean = rawQuery.trim()
        return when (category) {
            SearchCategory.ALL -> clean
            SearchCategory.PDF -> {
                if (clean.contains("filetype:pdf", ignoreCase = true)) clean
                else "$clean filetype:pdf"
            }
            SearchCategory.VIDEOS -> {
                "$clean (site:youtube.com OR site:vimeo.com OR site:dailymotion.com OR site:archive.org OR mp4 OR webm)"
            }
            SearchCategory.MUSIC -> {
                "$clean (mp3 OR audio OR song OR site:soundcloud.com OR site:bandcamp.com OR site:archive.org/details/audio)"
            }
            SearchCategory.IMAGES -> clean
        }
    }

    private fun postProcessByCategory(
        items: List<MetaSearchResult>,
        category: SearchCategory,
    ): List<MetaSearchResult> {
        if (category == SearchCategory.ALL) return items

        return when (category) {
            SearchCategory.PDF -> {
                val decorated = items.map { item ->
                    val lower = item.url.lowercase(Locale.ROOT)
                    val isDirectPdf = lower.endsWith(".pdf") ||
                        lower.contains(".pdf?") ||
                        lower.contains(".pdf#")
                    item.copy(
                        categoryBadge = "PDF",
                        isDirectDownloadable = isDirectPdf ||
                            item.title.contains("[PDF]", ignoreCase = true) ||
                            item.snippet.contains("pdf", ignoreCase = true),
                    )
                }
                // Prioritize direct .pdf links first
                decorated.sortedByDescending { item ->
                    val lower = item.url.lowercase(Locale.ROOT)
                    when {
                        lower.endsWith(".pdf") || lower.contains(".pdf?") -> 2
                        item.title.contains("pdf", ignoreCase = true) -> 1
                        else -> 0
                    }
                }
            }
            SearchCategory.VIDEOS -> items.map { item ->
                val lower = item.url.lowercase(Locale.ROOT)
                val isDirectFile = lower.endsWith(".mp4") || lower.contains(".mp4?") ||
                    lower.endsWith(".webm") || lower.contains(".webm?") ||
                    lower.endsWith(".m3u8") || lower.contains(".m3u8?")
                item.copy(
                    categoryBadge = "VIDEO",
                    isDirectDownloadable = isDirectFile,
                )
            }
            SearchCategory.MUSIC -> items.map { item ->
                val lower = item.url.lowercase(Locale.ROOT)
                val isDirectAudio = lower.endsWith(".mp3") || lower.contains(".mp3?") ||
                    lower.endsWith(".flac") || lower.endsWith(".ogg") || lower.endsWith(".wav")
                item.copy(
                    categoryBadge = "MUSIC",
                    isDirectDownloadable = isDirectAudio,
                )
            }
            SearchCategory.IMAGES -> items.map { it.copy(categoryBadge = "IMAGE") }
            SearchCategory.ALL -> items
        }
    }

    private data class PaginationRequest(
        val query: String,
        val category: SearchCategory,
        val page: Int,
        val ddgFormParams: Map<String, String>,
        val ddgImageVqd: String?,
        val ddgImageOffset: Int,
        val allowDdg: Boolean,
        val allowMojeek: Boolean,
    )

    private data class EngineOutcome(
        val results: List<MetaSearchResult>,
        val status: String,
        val nextFormParams: Map<String, String> = emptyMap(),
        val hasNext: Boolean = false,
    )

    private data class ImageEngineOutcome(
        val results: List<MetaSearchResult>,
        val status: String,
        val vqd: String?,
        val nextOffset: Int,
        val hasNext: Boolean,
    )

    private fun queryDuckDuckGoImages(
        rawQuery: String,
        encodedQuery: String,
        page: Int,
        cachedVqd: String?,
        offset: Int,
    ): ImageEngineOutcome {
        val client = proxyManager.getOkHttpClient()
        try {
            val vqd = cachedVqd ?: fetchDdgVqd(client, encodedQuery)
            if (!vqd.isNullOrBlank()) {
                val apiUrl = "https://duckduckgo.com/i.js?l=us-en&o=json&q=$encodedQuery&vqd=$vqd&f=,,,&p=1&s=$offset"
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .header("Referer", "https://duckduckgo.com/")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val jsonText = resp.body?.string().orEmpty()
                        val root = JSONObject(jsonText)
                        val arr = root.optJSONArray("results")
                        val items = mutableListOf<MetaSearchResult>()
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val obj = arr.optJSONObject(i) ?: continue
                                val imgUrl = obj.optString("image").trim()
                                val thumbUrl = obj.optString("thumbnail").trim().ifEmpty { imgUrl }
                                val sourceUrl = obj.optString("url").trim().ifEmpty { imgUrl }
                                val title = obj.optString("title").trim().ifEmpty { rawQuery }
                                val width = obj.optInt("width", 0)
                                val height = obj.optInt("height", 0)
                                val dims = if (width > 0 && height > 0) "${width}×${height}" else ""
                                if (!isHttpUrl(imgUrl) || AdBlockEngine.isBlocked(imgUrl)) continue
                                items.add(
                                    MetaSearchResult(
                                        title = title,
                                        url = sourceUrl,
                                        displayDomain = extractDisplayDomain(sourceUrl),
                                        snippet = dims,
                                        sources = listOf("DDG"),
                                        categoryBadge = "IMAGE",
                                        thumbnailUrl = thumbUrl,
                                        isDirectDownloadable = true,
                                    ),
                                )
                            }
                        }
                        if (items.isNotEmpty()) {
                            val nextOff = offset + items.size
                            val hasNext = root.optString("next").isNotBlank() || items.size >= 15
                            return ImageEngineOutcome(
                                results = items,
                                status = "p$page • ${items.size} imgs",
                                vqd = vqd,
                                nextOffset = nextOff,
                                hasNext = hasNext,
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to Wikimedia Commons / web image fallback
        }

        // Fallback: Wikimedia Commons open media image search API (reliable, zero-tracking, DoH-safe)
        return try {
            val apiOffset = (page - 1) * 20
            val commonsUrl =
                "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrnamespace=6&gsrsearch=$encodedQuery&gsrlimit=20&gsroffset=$apiOffset&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=480&format=json"
            val req = Request.Builder()
                .url(commonsUrl)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return ImageEngineOutcome(emptyList(), "HTTP ${resp.code}", null, offset, false)
                }
                val body = resp.body?.string().orEmpty()
                val root = JSONObject(body)
                val pages = root.optJSONObject("query")?.optJSONObject("pages")
                val items = mutableListOf<MetaSearchResult>()
                if (pages != null) {
                    val keys = pages.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val pageObj = pages.optJSONObject(key) ?: continue
                        val title = pageObj.optString("title").removePrefix("File:").trim()
                        val infoArr = pageObj.optJSONArray("imageinfo") ?: continue
                        val info = infoArr.optJSONObject(0) ?: continue
                        val mime = info.optString("mime").lowercase(Locale.ROOT)
                        if (!mime.startsWith("image/")) continue
                        val fullUrl = info.optString("url").trim()
                        val thumbUrl = info.optString("thumburl").trim().ifEmpty { fullUrl }
                        val w = info.optInt("width", 0)
                        val h = info.optInt("height", 0)
                        if (!isHttpUrl(fullUrl)) continue
                        items.add(
                            MetaSearchResult(
                                title = title,
                                url = fullUrl,
                                displayDomain = "commons.wikimedia.org",
                                snippet = if (w > 0 && h > 0) "${w}×${h}" else "",
                                sources = listOf("Commons"),
                                categoryBadge = "IMAGE",
                                thumbnailUrl = thumbUrl,
                                isDirectDownloadable = true,
                            ),
                        )
                    }
                }
                ImageEngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 imgs" else "p$page • ${items.size} imgs",
                    vqd = cachedVqd,
                    nextOffset = offset + items.size,
                    hasNext = items.size >= 12,
                )
            }
        } catch (e: Exception) {
            ImageEngineOutcome(emptyList(), e.javaClass.simpleName, cachedVqd, offset, false)
        }
    }

    private fun fetchDdgVqd(client: okhttp3.OkHttpClient, encodedQuery: String): String? {
        return try {
            val req = Request.Builder()
                .url("https://duckduckgo.com/?q=$encodedQuery&iax=images&ia=images")
                .header("Accept", "text/html,application/xhtml+xml")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = resp.body?.string().orEmpty()
                Regex("""vqd=['"]([0-9-]+)['"]""").find(html)?.groupValues?.get(1)
                    ?: Regex("""vqd=([0-9-]+)""").find(html)?.groupValues?.get(1)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryMojeekImages(encodedQuery: String, page: Int): EngineOutcome {
        return try {
            val startOffset = ((page - 1) * 16) + 1
            val url = if (page <= 1) {
                "https://www.mojeek.com/images?q=$encodedQuery"
            } else {
                "https://www.mojeek.com/images?q=$encodedQuery&s=$startOffset"
            }
            val client = proxyManager.getOkHttpClient()
            val req = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${resp.code}", emptyMap(), false)
                }
                val html = resp.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()
                for (el in doc.select("a.image-link, div.image-result, ul.images-grid li")) {
                    val link = if (el.tagName() == "a") el else el.selectFirst("a[href]")
                    val img = el.selectFirst("img") ?: continue
                    val thumb = img.attr("data-src").ifBlank { img.attr("src") }.trim()
                    val normalizedThumb = if (thumb.startsWith("//")) "https:$thumb" else thumb
                    val href = link?.attr("href")?.trim().orEmpty().ifBlank { normalizedThumb }
                    val resolvedHref = if (href.startsWith("/")) "https://www.mojeek.com$href" else href
                    val title = img.attr("alt").trim().ifEmpty { "Image result" }
                    if (!isHttpUrl(normalizedThumb) || AdBlockEngine.isBlocked(normalizedThumb)) continue
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = if (isHttpUrl(resolvedHref)) resolvedHref else normalizedThumb,
                            displayDomain = extractDisplayDomain(normalizedThumb),
                            snippet = "",
                            sources = listOf("Mojeek"),
                            categoryBadge = "IMAGE",
                            thumbnailUrl = normalizedThumb,
                            isDirectDownloadable = true,
                        ),
                    )
                }
                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 imgs" else "p$page • ${items.size} imgs",
                    hasNext = items.size >= 10,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    private fun queryDuckDuckGo(
        encodedQuery: String,
        page: Int,
        prevFormParams: Map<String, String>,
        category: SearchCategory,
    ): EngineOutcome {
        val client = proxyManager.getOkHttpClient()
        val decodedQuery = URLDecoder.decode(encodedQuery, StandardCharsets.UTF_8.name())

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
                        val (parsed, nextParams) = parseDuckDuckGoHtmlWithPagination(html, category)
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
                // Fall through to Lite
            }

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
                    val parsed = parseDuckDuckGoLite(html, category)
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
                        val parsed = parseDuckDuckGoLite(html, category)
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
                        val (parsed, nextParams) = parseDuckDuckGoHtmlWithPagination(html, category)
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

    private fun parseDuckDuckGoHtmlWithPagination(
        html: String,
        category: SearchCategory,
    ): Pair<List<MetaSearchResult>, Map<String, String>> {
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
                    categoryBadge = category.badgeText,
                ),
            )
        }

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

    private fun parseDuckDuckGoLite(
        html: String,
        category: SearchCategory,
    ): List<MetaSearchResult> {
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
                    categoryBadge = category.badgeText,
                ),
            )
        }
        return items
    }

    private fun queryMojeek(
        encodedQuery: String,
        page: Int,
        category: SearchCategory,
    ): EngineOutcome {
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
                            categoryBadge = category.badgeText,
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

    fun renderResultCardsHtml(
        results: List<MetaSearchResult>,
        category: SearchCategory = activeCategory,
    ): String {
        if (category == SearchCategory.IMAGES) {
            return results.joinToString("\n") { result ->
                val thumb = result.thumbnailUrl ?: result.url
                val dlHref = INTERNAL_DOWNLOAD_PREFIX + URLEncoder.encode(thumb, StandardCharsets.UTF_8.name())
                val dimsTag = if (result.snippet.isNotBlank()) {
                    """<span class="img-dims">${escapeHtml(result.snippet)}</span>"""
                } else {
                    ""
                }
                """
                <div class="img-card">
                  <a class="img-thumb-wrap" href="${escapeHtml(result.url)}">
                    <img class="img-thumb" src="${escapeHtml(thumb)}" loading="lazy" alt="${escapeHtml(result.title)}"/>
                    $dimsTag
                  </a>
                  <div class="img-meta">
                    <a class="img-title" href="${escapeHtml(result.url)}">${escapeHtml(result.title)}</a>
                    <div class="img-foot">
                      <span class="domain">${escapeHtml(result.displayDomain)}</span>
                      <a class="dl-btn" href="$dlHref">Save</a>
                    </div>
                  </div>
                </div>
                """.trimIndent()
            }
        }

        return results.joinToString("\n") { result ->
            val catBadge = result.categoryBadge?.let { badge ->
                val cls = when (badge) {
                    "PDF" -> "cat-pdf"
                    "VIDEO" -> "cat-video"
                    "MUSIC" -> "cat-music"
                    else -> "cat-default"
                }
                """<span class="cat $cls">${escapeHtml(badge)}</span>"""
            }.orEmpty()

            val srcBadges = result.sources.joinToString("") { src ->
                val cls = if (src == "DDG") "src-ddg" else "src-mojeek"
                """<span class="src $cls">${escapeHtml(src)}</span>"""
            }

            val snippetHtml = if (result.snippet.isNotBlank()) {
                """<p class="snippet">${escapeHtml(result.snippet)}</p>"""
            } else {
                ""
            }

            val showDownload = result.isDirectDownloadable ||
                result.categoryBadge == "PDF" &&
                (result.url.lowercase(Locale.ROOT).contains(".pdf") ||
                    result.title.contains("pdf", ignoreCase = true))

            val actionBarHtml = if (showDownload || result.categoryBadge == "VIDEO" || result.categoryBadge == "MUSIC") {
                val dlHref = INTERNAL_DOWNLOAD_PREFIX + URLEncoder.encode(result.url, StandardCharsets.UTF_8.name())
                val primaryText = if (result.categoryBadge == "VIDEO") "Play / Open" else "Open"
                val dlButton = if (showDownload) {
                    """<a class="dl-btn" href="$dlHref">Download</a>"""
                } else {
                    ""
                }
                """
                <div class="card-actions">
                  <a class="open-btn" href="${escapeHtml(result.url)}">$primaryText</a>
                  $dlButton
                </div>
                """.trimIndent()
            } else {
                ""
            }

            """
            <div class="card">
              <a class="card-link" href="${escapeHtml(result.url)}">
                <div class="meta">
                  <span class="domain">${escapeHtml(result.displayDomain)}</span>
                  <span class="badges">$catBadge$srcBadges</span>
                </div>
                <div class="title">${escapeHtml(result.title)}</div>
                $snippetHtml
              </a>
              $actionBarHtml
            </div>
            """.trimIndent()
        }
    }

    fun renderStatusChipsHtml(
        engineStatuses: Map<String, String>,
        totalCount: Int,
        page: Int,
    ): String {
        val totalChip = """<span class="chip"><span class="dot" style="background:#38BDF8"></span>$totalCount results • Page $page</span>"""
        val engineChips = engineStatuses.entries.joinToString("") { (engine, status) ->
            val ok = (status.contains("hits") || status.contains("imgs")) &&
                !status.startsWith("0 ")
            val dotColor = if (ok) "#22E5A0" else "#FBBF24"
            """<span class="chip"><span class="dot" style="background:$dotColor"></span>${escapeHtml(engine)}: ${escapeHtml(status)}</span>"""
        }
        return totalChip + engineChips
    }

    /**
     * Renders an ultra-fast, ad-free obsidian dark HTML results page supporting
     * interactive Category Filter Chips, 2-column dark Image Grid, PDF/Video/Music
     * badges & direct Download links, and automatic Infinite Scroll.
     */
    fun renderResultsHtml(response: MetaSearchResponse, routeBadge: String): String {
        val safeQuery = escapeHtml(response.query)
        val statusChips = renderStatusChipsHtml(
            response.engineStatuses,
            response.results.size,
            response.page,
        )

        val categoryBarHtml = SearchCategory.entries.joinToString("") { cat ->
            val activeCls = if (cat == response.category) "cat-pill active" else "cat-pill"
            val href = buildSearchInternalUrl(response.query, cat)
            """<a class="$activeCls" href="${escapeHtml(href)}">${escapeHtml(cat.label)}</a>"""
        }

        val containerClass = if (response.category == SearchCategory.IMAGES && response.results.isNotEmpty()) {
            "img-grid"
        } else {
            "results-list"
        }

        val cardsHtml = if (response.results.isEmpty()) {
            """
            <div class="empty">
              <div class="empty-title">No unfiltered ${escapeHtml(response.category.label.lowercase(Locale.ROOT))} results returned</div>
              <div class="empty-sub">Your DNS/proxy endpoint may be rate-limited or this query has no matches in ${escapeHtml(response.category.label)}. Switch filter chips above or open directly below.</div>
              <div class="fallback-links">
                <a class="fallback-btn" href="https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(response.query, "UTF-8")}">Open DDG Lite directly</a>
                <a class="fallback-btn" href="https://www.mojeek.com/search?q=${URLEncoder.encode(response.query, "UTF-8")}">Open Mojeek directly</a>
              </div>
            </div>
            """.trimIndent()
        } else {
            renderResultCardsHtml(response.results, response.category)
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
              padding: 14px 14px 56px;
              background: #090C10;
              color: #F1F5F9;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            }
            .cat-bar {
              display: flex;
              gap: 8px;
              overflow-x: auto;
              padding: 2px 0 12px;
              scrollbar-width: none;
            }
            .cat-bar::-webkit-scrollbar { display: none; }
            .cat-pill {
              flex-shrink: 0;
              text-decoration: none;
              font-size: 12px;
              font-weight: 600;
              color: #94A3B8;
              background: #10151C;
              border: 1px solid #1F2A37;
              padding: 7px 14px;
              border-radius: 99px;
            }
            .cat-pill.active {
              color: #22E5A0;
              background: #104031;
              border-color: #22E5A0;
              box-shadow: 0 0 10px rgba(34,229,160,0.22);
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
              background: #10151C;
              border: 1px solid #1F2A37;
              border-radius: 14px;
              padding: 13px 14px;
              margin-bottom: 10px;
            }
            .card-link {
              display: block;
              text-decoration: none;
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
            .src, .cat {
              font-family: monospace;
              font-size: 9px;
              font-weight: 700;
              padding: 2px 6px;
              border-radius: 6px;
            }
            .src-ddg { color: #FF5C3A; background: #3E1912; }
            .src-mojeek { color: #38BDF8; background: #0E2F44; }
            .cat-pdf { color: #22E5A0; background: #104031; border: 1px solid rgba(34,229,160,0.4); }
            .cat-video { color: #38BDF8; background: #0E2F44; border: 1px solid rgba(56,189,248,0.4); }
            .cat-music { color: #A78BFA; background: #291F47; border: 1px solid rgba(167,139,250,0.4); }
            .cat-default { color: #F1F5F9; background: #1E2733; }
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
            .card-actions {
              display: flex;
              gap: 8px;
              margin-top: 10px;
              padding-top: 9px;
              border-top: 1px solid #1F2A37;
            }
            .open-btn, .dl-btn {
              display: inline-block;
              text-decoration: none;
              font-family: monospace;
              font-size: 11px;
              font-weight: 600;
              padding: 6px 12px;
              border-radius: 8px;
            }
            .open-btn {
              color: #F1F5F9;
              background: #161D26;
              border: 1px solid #2A3646;
            }
            .dl-btn {
              color: #090C10;
              background: #22E5A0;
            }
            /* Responsive Dark-Mode Image Grid */
            .img-grid {
              display: grid;
              grid-template-columns: repeat(2, minmax(0, 1fr));
              gap: 10px;
            }
            .img-card {
              background: #10151C;
              border: 1px solid #1F2A37;
              border-radius: 14px;
              overflow: hidden;
              display: flex;
              flex-direction: column;
            }
            .img-thumb-wrap {
              position: relative;
              display: block;
              background: #161D26;
              aspect-ratio: 4 / 3;
              overflow: hidden;
            }
            .img-thumb {
              width: 100%;
              height: 100%;
              object-fit: cover;
              display: block;
            }
            .img-dims {
              position: absolute;
              right: 6px;
              bottom: 6px;
              font-family: monospace;
              font-size: 9px;
              color: #F1F5F9;
              background: rgba(9,12,16,0.82);
              padding: 2px 5px;
              border-radius: 5px;
            }
            .img-meta {
              padding: 8px 9px 10px;
              display: flex;
              flex-direction: column;
              gap: 6px;
            }
            .img-title {
              text-decoration: none;
              font-size: 12px;
              font-weight: 600;
              color: #F1F5F9;
              display: -webkit-box;
              -webkit-line-clamp: 2;
              -webkit-box-orient: vertical;
              overflow: hidden;
            }
            .img-foot {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 6px;
            }
            .img-foot .domain { font-size: 10px; }
            .img-foot .dl-btn { padding: 4px 8px; font-size: 10px; }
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
          <div class="cat-bar">$categoryBarHtml</div>

          <div class="hdr">
            <div class="hdr-top">
              <span class="eyebrow">ZERO-TRACE • ${escapeHtml(response.category.label.uppercase(Locale.ROOT))} SEARCH</span>
              <span class="route">${escapeHtml(routeBadge)}</span>
            </div>
            <div class="q">$safeQuery</div>
            <div class="chips" id="cinder-chips">$statusChips</div>
          </div>

          <div id="cinder-results" class="$containerClass">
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
                  btn.textContent = 'Loading next page…';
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
