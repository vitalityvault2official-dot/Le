package com.example

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class MediaCategory {
    DOCUMENT,
    MEDIA_STREAM,
    HLS_PLAYLIST,
}

enum class NameSource(val rank: Int) {
    FALLBACK(0),
    PAGE_TITLE(1),
    URL_SLUG(2),
    DOM_ATTR(3),
    CONTENT_DISPOSITION(4),
}

data class DetectedMediaItem(
    val id: String,
    val url: String,
    val fileName: String,
    val extension: String,
    val category: MediaCategory,
    val displayTitle: String = fileName.substringBeforeLast('.').ifBlank { fileName },
    val isAudio: Boolean = false,
    val resolution: String? = null,
    val bandwidthKbps: Int? = null,
    val sizeBytes: Long? = null,
    val sizeProbed: Boolean = false,
    val hlsProgress: Float? = null, // 0f..1f when actively merging open HLS segments
    val hlsStatus: String? = null,
    val nameSource: NameSource = NameSource.FALLBACK,
) {
    val smartTypeBadge: String
        get() = when {
            isAudio -> "MUSIC / AUDIO"
            category == MediaCategory.DOCUMENT -> "PDF / DOC"
            else -> "VIDEO"
        }

    val formattedSize: String
        get() {
            val bytes = sizeBytes ?: return if (sizeProbed) {
                if (category == MediaCategory.HLS_PLAYLIST) "Stream" else "Size unknown"
            } else {
                "Probing…"
            }
            if (bytes <= 0L) return "Unknown"
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                String.format(Locale.US, "%.2f MB", mb)
            } else {
                val kb = bytes / 1024.0
                String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
            }
        }
}

/**
 * Monitors WebView network requests and DOM elements for downloadable documents
 * (.pdf, .epub, .doc, .docx, .txt, .zip) and open video/audio streams (.mp4, .webm,
 * .mkv, .mp3, .m4a, .flac, .m3u8).
 *
 * Extracts meaningful human-readable filenames using a strict 3-tier priority:
 *  1. Content-Disposition HTTP header (filename="..." / filename*=UTF-8''...)
 *  2. Active WebView pageTitle & DOM attributes (download, aria-label, title, alt, nearby heading)
 *  3. URL-decoded path slug with numeric IDs & tracking query params stripped
 *
 * Strictly skips DRM/protected streams and license endpoints.
 */
