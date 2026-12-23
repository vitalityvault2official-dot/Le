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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class MediaCategory {
    DOCUMENT,
    MEDIA_STREAM,
    HLS_PLAYLIST,
}

data class DetectedMediaItem(
    val id: String,
    val url: String,
    val fileName: String,
    val extension: String,
    val category: MediaCategory,
    val resolution: String? = null,
    val bandwidthKbps: Int? = null,
    val sizeBytes: Long? = null,
    val sizeProbed: Boolean = false,
    val hlsProgress: Float? = null, // 0f..1f when actively merging open HLS segments
    val hlsStatus: String? = null,
) {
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
 * Monitors WebView network requests and DOM links for downloadable documents
 * (.pdf, .epub, .doc, .docx, .txt, .zip) and open media streams (.mp4, .webm,
 * .mkv, .mp3, .m3u8). Parses multi-resolution .m3u8 master playlists, performs
 * lightweight HEAD probes for Content-Length, and dispatches downloads to
 * Android's native DownloadManager or an open HLS segment merger.
 *
 * Strictly skips DRM/protected streams and license endpoints.
 */
class MediaSniffer(
    private val context: Context,
    private val proxyManager: ProxyManager,
    private val scope: CoroutineScope,
) {

    companion object {
        val DOCUMENT_EXTENSIONS = setOf("pdf", "epub", "doc", "docx", "txt", "zip")
        val MEDIA_EXTENSIONS = setOf("mp4", "webm", "mkv", "mp3")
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

        /** Read-only JS snippet to discover document and <video>/<source> links in open pages. */
        val DOM_SCAN_SCRIPT: String = """
            (function() {
              try {
                var urls = new Set();
                document.querySelectorAll('a[href], link[href]').forEach(function(el) {
                  if (el.href) urls.add(el.href);
                });
                document.querySelectorAll('video[src], audio[src], source[src]').forEach(function(el) {
                  if (el.src) urls.add(el.src);
                  if (el.currentSrc) urls.add(el.currentSrc);
                });
                return Array.from(urls).slice(0, 120);
              } catch (e) {
                return [];
              }
            })();
        """.trimIndent()
    }

    private val seenUrls = ConcurrentHashMap.newKeySet<String>()
    private val _items = MutableStateFlow<List<DetectedMediaItem>>(emptyList())
    val items: StateFlow<List<DetectedMediaItem>> = _items.asStateFlow()

    fun clear() {
        seenUrls.clear()
        _items.value = emptyList()
    }

    fun inspectUrl(rawUrl: String, labelHint: String? = null) {
        val cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            return
        }

        val lower = cleanUrl.lowercase(Locale.ROOT)
        // Strictly ignore DRM / protected streams
        if (DRM_KEYWORDS.any { lower.contains(it) }) return
        if (AdBlockEngine.isBlocked(cleanUrl)) return

        val extension = extractExtension(cleanUrl) ?: return
        val category = when {
            extension in DOCUMENT_EXTENSIONS -> MediaCategory.DOCUMENT
            extension in MEDIA_EXTENSIONS -> MediaCategory.MEDIA_STREAM
            extension in HLS_EXTENSIONS -> MediaCategory.HLS_PLAYLIST
            else -> return
        }

        if (!seenUrls.add(cleanUrl)) return

        val fileName = deriveFileName(cleanUrl, extension, labelHint)
        val item = DetectedMediaItem(
            id = cleanUrl,
            url = cleanUrl,
            fileName = fileName,
            extension = extension.uppercase(Locale.ROOT),
            category = category,
            resolution = inferResolutionFromName(cleanUrl),
        )

        _items.update { current -> (listOf(item) + current).take(80) }

        scope.launch(Dispatchers.IO) {
            if (category == MediaCategory.HLS_PLAYLIST) {
                parseHlsPlaylist(cleanUrl, fileName)
            } else {
                probeContentLength(cleanUrl)
            }
        }
    }

    private suspend fun probeContentLength(url: String) = withContext(Dispatchers.IO) {
        val client = proxyManager.getOkHttpClient()
        var lengthBytes: Long? = null
        try {
            val headReq = Request.Builder().url(url).head().build()
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val headerLen = resp.header("Content-Length")?.toLongOrNull()
                    if (headerLen != null && headerLen > 0L) {
                        lengthBytes = headerLen
                    }
                }
            }
            // Fallback Range probe if HEAD is disallowed or Content-Length omitted
            if (lengthBytes == null) {
                val rangeReq = Request.Builder()
                    .url(url)
                    .header("Range", "bytes=0-0")
                    .get()
                    .build()
                client.newCall(rangeReq).execute().use { resp ->
                    val contentRange = resp.header("Content-Range")
                    val totalFromRange = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
                    if (totalFromRange != null && totalFromRange > 0L) {
                        lengthBytes = totalFromRange
                    }
                }
            }
        } catch (_: Exception) {
            // Keep sizeBytes = null, mark probed
        }

        _items.update { list ->
            list.map { item ->
                if (item.id == url) {
                    item.copy(sizeBytes = lengthBytes, sizeProbed = true)
                } else {
                    item
                }
            }
        }
    }

    private suspend fun parseHlsPlaylist(masterUrl: String, baseFileName: String) =
        withContext(Dispatchers.IO) {
            val client = proxyManager.getOkHttpClient()
            try {
                val request = Request.Builder().url(masterUrl).get().build()
                val body = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        markSizeProbed(masterUrl, null)
                        return@withContext
                    }
                    response.body?.string().orEmpty()
                }

                // Respect DRM/encrypted HLS boundaries
                val upperBody = body.uppercase(Locale.ROOT)
                if (upperBody.contains("SAMPLE-AES") ||
                    upperBody.contains("URN:UUID:") ||
                    upperBody.contains("COM.WIDEVINE") ||
                    upperBody.contains("COM.APPLE.FPS")
                ) {
                    // Remove protected playlist from list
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
                                val resTag = resolution ?: bandwidthKbps?.let { "${it}kbps" } ?: "stream"
                                val cleanBase = baseFileName.substringBeforeLast('.')
                                variants.add(
                                    DetectedMediaItem(
                                        id = resolvedUrl,
                                        url = resolvedUrl,
                                        fileName = "${cleanBase}_${resTag}.m3u8",
                                        extension = "HLS",
                                        category = MediaCategory.HLS_PLAYLIST,
                                        resolution = resolution ?: bandwidthKbps?.let { "$it kbps" },
                                        bandwidthKbps = bandwidthKbps,
                                        sizeProbed = true,
                                    ),
                                )
                            }
                            i++
                        }
                    }
                    i++
                }

                if (variants.isNotEmpty()) {
                    // Estimate approximate size for each variant using duration if available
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
                    // Media playlist (single stream) — mark probed & estimate segment count size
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
     * Queues a direct HTTP/HTTPS file into Android's native DownloadManager.
     */
    fun enqueueDownload(item: DetectedMediaItem): Boolean {
        return try {
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return false
            val safeName = sanitizeFileName(item.fileName)
            val request = DownloadManager.Request(Uri.parse(item.url))
                .setTitle(safeName)
                .setDescription("Cinder zero-trace download")
                .addRequestHeader("DNT", "1")
                .addRequestHeader("User-Agent", proxyManager.currentUserAgent.value)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)

            manager.enqueue(request)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Downloads and merges segments of an open, non-DRM HLS (.m3u8) playlist into a single .ts file
     * inside the public Downloads directory.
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

                val outputName = sanitizeFileName(item.fileName.substringBeforeLast('.') + ".ts")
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

    private fun deriveFileName(url: String, extension: String, labelHint: String?): String {
        val pathOnly = url.substringBefore('?').substringBefore('#')
        val candidate = pathOnly.substringAfterLast('/', "")
        val base = when {
            candidate.isNotBlank() -> candidate
            !labelHint.isNullOrBlank() -> "${labelHint.take(40)}.$extension"
            else -> "cinder_file.$extension"
        }
        return sanitizeFileName(Uri.decode(base))
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.')
        return cleaned.ifEmpty { "cinder_download" }.take(96)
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
