package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class SearchCategory(
    val label: String,
    val hintText: String,
    val badgeText: String?,
    val queryTag: String,
) {
    ALL(
        label = "All",
        hintText = "Search or type URL",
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
    ),
    TOR(
        label = "Tor",
        hintText = "Search via Tor Shield (zero-JS)…",
        badgeText = "TOR",
        queryTag = "tor",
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
 * Parallel zero-trace meta-search aggregator querying 6 privacy-respecting search
 * engines simultaneously with a ~3.5s per-engine timeout:
 *  1. DuckDuckGo HTML / Lite
 *  2. Mojeek
 *  3. Brave Search (HTML)
 *  4. Startpage (HTML)
 *  5. Qwant Lite
 *  6. SearXNG public JSON/HTML fallback
 *
 * Strips tracking cookies/redirects, routes over DoH/Proxy, deduplicates by URL,
 * enforces strict keyword-matching relevance scoring, supports infinite scroll pagination,
 * and renders a clean Google Chrome Dark Mode search results layout.
 */
class MetaSearchEngine(private val proxyManager: ProxyManager) {

    companion object {
        const val INTERNAL_HOME_URL = "cinder://home"
        const val INTERNAL_SEARCH_PREFIX = "cinder://search?q="
        const val INTERNAL_SEARCH_MORE_URL = "cinder://search-more"
        const val INTERNAL_DOWNLOAD_PREFIX = "cinder://download?url="

        private const val ENGINE_TIMEOUT_MS = 3_500L

        private val DOMAIN_REGEX = Regex(
            pattern = "^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d{1,5})?(/.*)?$",
        )
        private val IPV4_REGEX = Regex(
            pattern = "^(\\d{1,3}\\.){3}\\d{1,3}(:\\d{1,5})?(/.*)?$",
        )

        private val STOP_WORDS = setOf(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "being",
            "in", "on", "at", "to", "for", "of", "by", "with", "from", "as",
            "or", "and", "not", "it", "its", "this", "that", "these", "those",
            "what", "how", "why", "when", "where", "who", "which", "do", "does",
            "did", "can", "could", "will", "would", "should", "about", "into",
            "over", "after", "you", "your", "my",
        )

        private val GENERIC_MODIFIER_WORDS = setOf(
            "download", "downloads", "apk", "apks", "app", "apps",
            "hack", "hacks", "mod", "mods", "free", "pdf",
            "video", "videos", "song", "songs", "mp3", "online",
            "latest", "new", "2024", "2025", "2026",
        )

        private val WORD_TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")

        private val SEARXNG_INSTANCES = listOf(
            "https://searx.be",
            "https://priv.au",
            "https://search.sapti.me",
        )

        data class QueryProfile(
            val normalizedPhrase: String,
            val allMeaningfulWords: List<String>,
            val mandatoryCoreTerms: List<String>,
            val modifierTerms: List<String>,
        )

        fun buildSearchInternalUrl(query: String, category: SearchCategory): String {
            val encodedQ = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            return "${INTERNAL_SEARCH_PREFIX}$encodedQ&cat=${category.queryTag}"
        }

        fun buildDownloadInternalUrl(url: String, title: String? = null): String {
            val encodedUrl = URLEncoder.encode(url, StandardCharsets.UTF_8.name())
            val titlePart = title?.trim()?.takeIf { it.isNotEmpty() }?.let {
                "&title=${URLEncoder.encode(it.take(120), StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            return "${INTERNAL_DOWNLOAD_PREFIX}$encodedUrl$titlePart"
        }

        fun analyzeQuery(rawQuery: String): QueryProfile {
            val cleaned = rawQuery
                .replace(Regex("(?i)\\b(?:site|filetype|ext|intitle|inurl):\\S+"), " ")
                .replace(Regex("\\b(?:OR|AND|NOT)\\b"), " ")
                .replace(Regex("(?i)['’]s\\b"), "")
                .lowercase(Locale.ROOT)

            val rawTokens = WORD_TOKEN_REGEX.findAll(cleaned)
                .map { it.value }
                .toList()

            val filteredTokens = rawTokens
                .filter { it.length >= 2 || it.all { ch -> ch.isDigit() } }
                .ifEmpty { rawTokens }

            val meaningful = filteredTokens
                .filterNot { it in STOP_WORDS }
                .distinct()
                .ifEmpty { filteredTokens.distinct() }

            val nonGeneric = meaningful.filterNot { it in GENERIC_MODIFIER_WORDS }

            val mandatoryCore = when {
                // Preserve leading compound brand/subject pairs like "free fire" before "hack apk"
                nonGeneric.size == 1 && meaningful.size >= 2 -> {
                    val subjectIdx = meaningful.indexOf(nonGeneric[0])
                    if (subjectIdx == 1 && meaningful[0] == "free") {
                        listOf("free", nonGeneric[0])
                    } else {
                        nonGeneric
                    }
                }
                nonGeneric.isNotEmpty() -> {
                    if (nonGeneric.size <= 5) nonGeneric else nonGeneric.take(4)
                }
                else -> meaningful.take(2)
            }

            val mandatorySet = mandatoryCore.toSet()
            val modifiers = meaningful.filterNot { it in mandatorySet }

            return QueryProfile(
                normalizedPhrase = meaningful.joinToString(" "),
                allMeaningfulWords = meaningful,
                mandatoryCoreTerms = mandatoryCore,
                modifierTerms = modifiers,
            )
        }

        fun extractSignificantKeywords(rawQuery: String): List<String> {
            return analyzeQuery(rawQuery).allMeaningfulWords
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

    // In-memory pagination cursor state for the active session query (wiped on Burn)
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
    @Volatile
    private var braveHasNext: Boolean = true
    @Volatile
    private var startpageHasNext: Boolean = true
    @Volatile
    private var qwantHasNext: Boolean = true
    @Volatile
    private var searxHasNext: Boolean = true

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
            braveHasNext = true
            startpageHasNext = true
            qwantHasNext = true
            searxHasNext = true
            seenKeys.clear()
            accumulatedResults.clear()
            lastEngineStatuses.clear()
        }
    }

    private fun fastSearchClient(): OkHttpClient {
        return proxyManager.getOkHttpClient()
            .newBuilder()
            .callTimeout(ENGINE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(2_500L, TimeUnit.MILLISECONDS)
            .readTimeout(3_200L, TimeUnit.MILLISECONDS)
            .build()
    }

    /** Executes page 1 of a fresh parallel category-aware meta-search query. */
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
            braveHasNext = true
            startpageHasNext = true
            qwantHasNext = true
            searxHasNext = true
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

    fun getAccumulatedResponse(): MetaSearchResponse {
        return synchronized(this) {
            MetaSearchResponse(
                query = activeQuery,
                category = activeCategory,
                results = accumulatedResults.toList(),
                engineStatuses = LinkedHashMap(lastEngineStatuses),
                page = currentPage,
                hasMore = (ddgHasNext || mojeekHasNext || braveHasNext || startpageHasNext || qwantHasNext || searxHasNext) &&
                    currentPage < 15,
            )
        }
    }

    /** Fetches page 1, 2, 3... across all enabled anonymous engines simultaneously. */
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
                allowBrave = braveHasNext,
                allowStartpage = startpageHasNext,
                allowQwant = qwantHasNext,
                allowSearx = searxHasNext,
            )
        }

        if (req.query.isEmpty()) {
            return@withContext MetaSearchPageDelta(
                "", req.category, 0, emptyList(), 0, false, emptyMap(),
            )
        }

        val client = fastSearchClient()

        if (req.category == SearchCategory.IMAGES) {
            return@withContext loadImageSearchPage(req, client)
        }

        val effectiveQuery = buildEffectiveQuery(req.query, req.category)
        val encodedEffective = URLEncoder.encode(effectiveQuery, StandardCharsets.UTF_8.name())

        val (ddgOutcome, mojeekOutcome, braveOutcome, startpageOutcome, qwantOutcome, searxOutcome) = coroutineScope {
            val ddgDef = async {
                if (!req.allowDdg) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryDuckDuckGo(client, encodedEffective, req.page, req.ddgFormParams, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val mojeekDef = async {
                if (!req.allowMojeek) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryMojeek(client, encodedEffective, req.page, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val braveDef = async {
                if (!req.allowBrave) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryBraveSearch(client, encodedEffective, req.page, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val startpageDef = async {
                if (!req.allowStartpage) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryStartpage(client, encodedEffective, req.page, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val qwantDef = async {
                if (!req.allowQwant) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryQwantLite(client, encodedEffective, req.page, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val searxDef = async {
                if (!req.allowSearx) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    querySearxngFallback(client, encodedEffective, req.page, req.category)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }

            SixEngineOutcomes(
                ddg = ddgDef.await(),
                mojeek = mojeekDef.await(),
                brave = braveDef.await(),
                startpage = startpageDef.await(),
                qwant = qwantDef.await(),
                searx = searxDef.await(),
            )
        }

        val statuses = linkedMapOf(
            "DDG" to ddgOutcome.status,
            "Brave" to braveOutcome.status,
            "Mojeek" to mojeekOutcome.status,
            "Startpage" to startpageOutcome.status,
            "Qwant" to qwantOutcome.status,
            "SearXNG" to searxOutcome.status,
        )

        // Interleave & deduplicate results from all 6 engines while merging source attribution
        val allLists = listOf(
            ddgOutcome.results,
            braveOutcome.results,
            startpageOutcome.results,
            mojeekOutcome.results,
            qwantOutcome.results,
            searxOutcome.results,
        )
        val mergedMap = LinkedHashMap<String, MetaSearchResult>()
        val maxLen = allLists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in allLists) {
                val item = list.getOrNull(i) ?: continue
                val key = normalizeForDedup(item.url)
                val existing = mergedMap[key]
                if (existing == null) {
                    mergedMap[key] = item
                } else {
                    val combinedSources = (existing.sources + item.sources).distinct()
                    val betterSnippet = if (existing.snippet.length >= item.snippet.length) {
                        existing.snippet
                    } else {
                        item.snippet
                    }
                    val betterTitle = if (existing.title.length >= item.title.length) {
                        existing.title
                    } else {
                        item.title
                    }
                    mergedMap[key] = existing.copy(
                        title = betterTitle,
                        sources = combinedSources,
                        snippet = betterSnippet,
                    )
                }
            }
        }

        val categorized = postProcessByCategory(mergedMap.values.toList(), req.category)
        val relevant = scoreAndFilterByRelevance(categorized, req.query, req.category)

        val newlyAdded = mutableListOf<MetaSearchResult>()
        val totalCount: Int
        val hasMore: Boolean

        synchronized(this@MetaSearchEngine) {
            currentPage = req.page
            ddgNextFormParams = ddgOutcome.nextFormParams
            ddgHasNext = ddgOutcome.hasNext
            mojeekHasNext = mojeekOutcome.hasNext
            braveHasNext = braveOutcome.hasNext
            startpageHasNext = startpageOutcome.hasNext
            qwantHasNext = qwantOutcome.hasNext
            searxHasNext = searxOutcome.hasNext
            lastEngineStatuses.clear()
            lastEngineStatuses.putAll(statuses)

            for (item in relevant) {
                val key = normalizeForDedup(item.url)
                if (seenKeys.add(key)) {
                    accumulatedResults.add(item)
                    newlyAdded.add(item)
                }
            }

            totalCount = accumulatedResults.size
            hasMore = (ddgHasNext || mojeekHasNext || braveHasNext || startpageHasNext || qwantHasNext || searxHasNext) &&
                req.page < 15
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

    private suspend fun loadImageSearchPage(
        req: PaginationRequest,
        client: OkHttpClient,
    ): MetaSearchPageDelta {
        val encoded = URLEncoder.encode(req.query, StandardCharsets.UTF_8.name())
        val (ddgOutcome, mojeekOutcome, braveOutcome) = coroutineScope {
            val ddgDef = async {
                if (!req.allowDdg) ImageEngineOutcome(emptyList(), "end", null, 0, false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryDuckDuckGoImages(client, req.query, encoded, req.page, req.ddgImageVqd, req.ddgImageOffset)
                } ?: ImageEngineOutcome(emptyList(), "timeout", req.ddgImageVqd, req.ddgImageOffset, true)
            }
            val mojeekDef = async {
                if (!req.allowMojeek) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryMojeekImages(client, encoded, req.page)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            val braveDef = async {
                if (!req.allowBrave) EngineOutcome(emptyList(), "end", emptyMap(), false)
                else withTimeoutOrNull(ENGINE_TIMEOUT_MS + 150L) {
                    queryBraveImages(client, encoded, req.page)
                } ?: EngineOutcome(emptyList(), "timeout", emptyMap(), true)
            }
            Triple(ddgDef.await(), mojeekDef.await(), braveDef.await())
        }

        val statuses = linkedMapOf(
            "DDG Images" to ddgOutcome.status,
            "Brave Images" to braveOutcome.status,
            "Mojeek Images" to mojeekOutcome.status,
        )

        val imageLists = listOf(ddgOutcome.results, braveOutcome.results, mojeekOutcome.results)
        val combinedImages = mutableListOf<MetaSearchResult>()
        val maxLen = imageLists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in imageLists) {
                list.getOrNull(i)?.let { combinedImages.add(it) }
            }
        }
        val relevantImages = scoreAndFilterByRelevance(combinedImages, req.query, SearchCategory.IMAGES)

        val newlyAdded = mutableListOf<MetaSearchResult>()
        val totalCount: Int
        val hasMore: Boolean

        synchronized(this@MetaSearchEngine) {
            currentPage = req.page
            ddgImageVqd = ddgOutcome.vqd ?: ddgImageVqd
            ddgImageNextOffset = ddgOutcome.nextOffset
            ddgHasNext = ddgOutcome.hasNext
            mojeekHasNext = mojeekOutcome.hasNext
            braveHasNext = braveOutcome.hasNext
            lastEngineStatuses.clear()
            lastEngineStatuses.putAll(statuses)

            for (item in relevantImages) {
                val key = normalizeForDedup(item.thumbnailUrl ?: item.url)
                if (seenKeys.add(key)) {
                    accumulatedResults.add(item)
                    newlyAdded.add(item)
                }
            }

            totalCount = accumulatedResults.size
            hasMore = (ddgHasNext || mojeekHasNext || braveHasNext) && req.page < 15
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

    internal fun buildEffectiveQuery(rawQuery: String, category: SearchCategory): String {
        val clean = rawQuery.trim()
        val hasOperators = clean.contains('"') ||
            clean.contains("site:", ignoreCase = true) ||
            clean.contains("filetype:", ignoreCase = true) ||
            clean.contains(" OR ") ||
            clean.startsWith("+") ||
            clean.contains(" +") ||
            clean.contains(" -")

        val profile = analyzeQuery(clean)
        val strictQuery = if (!hasOperators &&
            profile.mandatoryCoreTerms.isNotEmpty() &&
            profile.allMeaningfulWords.size >= 2 &&
            category != SearchCategory.IMAGES
        ) {
            val lowerClean = clean.lowercase(Locale.ROOT)
            val core = profile.mandatoryCoreTerms
            val queryParts = mutableListOf<String>()

            if (core.size >= 2) {
                val leadingPair = "${core[0]} ${core[1]}"
                if (lowerClean.contains(leadingPair)) {
                    queryParts.add("\"$leadingPair\"")
                    core.drop(2).take(2).forEach { queryParts.add("\"$it\"") }
                    core.drop(4).forEach { queryParts.add(it) }
                } else {
                    core.take(3).forEach { queryParts.add("\"$it\"") }
                    core.drop(3).forEach { queryParts.add(it) }
                }
            } else {
                queryParts.add("\"${core[0]}\"")
            }

            queryParts.addAll(profile.modifierTerms)
            queryParts.joinToString(" ")
        } else {
            clean
        }

        return when (category) {
            SearchCategory.ALL, SearchCategory.TOR -> strictQuery
            SearchCategory.PDF -> {
                if (clean.contains("filetype:pdf", ignoreCase = true)) strictQuery
                else "$strictQuery filetype:pdf"
            }
            SearchCategory.VIDEOS -> {
                "$strictQuery (site:youtube.com OR site:vimeo.com OR site:dailymotion.com OR site:archive.org OR mp4 OR webm)"
            }
            SearchCategory.MUSIC -> {
                "$strictQuery (mp3 OR audio OR song OR site:soundcloud.com OR site:bandcamp.com OR site:archive.org/details/audio)"
            }
            SearchCategory.IMAGES -> clean
        }
    }

    internal fun scoreAndFilterByRelevance(
        items: List<MetaSearchResult>,
        rawQuery: String,
        category: SearchCategory,
    ): List<MetaSearchResult> {
        val profile = analyzeQuery(rawQuery)
        val allWords = profile.allMeaningfulWords
        if (allWords.isEmpty()) return items

        val mandatoryCore = profile.mandatoryCoreTerms
        val cleanQueryLower = rawQuery.trim().lowercase(Locale.ROOT)
        val phraseSpace = profile.normalizedPhrase
        val phraseHyphen = phraseSpace.replace(" ", "-")
        val phraseUnderscore = phraseSpace.replace(" ", "_")
        val phraseCompact = phraseSpace.replace(" ", "")

        val coreCompact = if (mandatoryCore.size >= 2) {
            "${mandatoryCore[0]}${mandatoryCore[1]}"
        } else {
            ""
        }

        // Rule B: >= 75% of all meaningful query words when 2+ meaningful words exist
        val minRequiredCoverage = if (allWords.size >= 2) {
            kotlin.math.ceil(allWords.size * 0.75).toInt()
        } else {
            1
        }

        val candidates = items.mapIndexedNotNull { originalIndex, item ->
            val titleLower = item.title.lowercase(Locale.ROOT)
            val urlLower = item.url.lowercase(Locale.ROOT)
            val snippetLower = item.snippet.lowercase(Locale.ROOT)
            val combinedLower = "$titleLower $urlLower $snippetLower"

            val titleTokens = WORD_TOKEN_REGEX.findAll(titleLower).map { it.value }.toSet()
            val urlTokens = WORD_TOKEN_REGEX.findAll(urlLower).map { it.value }.toSet()
            val snippetTokens = WORD_TOKEN_REGEX.findAll(snippetLower).map { it.value }.toSet()
            val titleUrlTokens = titleTokens + urlTokens
            val allTokens = titleUrlTokens + snippetTokens

            val compactTitle = titleLower.replace(Regex("[^\\p{L}\\p{N}]"), "")
            val compactUrl = urlLower.replace(Regex("[^\\p{L}\\p{N}]"), "")
            val compactCombined = "$compactTitle $compactUrl"

            // Rule A (100% Core Subject Match): ALL mandatory core subject terms MUST appear
            val hasConcatenatedCore = coreCompact.length >= 6 && compactCombined.contains(coreCompact)
            for (coreTerm in mandatoryCore) {
                val matchedCore = matchesTerm(coreTerm, allTokens, combinedLower) ||
                    (hasConcatenatedCore && (coreTerm == mandatoryCore[0] || coreTerm == mandatoryCore.getOrNull(1)))
                if (!matchedCore) {
                    return@mapIndexedNotNull null
                }
            }

            // Score and measure coverage across title, url, and snippet
            var matchedInTitleOrUrl = 0
            var matchedTotal = 0
            var score = 0

            for (kw in allWords) {
                val inTitle = matchesTerm(kw, titleTokens, titleLower)
                val inUrl = matchesTerm(kw, urlTokens, urlLower) ||
                    (hasConcatenatedCore && kw in mandatoryCore.take(2) && compactUrl.contains(coreCompact))
                val inSnippet = matchesTerm(kw, snippetTokens, snippetLower)

                if (inTitle || inUrl) {
                    matchedInTitleOrUrl++
                }
                if (inTitle || inUrl || inSnippet) {
                    matchedTotal++
                }

                if (inTitle) score += 50
                if (inUrl) score += 26
                if (inSnippet) score += 20
            }

            // Exact phrase detection in title or url for Tier 1
            val exactPhraseInTitle = allWords.size >= 2 && (
                titleLower.contains(cleanQueryLower) ||
                    titleLower.contains(phraseSpace) ||
                    (phraseCompact.length >= 6 && compactTitle.contains(phraseCompact))
                )
            val exactPhraseInUrl = allWords.size >= 2 && (
                urlLower.contains(phraseHyphen) ||
                    urlLower.contains(phraseUnderscore) ||
                    (phraseCompact.length >= 6 && compactUrl.contains(phraseCompact))
                )
            val exactPhraseInSnippet = allWords.size >= 2 && (
                snippetLower.contains(cleanQueryLower) || snippetLower.contains(phraseSpace)
                )

            if (exactPhraseInTitle) score += 220
            if (exactPhraseInUrl) score += 130
            if (exactPhraseInSnippet) score += 80

            // Core phrase adjacency bonus (e.g. "free fire" adjacent in title/url/snippet)
            if (mandatoryCore.size >= 2) {
                val corePair = "${mandatoryCore[0]} ${mandatoryCore[1]}"
                if (titleLower.contains(corePair)) score += 90
                if (urlLower.contains("${mandatoryCore[0]}-${mandatoryCore[1]}") ||
                    urlLower.contains("${mandatoryCore[0]}_${mandatoryCore[1]}") ||
                    hasConcatenatedCore
                ) {
                    score += 65
                }
                if (snippetLower.contains(corePair)) score += 45
            }

            // Reward multi-engine consensus
            score += (item.sources.size - 1) * 35

            if (category == SearchCategory.PDF &&
                (urlLower.endsWith(".pdf") || urlLower.contains(".pdf?"))
            ) {
                score += 45
            }

            val passesRuleB = matchedTotal >= minRequiredCoverage
            val tier = when {
                (allWords.size >= 2 && (exactPhraseInTitle || exactPhraseInUrl)) ||
                    (allWords.size == 1 && matchedInTitleOrUrl == 1) -> 1
                matchedInTitleOrUrl == allWords.size -> 2
                matchedTotal == allWords.size -> 3
                passesRuleB -> 4
                else -> 5
            }

            ScoredResult(
                item = item,
                tier = tier,
                score = score + (matchedTotal * 100) / allWords.size,
                originalIndex = originalIndex,
            )
        }

        val sorted = candidates.sortedWith(
            compareBy<ScoredResult> { it.tier }
                .thenByDescending { it.score }
                .thenBy { it.originalIndex },
        )

        val strictResults = sorted.filter { it.tier <= 4 }
        val tier1To3Count = strictResults.count { it.tier <= 3 }

        // Only fall back to Tier 5 (still 100% Rule-A core-subject compliant) if strict Tiers yielded < 5 hits
        val finalResults = if (tier1To3Count < 5 && strictResults.size < 5) {
            sorted
        } else {
            strictResults
        }

        return finalResults.map { it.item }
    }

    private fun matchesTerm(
        term: String,
        tokens: Set<String>,
        textLower: String,
    ): Boolean {
        if (term in tokens) return true
        // Use normalized substring match only for non-numeric words >= 4 chars so short tokens
        // like "3", "apk", "mod", or "app" never falsely match "2023", "modern", or "apple".
        if (term.length >= 4 && !term.all { it.isDigit() }) {
            return textLower.contains(term)
        }
        return false
    }

    private data class ScoredResult(
        val item: MetaSearchResult,
        val tier: Int,
        val score: Int,
        val originalIndex: Int,
    )

    private fun postProcessByCategory(
        items: List<MetaSearchResult>,
        category: SearchCategory,
    ): List<MetaSearchResult> {
        if (category == SearchCategory.ALL || category == SearchCategory.TOR) {
            // Still detect directly downloadable PDF/media links in ALL/TOR mode for the inline Download icon
            return items.map { item ->
                val lower = item.url.lowercase(Locale.ROOT)
                val isPdf = lower.endsWith(".pdf") || lower.contains(".pdf?") || lower.contains(".pdf#")
                val isMedia = lower.endsWith(".mp4") || lower.endsWith(".mp3") || lower.endsWith(".webm")
                item.copy(
                    categoryBadge = if (isPdf) "PDF" else item.categoryBadge,
                    isDirectDownloadable = isPdf || isMedia,
                )
            }
        }

        return when (category) {
            SearchCategory.PDF -> items.map { item ->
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
            SearchCategory.ALL, SearchCategory.TOR -> items
        }
    }

    private data class SixEngineOutcomes(
        val ddg: EngineOutcome,
        val mojeek: EngineOutcome,
        val brave: EngineOutcome,
        val startpage: EngineOutcome,
        val qwant: EngineOutcome,
        val searx: EngineOutcome,
    )

    private data class PaginationRequest(
        val query: String,
        val category: SearchCategory,
        val page: Int,
        val ddgFormParams: Map<String, String>,
        val ddgImageVqd: String?,
        val ddgImageOffset: Int,
        val allowDdg: Boolean,
        val allowMojeek: Boolean,
        val allowBrave: Boolean,
        val allowStartpage: Boolean,
        val allowQwant: Boolean,
        val allowSearx: Boolean,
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

    // --- Engine 1: DuckDuckGo HTML / Lite ---

    private fun queryDuckDuckGo(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
        prevFormParams: Map<String, String>,
        category: SearchCategory,
    ): EngineOutcome {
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
                                status = "p$page • ${parsed.size}",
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
                        status = if (parsed.isEmpty()) "end" else "p$page • ${parsed.size}",
                        nextFormParams = emptyMap(),
                        hasNext = parsed.size >= 8,
                    )
                }
            } catch (e: Exception) {
                EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
            }
        }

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
                    displayDomain = extractBreadcrumb(cleanUrl),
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
                    displayDomain = extractBreadcrumb(cleanUrl),
                    snippet = snippet,
                    sources = listOf("DDG"),
                    categoryBadge = category.badgeText,
                ),
            )
        }
        return items
    }

    // --- Engine 2: Mojeek ---

    private fun queryMojeek(
        client: OkHttpClient,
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
                            displayDomain = extractBreadcrumb(cleanUrl),
                            snippet = snippet,
                            sources = listOf("Mojeek"),
                            categoryBadge = category.badgeText,
                        ),
                    )
                }

                val hasNextLink = doc.select("a.pagination__next, a:contains(Next)").isNotEmpty()
                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 hits" else "${items.size} hits",
                    hasNext = hasNextLink || items.size >= 8,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    // --- Engine 3: Brave Search (HTML) ---

    private fun queryBraveSearch(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
        category: SearchCategory,
    ): EngineOutcome {
        return try {
            val offset = (page - 1).coerceAtLeast(0)
            val url = if (offset == 0) {
                "https://search.brave.com/search?q=$encodedQuery&source=web"
            } else {
                "https://search.brave.com/search?q=$encodedQuery&offset=$offset&source=web"
            }

            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://search.brave.com/")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${response.code}", emptyMap(), false)
                }
                val html = response.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()

                for (block in doc.select("div#results div.snippet[data-type=web], div.snippet")) {
                    val linkEl = block.selectFirst("a.heading-serpresult[href], a.result-header[href], a.l1[href], a[href]")
                        ?: continue
                    val rawUrl = linkEl.attr("href").trim()
                    if (!isHttpUrl(rawUrl) || rawUrl.contains("search.brave.com/")) continue
                    if (AdBlockEngine.isBlocked(rawUrl)) continue

                    val title = block.selectFirst("div.title, span.snippet-title, .heading-serpresult")?.text()?.trim()
                        ?.ifBlank { linkEl.text().trim() }
                        ?: linkEl.text().trim()
                    if (title.isEmpty()) continue

                    val snippet = block.selectFirst("div.snippet-description, p.snippet-description, .description, .snippet-content")?.text()?.trim().orEmpty()
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = rawUrl,
                            displayDomain = extractBreadcrumb(rawUrl),
                            snippet = snippet,
                            sources = listOf("Brave"),
                            categoryBadge = category.badgeText,
                        ),
                    )
                }

                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 hits" else "${items.size} hits",
                    hasNext = items.size >= 8,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    // --- Engine 4: Startpage (HTML) ---

    private fun queryStartpage(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
        category: SearchCategory,
    ): EngineOutcome {
        return try {
            val decodedQuery = URLDecoder.decode(encodedQuery, StandardCharsets.UTF_8.name())
            val form = FormBody.Builder()
                .add("query", decodedQuery)
                .add("cat", "web")
                .add("page", page.toString())
                .add("lui", "english")
                .build()

            val request = Request.Builder()
                .url("https://www.startpage.com/sp/search")
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://www.startpage.com/")
                .post(form)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${response.code}", emptyMap(), false)
                }
                val html = response.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()

                for (block in doc.select("div.w-gl__result, div.result")) {
                    val linkEl = block.selectFirst("a.w-gl__result-title[href], a.result-link[href], h3 a[href]")
                        ?: continue
                    val rawUrl = linkEl.attr("href").trim()
                    if (!isHttpUrl(rawUrl) || rawUrl.contains("startpage.com/")) continue
                    if (AdBlockEngine.isBlocked(rawUrl)) continue

                    val title = block.selectFirst("h3, a.w-gl__result-title")?.text()?.trim()
                        ?.ifBlank { linkEl.text().trim() }
                        ?: linkEl.text().trim()
                    if (title.isEmpty()) continue

                    val snippet = block.selectFirst("p.w-gl__description, p.description, .w-gl__result-description")?.text()?.trim().orEmpty()
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = rawUrl,
                            displayDomain = extractBreadcrumb(rawUrl),
                            snippet = snippet,
                            sources = listOf("Startpage"),
                            categoryBadge = category.badgeText,
                        ),
                    )
                }

                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 hits" else "${items.size} hits",
                    hasNext = items.size >= 6,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    // --- Engine 5: Qwant Lite ---

    private fun queryQwantLite(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
        category: SearchCategory,
    ): EngineOutcome {
        return try {
            val url = "https://lite.qwant.com/?q=$encodedQuery&t=web&p=$page"
            val request = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://lite.qwant.com/")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${response.code}", emptyMap(), false)
                }
                val html = response.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()

                for (block in doc.select("article.result, div.result, section.results article")) {
                    val linkEl = block.selectFirst("a.title[href], h2 a[href], h3 a[href], a[rel=noopener][href]")
                        ?: continue
                    val rawUrl = linkEl.attr("href").trim()
                    if (!isHttpUrl(rawUrl) || rawUrl.contains("qwant.com/")) continue
                    if (AdBlockEngine.isBlocked(rawUrl)) continue

                    val title = linkEl.text().trim()
                    if (title.isEmpty()) continue

                    val snippet = block.selectFirst("p.desc, p.description, p")?.text()?.trim().orEmpty()
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = rawUrl,
                            displayDomain = extractBreadcrumb(rawUrl),
                            snippet = snippet,
                            sources = listOf("Qwant"),
                            categoryBadge = category.badgeText,
                        ),
                    )
                }

                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 hits" else "${items.size} hits",
                    hasNext = items.size >= 6,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    // --- Engine 6: SearXNG Public JSON/HTML Fallback ---

    private fun querySearxngFallback(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
        category: SearchCategory,
    ): EngineOutcome {
        var lastErr = "unavailable"
        val searxCat = when (category) {
            SearchCategory.VIDEOS -> "videos"
            SearchCategory.MUSIC -> "music"
            SearchCategory.IMAGES -> "images"
            else -> "general"
        }

        for (base in SEARXNG_INSTANCES) {
            try {
                val jsonUrl = "$base/search?q=$encodedQuery&format=json&categories=$searxCat&pageno=$page"
                val req = Request.Builder()
                    .url(jsonUrl)
                    .header("Accept", "application/json")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .get()
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        if (body.trimStart().startsWith("{")) {
                            val root = JSONObject(body)
                            val arr = root.optJSONArray("results")
                            val items = mutableListOf<MetaSearchResult>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val obj = arr.optJSONObject(i) ?: continue
                                    val title = obj.optString("title").trim()
                                    val cleanUrl = obj.optString("url").trim()
                                    val snippet = obj.optString("content").trim()
                                    if (title.isEmpty() || !isHttpUrl(cleanUrl)) continue
                                    if (AdBlockEngine.isBlocked(cleanUrl)) continue
                                    items.add(
                                        MetaSearchResult(
                                            title = title,
                                            url = cleanUrl,
                                            displayDomain = extractBreadcrumb(cleanUrl),
                                            snippet = snippet,
                                            sources = listOf("SearXNG"),
                                            categoryBadge = category.badgeText,
                                        ),
                                    )
                                }
                            }
                            if (items.isNotEmpty()) {
                                return EngineOutcome(
                                    results = items,
                                    status = "${items.size} hits",
                                    hasNext = items.size >= 8,
                                )
                            }
                        }
                    } else {
                        lastErr = "HTTP ${resp.code}"
                    }
                }
            } catch (e: Exception) {
                lastErr = e.javaClass.simpleName
            }
        }
        return EngineOutcome(emptyList(), lastErr, emptyMap(), false)
    }

    // --- Image Search Engines ---

    private fun queryDuckDuckGoImages(
        client: OkHttpClient,
        rawQuery: String,
        encodedQuery: String,
        page: Int,
        cachedVqd: String?,
        offset: Int,
    ): ImageEngineOutcome {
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
                                        displayDomain = extractBreadcrumb(sourceUrl),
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
                                status = "${items.size} imgs",
                                vqd = vqd,
                                nextOffset = nextOff,
                                hasNext = hasNext,
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to Wikimedia Commons fallback
        }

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
                    status = if (items.isEmpty()) "0 imgs" else "${items.size} imgs",
                    vqd = cachedVqd,
                    nextOffset = offset + items.size,
                    hasNext = items.size >= 12,
                )
            }
        } catch (e: Exception) {
            ImageEngineOutcome(emptyList(), e.javaClass.simpleName, cachedVqd, offset, false)
        }
    }

    private fun fetchDdgVqd(client: OkHttpClient, encodedQuery: String): String? {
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

    private fun queryBraveImages(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
    ): EngineOutcome {
        return try {
            val offset = (page - 1).coerceAtLeast(0)
            val url = "https://search.brave.com/images?q=$encodedQuery&offset=$offset"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Referer", "https://search.brave.com/")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return EngineOutcome(emptyList(), "HTTP ${resp.code}", emptyMap(), false)
                }
                val html = resp.body?.string().orEmpty()
                val doc = Jsoup.parse(html)
                val items = mutableListOf<MetaSearchResult>()
                for (el in doc.select("div.image-wrapper, figure, a.thumbnail-link")) {
                    val img = el.selectFirst("img") ?: continue
                    val thumb = img.attr("data-src").ifBlank { img.attr("src") }.trim()
                    val normalizedThumb = if (thumb.startsWith("//")) "https:$thumb" else thumb
                    if (!isHttpUrl(normalizedThumb) || AdBlockEngine.isBlocked(normalizedThumb)) continue
                    val link = if (el.tagName() == "a") el else el.selectFirst("a[href]")
                    val rawHref = link?.attr("href")?.trim().orEmpty()
                    val resolvedHref = if (isHttpUrl(rawHref)) rawHref else normalizedThumb
                    val title = img.attr("alt").trim().ifEmpty { "Image result" }
                    items.add(
                        MetaSearchResult(
                            title = title,
                            url = resolvedHref,
                            displayDomain = extractBreadcrumb(resolvedHref),
                            snippet = "",
                            sources = listOf("Brave"),
                            categoryBadge = "IMAGE",
                            thumbnailUrl = normalizedThumb,
                            isDirectDownloadable = true,
                        ),
                    )
                }
                EngineOutcome(
                    results = items,
                    status = if (items.isEmpty()) "0 imgs" else "${items.size} imgs",
                    hasNext = items.size >= 8,
                )
            }
        } catch (e: Exception) {
            EngineOutcome(emptyList(), e.javaClass.simpleName, emptyMap(), false)
        }
    }

    private fun queryMojeekImages(
        client: OkHttpClient,
        encodedQuery: String,
        page: Int,
    ): EngineOutcome {
        return try {
            val startOffset = ((page - 1) * 16) + 1
            val url = if (page <= 1) {
                "https://www.mojeek.com/images?q=$encodedQuery"
            } else {
                "https://www.mojeek.com/images?q=$encodedQuery&s=$startOffset"
            }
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
                            displayDomain = extractBreadcrumb(normalizedThumb),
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
                    status = if (items.isEmpty()) "0 imgs" else "${items.size} imgs",
                    hasNext = items.size >= 10,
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

    /** Formats a clean Chrome-style breadcrumb: `en.wikipedia.org › wiki › Kotlin`. */
    private fun extractBreadcrumb(url: String): String {
        return try {
            val uri = URI(url)
            val host = uri.host?.removePrefix("www.").orEmpty()
            val segments = uri.path
                ?.split('/')
                ?.filter { it.isNotBlank() }
                ?.take(3)
                .orEmpty()
            if (segments.isEmpty()) {
                host
            } else {
                val joined = segments.joinToString(" › ") { seg ->
                    if (seg.length > 22) seg.take(20) + "…" else seg
                }
                "$host › $joined"
            }
        } catch (_: Exception) {
            url.take(48)
        }
    }

    private fun extractHostOnly(url: String): String {
        return try {
            URI(url).host?.removePrefix("www.").orEmpty().ifBlank { url.take(28) }
        } catch (_: Exception) {
            url.take(28)
        }
    }

    private fun extractFaviconHost(url: String): String {
        return try {
            URI(url).host?.trim()?.lowercase(Locale.ROOT).orEmpty().ifBlank { extractHostOnly(url) }
        } catch (_: Exception) {
            extractHostOnly(url)
        }
    }

    private fun buildFaviconUrl(url: String): String {
        val rawHost = extractFaviconHost(url)
        val encodedHost = URLEncoder.encode(rawHost, StandardCharsets.UTF_8.name())
        return "https://icons.duckduckgo.com/ip3/$encodedHost.ico"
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
                val dlHref = buildDownloadInternalUrl(thumb, result.title)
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
                      <span class="breadcrumb">${escapeHtml(extractHostOnly(result.url))}</span>
                      <a class="dl-pill" href="$dlHref">⬇ Save</a>
                    </div>
                  </div>
                </div>
                """.trimIndent()
            }
        }

        return results.joinToString("\n") { result ->
            val host = extractHostOnly(result.url)
            val faviconUrl = buildFaviconUrl(result.url)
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
                val cls = when (src) {
                    "DDG" -> "src-ddg"
                    "Brave" -> "src-brave"
                    "Startpage" -> "src-sp"
                    "Qwant" -> "src-qwant"
                    "SearXNG" -> "src-searx"
                    else -> "src-mojeek"
                }
                """<span class="src $cls">${escapeHtml(src)}</span>"""
            }

            val snippetHtml = if (result.snippet.isNotBlank()) {
                """<p class="snippet">${escapeHtml(result.snippet)}</p>"""
            } else {
                ""
            }

            val showDownload = result.isDirectDownloadable ||
                (result.categoryBadge == "PDF" &&
                    (result.url.lowercase(Locale.ROOT).contains(".pdf") ||
                        result.title.contains("pdf", ignoreCase = true)))

            val downloadActionHtml = if (showDownload) {
                val dlHref = buildDownloadInternalUrl(result.url, result.title)
                """
                <a class="dl-icon-btn" href="$dlHref" title="Download">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/></svg>
                  <span>Download</span>
                </a>
                """.trimIndent()
            } else {
                ""
            }

            """
            <article class="card">
              <div class="card-top">
                <a class="site-row" href="${escapeHtml(result.url)}">
                  <span class="fav-wrap" aria-hidden="true">
                    <svg class="fav-globe" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9"/><path d="M3.6 9h16.8M3.6 15h16.8"/><path d="M12 3a13.5 13.5 0 0 1 0 18M12 3a13.5 13.5 0 0 0 0 18"/></svg>
                    <img class="fav-img" src="${escapeHtml(faviconUrl)}" loading="lazy" decoding="async" alt="" onload="this.style.background='#1E2533'" onerror="this.style.display='none'"/>
                  </span>
                  <div class="site-text">
                    <span class="site-host">${escapeHtml(host)}</span>
                    <span class="breadcrumb">${escapeHtml(result.displayDomain)}</span>
                  </div>
                </a>
                $downloadActionHtml
              </div>
              <a class="title-link" href="${escapeHtml(result.url)}">${escapeHtml(result.title)}</a>
              $snippetHtml
              <div class="card-foot">
                <span class="badges">$catBadge$srcBadges</span>
              </div>
            </article>
            """.trimIndent()
        }
    }

    fun renderStatusChipsHtml(
        engineStatuses: Map<String, String>,
        totalCount: Int,
        page: Int,
    ): String {
        val totalChip = """<span class="chip"><span class="dot" style="background:#8AB4F8"></span>$totalCount results • Page $page</span>"""
        val engineChips = engineStatuses.entries.joinToString("") { (engine, status) ->
            val ok = (status.contains("hits") || status.contains("imgs") || status.contains("•")) &&
                !status.startsWith("0 ")
            val dotColor = when {
                ok -> "#34D399"
                status == "timeout" -> "#FBBF24"
                else -> "#64748B"
            }
            """<span class="chip"><span class="dot" style="background:$dotColor"></span>${escapeHtml(engine)}: ${escapeHtml(status)}</span>"""
        }
        return totalChip + engineChips
    }

    /**
     * Renders a crisp Google Chrome Dark Mode search results page with clean site breadcrumbs,
     * signature blue clickable titles, 2–3 line readable snippets, subtle engine tags,
     * inline Download buttons for PDF/media links, and seamless infinite scroll.
     */
    fun renderResultsHtml(response: MetaSearchResponse, routeBadge: String): String {
        val statusChips = renderStatusChipsHtml(
            response.engineStatuses,
            response.results.size,
            response.page,
        )

        val containerClass = if (response.category == SearchCategory.IMAGES && response.results.isNotEmpty()) {
            "img-grid"
        } else {
            "results-list"
        }

        val cardsHtml = if (response.results.isEmpty()) {
            """
            <div class="empty">
              <div class="empty-title">No exact ${escapeHtml(response.category.label.lowercase(Locale.ROOT))} matches found</div>
              <div class="empty-sub">Strict keyword matching filtered out unrelated results. Try fewer words, switch category tabs above, or open an engine directly below.</div>
              <div class="fallback-links">
                <a class="fallback-btn" href="https://search.brave.com/search?q=${URLEncoder.encode(response.query, "UTF-8")}">Search on Brave directly</a>
                <a class="fallback-btn" href="https://lite.duckduckgo.com/lite/?q=${URLEncoder.encode(response.query, "UTF-8")}">Search on DDG Lite directly</a>
                <a class="fallback-btn" href="https://www.mojeek.com/search?q=${URLEncoder.encode(response.query, "UTF-8")}">Search on Mojeek directly</a>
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
              padding: 10px 12px 56px;
              background: #0B0E13;
              color: #E8EAED;
              font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
            }
            .hdr-bar {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 8px;
              margin-bottom: 8px;
            }
            .eyebrow {
              font-size: 11px;
              font-weight: 600;
              letter-spacing: 0.4px;
              color: #9AA0A6;
            }
            .route {
              font-family: monospace;
              font-size: 10px;
              color: #34D399;
              background: rgba(52, 211, 153, 0.12);
              border: 1px solid rgba(52, 211, 153, 0.28);
              padding: 2px 8px;
              border-radius: 99px;
            }
            .chips {
              display: flex;
              gap: 6px;
              overflow-x: auto;
              padding-bottom: 10px;
              margin-bottom: 6px;
              scrollbar-width: none;
            }
            .chips::-webkit-scrollbar { display: none; }
            .chip {
              flex-shrink: 0;
              display: inline-flex;
              align-items: center;
              gap: 5px;
              font-size: 11px;
              color: #9AA0A6;
              background: #161A22;
              border: 1px solid #262C36;
              padding: 4px 9px;
              border-radius: 99px;
            }
            .dot {
              width: 6px;
              height: 6px;
              border-radius: 50%;
              display: inline-block;
            }
            .card {
              background: #12161E;
              border: 1px solid #202632;
              border-radius: 14px;
              padding: 13px 14px 11px;
              margin-bottom: 10px;
            }
            .card-top {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 8px;
              margin-bottom: 6px;
            }
            .site-row {
              display: flex;
              align-items: center;
              gap: 9px;
              text-decoration: none;
              min-width: 0;
              flex: 1;
            }
            .fav-wrap {
              position: relative;
              width: 24px;
              height: 24px;
              border-radius: 50%;
              background: #1E2533;
              border: 1px solid #2E384A;
              color: #8AB4F8;
              display: inline-flex;
              align-items: center;
              justify-content: center;
              flex-shrink: 0;
              overflow: hidden;
            }
            .fav-globe {
              width: 13px;
              height: 13px;
              color: #8AB4F8;
              opacity: 0.9;
            }
            .fav-img {
              position: absolute;
              top: 2px;
              left: 2px;
              width: 20px;
              height: 20px;
              border-radius: 5px;
              object-fit: contain;
              color: transparent;
              z-index: 2;
            }
            .site-text {
              display: flex;
              flex-direction: column;
              min-width: 0;
            }
            .site-host {
              font-size: 12px;
              font-weight: 500;
              color: #E8EAED;
              overflow: hidden;
              text-overflow: ellipsis;
              white-space: nowrap;
            }
            .breadcrumb {
              font-size: 11px;
              color: #34D399;
              opacity: 0.88;
              overflow: hidden;
              text-overflow: ellipsis;
              white-space: nowrap;
            }
            .title-link {
              display: block;
              text-decoration: none;
              font-size: 17px;
              font-weight: 500;
              line-height: 1.32;
              color: #8AB4F8;
              margin-bottom: 5px;
              word-break: break-word;
            }
            .title-link:visited {
              color: #C58AF9;
            }
            .snippet {
              margin: 0;
              font-size: 13px;
              line-height: 1.48;
              color: #BDC1C6;
              display: -webkit-box;
              -webkit-line-clamp: 3;
              -webkit-box-orient: vertical;
              overflow: hidden;
            }
            .card-foot {
              display: flex;
              align-items: center;
              justify-content: space-between;
              margin-top: 8px;
            }
            .badges { display: flex; flex-wrap: wrap; gap: 5px; }
            .src, .cat {
              font-size: 10px;
              font-weight: 600;
              padding: 2px 7px;
              border-radius: 6px;
            }
            .src-ddg { color: #FCA5A5; background: rgba(239,68,68,0.14); }
            .src-brave { color: #FDBA74; background: rgba(249,115,22,0.14); }
            .src-mojeek { color: #7DD3FC; background: rgba(56,189,248,0.14); }
            .src-sp { color: #86EFAC; background: rgba(34,197,94,0.14); }
            .src-qwant { color: #C4B5FD; background: rgba(139,92,246,0.16); }
            .src-searx { color: #94A3B8; background: rgba(148,163,184,0.15); }
            .cat-pdf { color: #34D399; background: rgba(52,211,153,0.14); border: 1px solid rgba(52,211,153,0.35); }
            .cat-video { color: #8AB4F8; background: rgba(138,180,248,0.14); border: 1px solid rgba(138,180,248,0.35); }
            .cat-music { color: #C4B5FD; background: rgba(196,181,253,0.14); border: 1px solid rgba(196,181,253,0.35); }
            .cat-default { color: #E8EAED; background: #1E2533; }
            .dl-icon-btn {
              display: inline-flex;
              align-items: center;
              gap: 4px;
              text-decoration: none;
              font-size: 11px;
              font-weight: 600;
              color: #0B0E13;
              background: #34D399;
              padding: 5px 10px;
              border-radius: 99px;
              flex-shrink: 0;
            }
            .dl-pill {
              display: inline-block;
              text-decoration: none;
              font-size: 10px;
              font-weight: 700;
              color: #0B0E13;
              background: #34D399;
              padding: 4px 8px;
              border-radius: 99px;
            }
            .img-grid {
              display: grid;
              grid-template-columns: repeat(2, minmax(0, 1fr));
              gap: 10px;
            }
            .img-card {
              background: #12161E;
              border: 1px solid #202632;
              border-radius: 14px;
              overflow: hidden;
              display: flex;
              flex-direction: column;
            }
            .img-thumb-wrap {
              position: relative;
              display: block;
              background: #191E29;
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
              color: #E8EAED;
              background: rgba(11,14,19,0.82);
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
              font-weight: 500;
              color: #8AB4F8;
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
            .load-more-btn {
              display: block;
              width: 100%;
              text-align: center;
              text-decoration: none;
              margin: 14px 0 8px;
              padding: 13px 16px;
              border-radius: 99px;
              background: #161B24;
              border: 1px solid #8AB4F8;
              color: #8AB4F8;
              font-weight: 600;
              font-size: 14px;
              cursor: pointer;
            }
            .load-more-btn.loading {
              border-color: #2A3242;
              color: #9AA0A6;
            }
            .end-banner {
              text-align: center;
              font-size: 12px;
              color: #64748B;
              padding: 14px 0;
            }
            .empty {
              background: #12161E;
              border: 1px solid #262D3B;
              border-radius: 16px;
              padding: 24px 18px;
              text-align: center;
            }
            .empty-title {
              font-size: 16px;
              font-weight: 600;
              color: #E8EAED;
              margin-bottom: 8px;
            }
            .empty-sub {
              font-size: 13px;
              color: #9AA0A6;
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
              border-radius: 99px;
              background: #181E28;
              border: 1px solid #2C3546;
              color: #8AB4F8;
              font-weight: 600;
              font-size: 13px;
            }
            .foot {
              text-align: center;
              font-size: 11px;
              color: #64748B;
              margin-top: 10px;
            }
          </style>
        </head>
        <body>
          <div class="hdr-bar">
            <span class="eyebrow">D BROWSER • ANONYMOUS META-SEARCH</span>
            <span class="route">${escapeHtml(routeBadge)}</span>
          </div>
          <div class="chips" id="cinder-chips">$statusChips</div>

          <div id="cinder-results" class="$containerClass">
            $cardsHtml
          </div>

          <a id="cinder-load-more" class="load-more-btn" href="$INTERNAL_SEARCH_MORE_URL" style="display:$loadMoreDisplay;">
            More search results
          </a>
          <div id="cinder-end" class="end-banner" style="display:$endDisplay;">
            End of unfiltered results
          </div>
          <div class="foot">D Browser stripped tracking cookies, ads, and query logs.</div>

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
                  btn.textContent = 'Loading more results…';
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
                  btn.textContent = 'More search results';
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
