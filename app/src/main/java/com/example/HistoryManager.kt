package com.example

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Calendar
import java.util.Locale
import java.util.UUID

enum class HistoryTimeRange(val label: String, val durationMs: Long?) {
    LAST_HOUR("Last hour", 60L * 60L * 1000L),
    LAST_24_HOURS("Last 24 hours", 24L * 60L * 60L * 1000L),
    LAST_7_DAYS("Last 7 days", 7L * 24L * 60L * 60L * 1000L),
    ALL_TIME("All time", null),
}

enum class HistoryDateGroup(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    OLDER("Older"),
}

data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val domain: String,
    val timestamp: Long = System.currentTimeMillis(),
)

/**
 * Chrome-style ephemeral session HistoryManager.
 * - Automatically records visited pages (ignoring empty/internal URLs and consecutive duplicate reloads)
 * - Groups entries by date (Today, Yesterday, Older)
 * - Supports live keyword filtering, single-item deletion, and selective Clear Browsing Data
 * - Completely wiped on Burn / Wipe Session
 */
class HistoryManager {

    private val _entries = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    fun recordVisit(rawUrl: String, rawTitle: String) {
        val url = rawUrl.trim()
        if (url.isEmpty() ||
            url.equals("about:blank", ignoreCase = true) ||
            url.startsWith("cinder://", ignoreCase = true) ||
            url.startsWith("https://cinder.local", ignoreCase = true)
        ) {
            return
        }
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return
        }

        val now = System.currentTimeMillis()
        val domain = runCatching {
            Uri.parse(url).host?.removePrefix("www.").orEmpty()
        }.getOrNull().orEmpty().ifBlank { url.take(40) }
        val title = rawTitle.trim().takeIf { it.isNotEmpty() && it != "about:blank" } ?: domain

        _entries.update { current ->
            val head = current.firstOrNull()
            // Ignore consecutive duplicate reloads — refresh title & timestamp instead
            if (head != null && normalize(head.url) == normalize(url)) {
                val updatedHead = head.copy(title = title, timestamp = now)
                listOf(updatedHead) + current.drop(1)
            } else {
                val newEntry = HistoryEntry(
                    title = title,
                    url = url,
                    domain = domain,
                    timestamp = now,
                )
                listOf(newEntry) + current
            }
        }
    }

    fun deleteEntry(entryId: String) {
        _entries.update { list -> list.filterNot { it.id == entryId } }
    }

    fun countInRange(range: HistoryTimeRange): Int {
        val duration = range.durationMs ?: return _entries.value.size
        val cutoff = System.currentTimeMillis() - duration
        return _entries.value.count { it.timestamp >= cutoff }
    }

    fun clearHistory(range: HistoryTimeRange): Int {
        var removedCount = 0
        val cutoff = range.durationMs?.let { System.currentTimeMillis() - it }
        _entries.update { list ->
            if (cutoff == null) {
                removedCount = list.size
                emptyList()
            } else {
                val kept = list.filter { it.timestamp < cutoff }
                removedCount = list.size - kept.size
                kept
            }
        }
        return removedCount
    }

    fun clearAll() {
        _entries.value = emptyList()
    }

    fun groupAndFilter(query: String): Map<HistoryDateGroup, List<HistoryEntry>> {
        val q = query.trim().lowercase(Locale.ROOT)
        val filtered = if (q.isEmpty()) {
            _entries.value
        } else {
            _entries.value.filter { entry ->
                entry.title.lowercase(Locale.ROOT).contains(q) ||
                    entry.url.lowercase(Locale.ROOT).contains(q) ||
                    entry.domain.lowercase(Locale.ROOT).contains(q)
            }
        }

        val todayStart = startOfDayMillis(daysAgo = 0)
        val yesterdayStart = startOfDayMillis(daysAgo = 1)

        val grouped = linkedMapOf<HistoryDateGroup, MutableList<HistoryEntry>>()
        for (entry in filtered) {
            val bucket = when {
                entry.timestamp >= todayStart -> HistoryDateGroup.TODAY
                entry.timestamp >= yesterdayStart -> HistoryDateGroup.YESTERDAY
                else -> HistoryDateGroup.OLDER
            }
            grouped.getOrPut(bucket) { mutableListOf() }.add(entry)
        }
        return grouped
    }

    private fun startOfDayMillis(daysAgo: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (daysAgo > 0) add(Calendar.DAY_OF_YEAR, -daysAgo)
        }.timeInMillis
    }

    private fun normalize(url: String): String {
        return url.trim()
            .removeSuffix("/")
            .lowercase(Locale.ROOT)
    }
}
