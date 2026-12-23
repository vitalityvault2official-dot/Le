package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.HistoryDateGroup
import com.example.HistoryEntry
import com.example.HistoryTimeRange
import com.example.R
import com.example.ui.theme.CyberMint
import com.example.ui.theme.EmberCoral
import com.example.ui.theme.EmberCoralDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.IceCyanDim
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidBlack
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    groupedHistory: Map<HistoryDateGroup, List<HistoryEntry>>,
    totalHistoryCount: Int,
    searchQuery: String,
    countForRange: (HistoryTimeRange) -> Int,
    onSearchQueryChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenEntry: (HistoryEntry) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onClearBrowsingData: (
        range: HistoryTimeRange,
        clearHistory: Boolean,
        clearCookies: Boolean,
        clearCache: Boolean,
    ) -> Unit,
) {
    var showClearDialog by remember { mutableStateOf(false) }

    Surface(
        color = VoidBlack,
        modifier = Modifier
            .fillMaxSize()
            .testTag("history_screen"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top Toolbar + Prominent "Clear Browsing Data..." button
            Surface(color = ObsidianSurface, modifier = Modifier.fillMaxWidth()) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("close_history_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.nav_history),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                text = "$totalHistoryCount visited • session only",
                                style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                            )
                        }
                    }

                    // Prominent "Clear Browsing Data..." button
                    OutlinedButton(
                        onClick = { showClearDialog = true },
                        border = BorderStroke(1.dp, EmberCoral.copy(alpha = 0.55f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = EmberCoralDim.copy(alpha = 0.55f),
                            contentColor = EmberCoral,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .testTag("clear_browsing_data_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.clear_browsing_data),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // History Search Filter Bar
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SlateContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .padding(horizontal = 14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.search_history_hint),
                                        style = MaterialTheme.typography.bodyMedium.copy(color = TextMuted),
                                    )
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = onSearchQueryChange,
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                                    cursorBrush = SolidColor(CyberMint),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("history_search_input"),
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChange("") }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Clear search",
                                        tint = TextMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }

            if (groupedHistory.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(28.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(56.dp)
                                .background(IceCyanDim, RoundedCornerShape(16.dp)),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.History,
                                contentDescription = null,
                                tint = IceCyan,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = if (searchQuery.isBlank()) {
                                stringResource(R.string.history_empty_title)
                            } else {
                                "No matches for \"$searchQuery\""
                            },
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.history_empty_subtitle),
                            style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    groupedHistory.forEach { (group, entries) ->
                        item(key = "header_${group.name}") {
                            Text(
                                text = group.label.uppercase(Locale.ROOT),
                                style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                                modifier = Modifier.padding(
                                    start = 6.dp,
                                    top = 6.dp,
                                    bottom = 2.dp,
                                ),
                            )
                        }
                        items(entries, key = { it.id }) { entry ->
                            HistoryRowCard(
                                entry = entry,
                                onOpen = { onOpenEntry(entry) },
                                onDelete = { onDeleteEntry(entry.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showClearDialog) {
        ClearBrowsingDataDialog(
            countForRange = countForRange,
            onDismiss = { showClearDialog = false },
            onConfirmClear = { range, clearHistory, clearCookies, clearCache ->
                showClearDialog = false
                onClearBrowsingData(range, clearHistory, clearCookies, clearCache)
            },
        )
    }
}

@Composable
private fun HistoryRowCard(
    entry: HistoryEntry,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val timeText = remember(entry.timestamp) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(entry.timestamp))
    }
    val initial = entry.domain.firstOrNull()?.uppercaseChar()?.toString() ?: "W"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onOpen),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .background(SlateContainer, CircleShape),
            ) {
                Text(
                    text = initial,
                    style = MaterialTheme.typography.titleSmall.copy(color = IceCyan),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${entry.domain} • $timeText",
                    style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_history_${entry.id}"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = "Delete history entry",
                    tint = TextMuted,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClearBrowsingDataDialog(
    countForRange: (HistoryTimeRange) -> Int,
    onDismiss: () -> Unit,
    onConfirmClear: (
        range: HistoryTimeRange,
        clearHistory: Boolean,
        clearCookies: Boolean,
        clearCache: Boolean,
    ) -> Unit,
) {
    var selectedRange by remember { mutableStateOf(HistoryTimeRange.LAST_HOUR) }
    var clearHistory by remember { mutableStateOf(true) }
    var clearCookies by remember { mutableStateOf(true) }
    var clearCache by remember { mutableStateOf(true) }

    val matchingCount = countForRange(selectedRange)
    val canClear = clearHistory || clearCookies || clearCache

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        title = {
            Text(
                text = "Clear browsing data",
                style = MaterialTheme.typography.headlineSmall,
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "TIME RANGE",
                    style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HistoryTimeRange.entries.forEach { range ->
                        val selected = selectedRange == range
                        FilterChip(
                            selected = selected,
                            onClick = { selectedRange = range },
                            label = {
                                Text(
                                    text = range.label,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = EmberCoralDim,
                                selectedLabelColor = EmberCoral,
                                containerColor = SlateContainer,
                                labelColor = TextSecondary,
                            ),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                ClearDataCheckboxRow(
                    title = "Browsing history",
                    subtitle = "$matchingCount item${if (matchingCount == 1) "" else "s"} in range",
                    checked = clearHistory,
                    onCheckedChange = { clearHistory = it },
                )
                ClearDataCheckboxRow(
                    title = "Cookies and site data",
                    subtitle = "Clears session cookies & WebStorage",
                    checked = clearCookies,
                    onCheckedChange = { clearCookies = it },
                )
                ClearDataCheckboxRow(
                    title = "Cached images and files",
                    subtitle = "Frees RAM and temporary cache",
                    checked = clearCache,
                    onCheckedChange = { clearCache = it },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmClear(selectedRange, clearHistory, clearCookies, clearCache) },
                enabled = canClear,
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmberCoral,
                    contentColor = VoidBlack,
                ),
                modifier = Modifier.testTag("confirm_clear_data_button"),
            ) {
                Text(
                    text = stringResource(R.string.clear_data),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ClearDataCheckboxRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = EmberCoral,
                checkmarkColor = VoidBlack,
                uncheckedColor = TextMuted,
            ),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(color = TextPrimary),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(color = TextMuted),
            )
        }
    }
}