class MediaSniffer(
    private val context: Context,
    private val proxyManager: ProxyManager,
    private val scope: CoroutineScope,
) {

    companion object {
        val DOCUMENT_EXTENSIONS = setOf("pdf", "epub", "doc", "docx", "txt", "zip", "mobi")
        val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "mov")
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "flac", "ogg", "wav", "aac")
        val MEDIA_EXTENSIONS = VIDEO_EXTENSIONS + AUDIO_EXTENSIONS
        val HLS_EXTENSIONS = setOf("m3u8")

        private val DRM_KEYWORDS = listOf(
            "widevine",
            "playready",
            "fairplay",
            "drm",
            "license",
            "clearkey",
            "cenc",
        )

        private val GENERIC_NAME_WORDS = setOf(
            "index", "playlist", "master", "stream", "video", "audio", "media",
            "chunk", "segment", "file", "document", "download", "play", "watch",
            "open", "get", "view", "preview", "source", "output", "track", "clip",
            "movie", "song", "hd", "sd", "hls", "mp4", "mp3", "pdf", "m3u8",
            "untitled", "blob", "data", "asset", "content", "attachment",
        )

        private val HEX_OR_HASH_REGEX = Regex("^[a-fA-F0-9_-]{8,}$")
        private val DIGITS_OR_RES_ONLY_REGEX = Regex("^[\\d_\\-.]+(?:\\d{3,4}p)?$", RegexOption.IGNORE_CASE)
        private val TRAILING_RANDOM_ID_REGEX = Regex("[-_](?:\\d{4,}|[a-fA-F0-9]{8,})$")

        /**
         * Rich DOM scanner extracting media/document URLs along with nearby human-readable labels
         * (`download`, `aria-label`, `title`, `alt`, `data-title`, visible link text, or heading).
         */
        val DOM_SCAN_SCRIPT: String = """
            (function() {
              try {
                var results = [];
                var seen = {};
                var generic = /^(download|save|play|watch|open|click here|link|mp4|mp3|pdf|m3u8|hd|sd)$/i;
                function clean(s) {
                  if (!s) return '';
                  var t = String(s).replace(/\s+/g, ' ').trim();
                  if (t.length < 2 || generic.test(t) || /^\d+$/.test(t)) return '';
                  return t.slice(0, 120);
                }
                function labelFor(el) {
                  if (!el) return '';
                  var candidates = [
                    el.getAttribute && el.getAttribute('download'),
                    el.getAttribute && el.getAttribute('data-title'),
                    el.getAttribute && el.getAttribute('data-name'),
                    el.getAttribute && el.getAttribute('title'),
                    el.getAttribute && el.getAttribute('aria-label'),
                    el.getAttribute && el.getAttribute('alt')
                  ];
                  if (el.querySelector) {
                    var img = el.querySelector('img[alt]');
                    if (img) candidates.push(img.getAttribute('alt'));
                  }
                  if (el.parentElement) {
                    candidates.push(
                      el.parentElement.getAttribute('data-title'),
                      el.parentElement.getAttribute('title'),
                      el.parentElement.getAttribute('aria-label')
                    );
                    var card = el.closest && el.closest('article, section, figure, .card, .item, .post, li, div');
                    if (card) {
                      var h = card.querySelector('h1, h2, h3, h4, figcaption, .title');
                      if (h) candidates.push(h.textContent);
                    }
                  }
                  candidates.push(el.innerText || el.textContent);
                  for (var i = 0; i < candidates.length; i++) {
                    var c = clean(candidates[i]);
                    if (c) return c;
                  }
                  return '';
                }
                function pushUrl(url, label) {
                  if (!url || typeof url !== 'string' || seen[url]) return;
                  if (url.indexOf('http://') !== 0 && url.indexOf('https://') !== 0) return;
                  seen[url] = true;
                  results.push({ url: url, label: label || '', pageTitle: document.title || '' });
                }
                document.querySelectorAll('a[href], link[href]').forEach(function(el) {
                  if (el.href) pushUrl(el.href, labelFor(el));
                });
                document.querySelectorAll('video, audio').forEach(function(mediaEl) {
                  var lbl = labelFor(mediaEl);
                  if (mediaEl.currentSrc) pushUrl(mediaEl.currentSrc, lbl);
                  if (mediaEl.src) pushUrl(mediaEl.src, lbl);
                  mediaEl.querySelectorAll('source[src]').forEach(function(srcEl) {
                    pushUrl(srcEl.src, labelFor(srcEl) || lbl);
                  });
                });
                return results.slice(0, 120);
              } catch (e) {
                return [];
              }
            })();
        """.trimIndent()

        fun parseContentDispositionFilename(header: String?): String? {
            if (header.isNullOrBlank()) return null

            // 1. RFC 5987 extended filename*: charset'lang'encoded-name
            val extMatch = Regex("""filename\*\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE)
                .find(header)
            if (extMatch != null) {
                val rawVal = extMatch.groupValues[1].trim().trim('"', '\'')
                val encodedPart = if (rawVal.contains("''")) {
                    rawVal.substringAfter("''")
                } else {
                    rawVal
                }
                val decoded = runCatching {
                    URLDecoder.decode(encodedPart, StandardCharsets.UTF_8.name())
                }.getOrDefault(encodedPart)
                val leaf = decoded.substringAfterLast('/').substringAfterLast('\\').trim()
                if (leaf.isNotBlank()) return leaf
            }

            // 2. Standard filename="name.ext" or filename=name.ext
            val stdMatch = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
                .find(header)
            if (stdMatch != null) {
                val rawName = stdMatch.groupValues[1].trim().trim('"', '\'')
                val decoded = runCatching {
                    URLDecoder.decode(rawName, StandardCharsets.UTF_8.name())
                }.getOrDefault(rawName)
                val leaf = decoded.substringAfterLast('/').substringAfterLast('\\').trim()
                if (leaf.isNotBlank()) return leaf
            }

            return null
        }

        fun sanitizeFileName(raw: String): String {
            // Strip illegal filesystem characters / \ : * ? " < > | and control characters while keeping spaces readable
            val cleaned = raw
                .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim(' ', '.', '_', '-')
            return cleaned.ifEmpty { "D Browser Download" }.take(96)
        }

        fun buildSanitizedFileNameWithExtension(title: String, extension: String): String {
            val cleanExt = extension.lowercase(Locale.ROOT).trim('.').ifBlank { "bin" }
            val safeTitle = sanitizeFileName(title)
            val withoutDuplicateExt = if (safeTitle.lowercase(Locale.ROOT).endsWith(".$cleanExt")) {
                safeTitle.dropLast(cleanExt.length + 1).trim()
            } else {
                safeTitle
            }
            val base = withoutDuplicateExt.ifBlank { "D Browser Download" }.take(88)
            return "$base.$cleanExt"
        }

        fun cleanPageTitle(rawTitle: String?): String? {
            if (rawTitle.isNullOrBlank()) return null
            var t = rawTitle.replace(Regex("\\s+"), " ").trim()
            if (t.isBlank() || t.startsWith("http://", true) || t.startsWith("https://", true)) {
                return null
            }
            // Trim common browser/platform suffixes if a strong prefix exists
            val separators = listOf(" — D Browser", " - D Browser", " - YouTube", " | SoundCloud", " - Vimeo", " - Dailymotion")
            for (sep in separators) {
                val idx = t.indexOf(sep, ignoreCase = true)
                if (idx >= 4) {
                    t = t.substring(0, idx).trim()
                }
            }
            return t.takeIf { it.length >= 2 && !it.equals("New Tab", ignoreCase = true) }
        }

        fun isGarbageOrNumericName(nameWithoutExt: String): Boolean {
            val trimmed = nameWithoutExt.trim()
            if (trimmed.length < 2) return true
            if (DIGITS_OR_RES_ONLY_REGEX.matches(trimmed)) return true
            if (HEX_OR_HASH_REGEX.matches(trimmed)) return true
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower in GENERIC_NAME_WORDS) return true
            // Check if > 70% digits or no letters at all
            val letterCount = trimmed.count { it.isLetter() }
            if (letterCount < 2) return true
            return false
        }
    }

    private val seenUrls = ConcurrentHashMap.newKeySet<String>()
    private val _items = MutableStateFlow<List<DetectedMediaItem>>(emptyList())
    val items: StateFlow<List<DetectedMediaItem>> = _items.asStateFlow()

    fun clear() {
        seenUrls.clear()
        _items.value = emptyList()
    }

    fun inspectUrl(
        rawUrl: String,
        domLabel: String? = null,
        pageTitle: String? = null,
    ) {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            return
        }

        val lower = cleanUrl.lowercase(Locale.ROOT)
        if (DRM_KEYWORDS.any { lower.contains(it) }) return
        if (AdBlockEngine.isBlocked(cleanUrl)) return

        val extension = extractExtension(cleanUrl) ?: return
        val isAudio = extension in AUDIO_EXTENSIONS
        val category = when {
            extension in DOCUMENT_EXTENSIONS -> MediaCategory.DOCUMENT
            extension in MEDIA_EXTENSIONS -> MediaCategory.MEDIA_STREAM
            extension in HLS_EXTENSIONS -> MediaCategory.HLS_PLAYLIST
            else -> return
        }

        val resolution = inferResolutionFromName(cleanUrl)
        val resolved = resolveHumanReadableName(
            url = cleanUrl,
            extension = extension,
            contentDispositionName = null,
            domLabel = domLabel,
            pageTitle = pageTitle,
            resolution = resolution,
        )

        if (!seenUrls.add(cleanUrl)) {
            // Upgrade existing item's name if DOM scan or updated pageTitle brought a better label
            upgradeItemNameIfBetter(cleanUrl, resolved, extension)
            return
        }

        val item = DetectedMediaItem(
            id = cleanUrl,
            url = cleanUrl,
            displayTitle = resolved.displayTitle,
            fileName = resolved.fileName,
            extension = extension.uppercase(Locale.ROOT),
            category = category,
            isAudio = isAudio,
            resolution = resolution,
            nameSource = resolved.source,
        )

        _items.update { current -> (listOf(item) + current).take(80) }

        scope.launch(Dispatchers.IO) {
            if (category == MediaCategory.HLS_PLAYLIST) {
                parseHlsPlaylist(cleanUrl, resolved.displayTitle, pageTitle)
            } else {
                probeContentHeadersAndLength(cleanUrl, extension, domLabel, pageTitle, resolution)
            }
        }
    }

    private data class ResolvedName(
        val displayTitle: String,
        val fileName: String,
        val source: NameSource,
    )

    private fun resolveHumanReadableName(
        url: String,
        extension: String,
        contentDispositionName: String?,
        domLabel: String?,
        pageTitle: String?,
        resolution: String?,
    ): ResolvedName {
        // Priority 1: Content-Disposition header filename
        val cdBase = contentDispositionName?.let { raw ->
            val stripped = raw.substringBeforeLast('.').ifBlank { raw }
            cleanCandidateTitle(stripped)
        }
        if (cdBase != null && !isGarbageOrNumericName(cdBase)) {
            val titleWithRes = appendResolutionIfHelpful(cdBase, resolution)
            return ResolvedName(
                displayTitle = titleWithRes,
                fileName = buildSanitizedFileNameWithExtension(titleWithRes, extension),
                source = NameSource.CONTENT_DISPOSITION,
            )
        }

        // Priority 2a: DOM attribute (download, aria-label, title, alt, heading)
        val cleanDom = cleanCandidateTitle(domLabel)
        if (cleanDom != null && !isGarbageOrNumericName(cleanDom)) {
            val titleWithRes = appendResolutionIfHelpful(cleanDom, resolution)
            return ResolvedName(
                displayTitle = titleWithRes,
                fileName = buildSanitizedFileNameWithExtension(titleWithRes, extension),
                source = NameSource.DOM_ATTR,
            )
        }

        // Priority 3 (checked against Priority 2b Page Title): Decode URL path and strip numeric IDs/query params
        val urlSlug = extractCleanUrlSlug(url)
        val cleanPage = cleanPageTitle(pageTitle)

        // If URL slug is clearly human-readable (e.g., "kotlin_coroutines_guide"), use it or prefer pageTitle if slug is generic/numeric
        if (urlSlug != null && !isGarbageOrNumericName(urlSlug)) {
            val titleWithRes = appendResolutionIfHelpful(urlSlug, resolution)
            return ResolvedName(
                displayTitle = titleWithRes,
                fileName = buildSanitizedFileNameWithExtension(titleWithRes, extension),
                source = NameSource.URL_SLUG,
            )
        }

        // Priority 2b: Active WebView pageTitle when URL path is numeric/hash/generic
        if (cleanPage != null) {
            val titleWithRes = appendResolutionIfHelpful(cleanPage, resolution)
            return ResolvedName(
                displayTitle = titleWithRes,
                fileName = buildSanitizedFileNameWithExtension(titleWithRes, extension),
                source = NameSource.PAGE_TITLE,
            )
        }

        // Fallback: Domain + Media Type
        val domain = runCatching {
            URI(url).host?.removePrefix("www.")?.substringBefore('.')
        }.getOrNull()?.replaceFirstChar { it.uppercase(Locale.ROOT) }.orEmpty()
        val typeNoun = when {
            extension in AUDIO_EXTENSIONS -> "Audio Track"
            extension in DOCUMENT_EXTENSIONS -> "Document"
            else -> "Video"
        }
        val fallbackTitle = listOfNotNull(
            domain.takeIf { it.isNotBlank() },
            typeNoun,
            resolution,
        ).joinToString(" ")

        return ResolvedName(
            displayTitle = fallbackTitle,
            fileName = buildSanitizedFileNameWithExtension(fallbackTitle, extension),
            source = NameSource.FALLBACK,
        )
    }

    private fun upgradeItemNameIfBetter(id: String, resolved: ResolvedName, extension: String) {
        _items.update { list ->
            list.map { item ->
                if (item.id == id && resolved.source.rank > item.nameSource.rank) {
                    item.copy(
                        displayTitle = resolved.displayTitle,
                        fileName = buildSanitizedFileNameWithExtension(resolved.displayTitle, extension),
                        nameSource = resolved.source,
                    )
                } else {
                    item
                }
            }
        }
    }

    private suspend fun probeContentHeadersAndLength(
        url: String,
        fallbackExt: String,
        domLabel: String?,
        pageTitle: String?,
        resolution: String?,
    ) = withContext(Dispatchers.IO) {
        val client = proxyManager.getOkHttpClient()
        var lengthBytes: Long? = null
        var dispositionHeader: String? = null
        var contentTypeHeader: String? = null

        try {
            val headReq = Request.Builder().url(url).head().build()
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val headerLen = resp.header("Content-Length")?.toLongOrNull()
                    if (headerLen != null && headerLen > 0L) {
                        lengthBytes = headerLen
                    }
                    dispositionHeader = resp.header("Content-Disposition")
                    contentTypeHeader = resp.header("Content-Type")
                }
            }
            if (lengthBytes == null || dispositionHeader == null) {
                val rangeReq = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=0-0")
                    .get()
                    .build()
                client.newCall(rangeReq).execute().use { resp ->
                    val contentRange = resp.header("Content-Range")
                    val totalFromRange = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
                    if (lengthBytes == null && totalFromRange != null && totalFromRange > 0L) {
                        lengthBytes = totalFromRange
                    }
                    if (dispositionHeader == null) {
                        dispositionHeader = resp.header("Content-Disposition")
                    }
                    if (contentTypeHeader == null) {
                        contentTypeHeader = resp.header("Content-Type")
                    }
                }
            }
        } catch (_: Exception) {
            // Keep existing metadata and mark probed
        }

        val parsedCdName = parseContentDispositionFilename(dispositionHeader)
        val refinedExt = parsedCdName?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it in DOCUMENT_EXTENSIONS || it in MEDIA_EXTENSIONS || it in HLS_EXTENSIONS }
            ?: extensionFromMime(contentTypeHeader)
            ?: fallbackExt

        val resolvedCd = if (!parsedCdName.isNullOrBlank()) {
            resolveHumanReadableName(
                url = url,
                extension = refinedExt,
                contentDispositionName = parsedCdName,
                domLabel = domLabel,
                pageTitle = pageTitle,
                resolution = resolution,
            )
        } else {
            null
        }

        _items.update { list ->
            list.map { item ->
                if (item.id == url) {
                    val shouldUpdateName = resolvedCd != null && resolvedCd.source.rank >= item.nameSource.rank
                    item.copy(
                        sizeBytes = lengthBytes ?: item.sizeBytes,
                        sizeProbed = true,
                        displayTitle = if (shouldUpdateName) resolvedCd!!.displayTitle else item.displayTitle,
                        fileName = if (shouldUpdateName) resolvedCd!!.fileName else item.fileName,
                        extension = refinedExt.uppercase(Locale.ROOT),
                        isAudio = refinedExt in AUDIO_EXTENSIONS || item.isAudio,
                        nameSource = if (shouldUpdateName) resolvedCd!!.source else item.nameSource,
                    )
                } else {
                    item
                }
            }
        }
    }

    private suspend fun parseHlsPlaylist(
        masterUrl: String,
        baseDisplayTitle: String,
        pageTitle: String?,
    ) = withContext(Dispatchers.IO) {
        val client = proxyManager.getOkHttpClient()
        try {
            val request = Request.Builder().url(masterUrl).get().build()
            val (body, cdHeader) = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    markSizeProbed(masterUrl, null)
                    return@withContext
                }
                (response.body?.string().orEmpty()) to response.header("Content-Disposition")
            }

            val cdName = parseContentDispositionFilename(cdHeader)
                ?.substringBeforeLast('.')
                ?.let { cleanCandidateTitle(it) }
                ?.takeIf { !isGarbageOrNumericName(it) }
            val effectiveBaseTitle = cdName ?: baseDisplayTitle

            // Respect DRM/encrypted HLS boundaries
            val upperBody = body.uppercase(Locale.ROOT)
            if (upperBody.contains("SAMPLE-AES") ||
                upperBody.contains("URN:UUID:") ||
                upperBody.contains("COM.WIDEVINE") ||
                upperBody.contains("COM.APPLE.FPS")
            ) {
                _items.update { list -> list.filterNot { it.id == masterUrl } }
                return@withContext
            }

            val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            val variants = mutableListOf<DetectedMediaItem>()

            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    val attrs = line.removePrefix("#EXT-X-STREAM-INF:")
                    val resolution = Regex("RESOLUTION=(\\d+x\\d+)")
                        .find(attrs)?.groupValues?.get(1)
                        ?.let { res ->
                            val height = res.substringAfter('x')
                            "${height}p"
                        }
                    val bandwidthKbps = Regex("BANDWIDTH=(\\d+)")
                        .find(attrs)?.groupValues?.get(1)?.toLongOrNull()?.div(1000L)?.toInt()

                    val nextUrlLine = lines.getOrNull(i + 1)
                    if (nextUrlLine != null && !nextUrlLine.startsWith("#")) {
                        val resolvedUrl = resolveRelativeUrl(masterUrl, nextUrlLine)
                        if (resolvedUrl != null && seenUrls.add(resolvedUrl)) {
                            val resLabel = resolution ?: bandwidthKbps?.let { "${it}kbps" }
                            val variantTitle = appendResolutionIfHelpful(effectiveBaseTitle, resLabel)
                            val fallbackPage = cleanPageTitle(pageTitle)
                            val finalTitle = if (isGarbageOrNumericName(variantTitle) && fallbackPage != null) {
                                appendResolutionIfHelpful(fallbackPage, resLabel)
                            } else {
                                variantTitle
                            }
                            variants.add(
                                DetectedMediaItem(
                                    id = resolvedUrl,
                                    url = resolvedUrl,
                                    displayTitle = finalTitle,
                                    fileName = buildSanitizedFileNameWithExtension(finalTitle, "m3u8"),
                                    extension = "HLS",
                                    category = MediaCategory.HLS_PLAYLIST,
                                    isAudio = false,
                                    resolution = resolution ?: bandwidthKbps?.let { "$it kbps" },
                                    bandwidthKbps = bandwidthKbps,
                                    sizeProbed = true,
                                    nameSource = if (cdName != null) NameSource.CONTENT_DISPOSITION else NameSource.PAGE_TITLE,
                                ),
                            )
                        }
                        i++
                    }
                }
                i++
            }

            if (variants.isNotEmpty()) {
                val sorted = variants.sortedByDescending {
                    it.resolution?.removeSuffix("p")?.toIntOrNull() ?: (it.bandwidthKbps ?: 0)
                }
                _items.update { list ->
                    val withoutMaster = list.filterNot { it.id == masterUrl }
                    (sorted + withoutMaster).take(80)
                }
                sorted.forEach { variant ->
                    estimateHlsVariantSize(variant.url, variant.bandwidthKbps)
                }
            } else {
                markSizeProbed(masterUrl, null)
                estimateHlsMediaPlaylistSize(masterUrl, body)
            }
        } catch (_: Exception) {
            markSizeProbed(masterUrl, null)
        }
    }

    private suspend fun estimateHlsVariantSize(variantUrl: String, bandwidthKbps: Int?) {
        if (bandwidthKbps == null || bandwidthKbps <= 0) return
        val client = proxyManager.getOkHttpClient()
        try {
            val body = client.newCall(Request.Builder().url(variantUrl).get().build()).execute()
                .use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            val durationSec = sumExtInfDurations(body)
            if (durationSec > 0.0) {
                val estimatedBytes = ((bandwidthKbps * 1000.0 / 8.0) * durationSec).toLong()
                markSizeProbed(variantUrl, estimatedBytes)
            }
        } catch (_: Exception) {
            // Keep stream label
        }
    }

    private suspend fun estimateHlsMediaPlaylistSize(playlistUrl: String, body: String) {
        val durationSec = sumExtInfDurations(body)
        if (durationSec <= 0.0) return
        val firstSegmentLine = body.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return
        val segUrl = resolveRelativeUrl(playlistUrl, firstSegmentLine) ?: return
        try {
            val client = proxyManager.getOkHttpClient()
            val segCount = body.lineSequence().count { it.trim().startsWith("#EXTINF:") }
            val headBytes = client.newCall(Request.Builder().url(segUrl).head().build()).execute()
                .use { it.header("Content-Length")?.toLongOrNull() }
            if (headBytes != null && headBytes > 0L && segCount > 0) {
                markSizeProbed(playlistUrl, headBytes * segCount)
            }
        } catch (_: Exception) {
            // Ignore estimate failures
        }
    }

    private fun sumExtInfDurations(playlistBody: String): Double {
        return Regex("#EXTINF:([0-9.]+)")
            .findAll(playlistBody)
            .sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
    }

    private fun markSizeProbed(id: String, sizeBytes: Long?) {
        _items.update { list ->
            list.map { item ->
                if (item.id == id) item.copy(sizeBytes = sizeBytes, sizeProbed = true) else item
            }
        }
    }

    /**
     * Queues a direct HTTP/HTTPS file into Android's native DownloadManager with a
     * sanitized human-readable filename and proper extension inside public Downloads.
     */
    fun enqueueDownload(item: DetectedMediaItem): Boolean {
        return try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return false
            val targetExt = item.extension.lowercase(Locale.ROOT).let {
                if (it == "HLS") "mp4" else it
            }
            val safeFileName = buildSanitizedFileNameWithExtension(item.displayTitle, targetExt)
            val request = DownloadManager.Request(Uri.parse(item.url))
                .setTitle(item.displayTitle)
                .setDescription("D Browser zero-trace download")
                .addRequestHeader("DNT", "1")
                .addRequestHeader("User-Agent", proxyManager.currentUserAgent.value)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeFileName)

            manager.enqueue(request)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Downloads and merges segments of an open, non-DRM HLS (.m3u8) playlist into a single .ts file
     * inside the public Downloads directory using the human-readable title.
     */
    fun downloadAndMergeHls(
        item: DetectedMediaItem,
        onFinished: (Boolean, String) -> Unit,
    ) {
        scope.launch(Dispatchers.IO) {
            updateHlsState(item.id, 0.02f, "Fetching manifest…")
            try {
                val client = proxyManager.getOkHttpClient()
                val manifestBody = client.newCall(Request.Builder().url(item.url).get().build())
                    .execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("Manifest HTTP ${resp.code}")
                        }
                        resp.body?.string().orEmpty()
                    }

                val upper = manifestBody.uppercase(Locale.ROOT)
                if (upper.contains("EXT-X-KEY") || upper.contains("SAMPLE-AES")) {
                    updateHlsState(item.id, null, "Encrypted stream unsupported")
                    withContext(Dispatchers.Main) {
                        onFinished(false, "Protected/encrypted HLS streams cannot be merged")
                    }
                    return@launch
                }

                val segments = manifestBody.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .mapNotNull { resolveRelativeUrl(item.url, it) }
                    .toList()

                if (segments.isEmpty()) {
                    updateHlsState(item.id, null, "No segments found")
                    withContext(Dispatchers.Main) {
                        onFinished(false, "No downloadable segments found in playlist")
                    }
                    return@launch
                }

                val outputName = buildSanitizedFileNameWithExtension(item.displayTitle, "ts")
                var totalBytes = 0L

                val writeStream: (java.io.OutputStream) -> Unit = { out ->
                    segments.forEachIndexed { idx, segUrl ->
                        val req = Request.Builder().url(segUrl).get().build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                resp.body?.byteStream()?.use { input ->
                                    val buffer = ByteArray(16 * 1024)
                                    var read: Int
                                    while (input.read(buffer).also { read = it } != -1) {
                                        out.write(buffer, 0, read)
                                        totalBytes += read
                                    }
                                }
                            }
                        }
                        val progress = (idx + 1).toFloat() / segments.size.toFloat()
                        updateHlsState(
                            item.id,
                            progress,
                            "${idx + 1}/${segments.size} segments",
                        )
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, outputName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp2t")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("Unable to create Downloads entry")
                    resolver.openOutputStream(uri)?.use(writeStream)
                        ?: throw IllegalStateException("Unable to open output stream")
                } else {
                    @Suppress("DEPRECATION")
                    val downloadsDir =
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!downloadsDir.exists()) downloadsDir.mkdirs()
                    FileOutputStream(File(downloadsDir, outputName)).use(writeStream)
                }

                updateHlsState(item.id, 1f, "Saved $outputName")
                markSizeProbed(item.id, totalBytes)
                withContext(Dispatchers.Main) {
                    onFinished(true, "Saved $outputName to Downloads")
                }
            } catch (e: Exception) {
                updateHlsState(item.id, null, "Failed: ${e.message?.take(30) ?: "error"}")
                withContext(Dispatchers.Main) {
                    onFinished(false, "HLS merge failed: ${e.message ?: "network error"}")
                }
            }
        }
    }

    private fun updateHlsState(id: String, progress: Float?, status: String?) {
        _items.update { list ->
            list.map { item ->
                if (item.id == id) {
                    item.copy(hlsProgress = progress, hlsStatus = status)
                } else {
                    item
                }
            }
        }
    }

    private fun extractExtension(url: String): String? {
        val pathOnly = url.substringBefore('?').substringBefore('#')
        val lastSegment = pathOnly.substringAfterLast('/', "")
        val ext = lastSegment.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext.takeIf { it.isNotEmpty() && it.length <= 6 }
    }

    private fun extensionFromMime(contentType: String?): String? {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when (mime) {
            "application/pdf" -> "pdf"
            "application/epub+zip" -> "epub"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/aac" -> "m4a"
            "audio/flac" -> "flac"
            "audio/ogg" -> "ogg"
            "audio/wav" -> "wav"
            "application/vnd.apple.mpegurl", "application/x-mpegurl" -> "m3u8"
            else -> null
        }
    }

    private fun extractCleanUrlSlug(url: String): String? {
        val pathOnly = url.substringBefore('?').substringBefore('#')
        val rawSegment = pathOnly.substringAfterLast('/', "")
        if (rawSegment.isBlank()) return null
        val decoded = runCatching { Uri.decode(rawSegment) }.getOrDefault(rawSegment)
        val withoutExt = decoded.substringBeforeLast('.')
        // Strip trailing numeric/hash IDs (e.g. "ocean_doc-9843120" -> "ocean_doc")
        val stripped = withoutExt.replace(TRAILING_RANDOM_ID_REGEX, "").trim('-', '_', ' ')
        return cleanCandidateTitle(stripped.replace('_', ' ').replace('-', ' '))
    }

    private fun cleanCandidateTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.', '_', '-')
        return cleaned.takeIf { it.length >= 2 }?.take(90)
    }

    private fun appendResolutionIfHelpful(title: String, resolution: String?): String {
        if (resolution.isNullOrBlank()) return title
        return if (title.contains(resolution, ignoreCase = true)) {
            title
        } else {
            "$title ($resolution)"
        }
    }

    private fun inferResolutionFromName(url: String): String? {
        val match = Regex("\\b(240|360|480|720|1080|1440|2160)p\\b", RegexOption.IGNORE_CASE)
            .find(url)
        return match?.groupValues?.get(1)?.let { "${it}p" }
    }

    private fun resolveRelativeUrl(baseUrl: String, target: String): String? {
        return try {
            URI(baseUrl).resolve(target).toString()
        } catch (_: Exception) {
            null
        }
    }
}
