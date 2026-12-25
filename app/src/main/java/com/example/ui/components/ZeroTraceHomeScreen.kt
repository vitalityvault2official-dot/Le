package com.example.ui.components

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BrowserUiState
import com.example.R
import com.example.SearchCategory
import com.example.ui.theme.AmberSignal
import com.example.ui.theme.CyberMint
import com.example.ui.theme.CyberMintDim
import com.example.ui.theme.EmberCoral
import com.example.ui.theme.IceCyan
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim
import com.example.ui.theme.VoidBlack

private val ChromeBlue = Color(0xFF8AB4F8)

private data class QuickShortcut(
    val label: String,
    val badge: String,
    val url: String,
    val accent: Color,
)

private val CHROME_SHORTCUTS = listOf(
    QuickShortcut("DDG Lite", "D", "https://lite.duckduckgo.com/lite/", EmberCoral),
    QuickShortcut("Brave", "B", "https://search.brave.com/", AmberSignal),
    QuickShortcut("Mojeek", "M", "https://www.mojeek.com/", IceCyan),
    QuickShortcut("Startpage", "S", "https://www.startpage.com/", CyberMint),
    QuickShortcut("Qwant", "Q", "https://lite.qwant.com/", VioletTor),
    QuickShortcut("Wikipedia", "W", "https://en.m.wikipedia.org/", ChromeBlue),
    QuickShortcut("Archive", "A", "https://archive.org/", TextPrimary),
    QuickShortcut("EFF", "E", "https://www.eff.org/", CyberMint),
)

@Composable
fun ZeroTraceHomeScreen(
    uiState: BrowserUiState,
    onSubmitQuery: (String) -> Unit,
    onSelectCategory: (SearchCategory) -> Unit,
    onOpenNetworkDrawer: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onRotateUserAgent: () -> Unit,
    onNotifyMessage: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var homeQuery by remember { mutableStateOf("") }

    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim()
            if (!spoken.isNullOrBlank()) {
                homeQuery = spoken
                onSubmitQuery(spoken)
            }
        }
    }

    val launchVoiceSearch: () -> Unit = {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search privately")
        }
        if (intent.resolveActivity(context.packageManager) != null) {
            voiceLauncher.launch(intent)
        } else {
            onNotifyMessage("Voice search service is not available on this device")
        }
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(VoidBlack)
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ChromeBlue.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.15f),
                        radius = size.minDimension * 0.72f,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.15f),
                    radius = size.minDimension * 0.72f,
                )
            },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 22.dp),
        ) {
            Spacer(modifier = Modifier.height(14.dp))

            // Centered D Browser Emblem & Chrome-Style Wordmark
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ObsidianSurface,
                    border = BorderStroke(1.dp, CyberMint.copy(alpha = 0.28f)),
                    modifier = Modifier.size(46.dp),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_cinder_foreground_1798007384007),
                        contentDescription = "D Browser logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.app_name_bn),
                            style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "• ${stringResource(R.string.privacy_badge)}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = TextMuted,
                                fontSize = 10.sp,
                            ),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Prominent Rounded Chrome-Style Pill Search Bar
            Surface(
                shape = CircleShape,
                color = SlateContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = ChromeBlue,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (homeQuery.isEmpty()) {
                            Text(
                                text = uiState.selectedCategory.hintText,
                                style = MaterialTheme.typography.bodyMedium.copy(color = TextMuted),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = homeQuery,
                            onValueChange = { homeQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = TextPrimary,
                            ),
                            cursorBrush = SolidColor(ChromeBlue),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    if (homeQuery.isNotBlank()) {
                                        focusManager.clearFocus()
                                        onSubmitQuery(homeQuery)
                                    }
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_search_input"),
                        )
                    }

                    if (homeQuery.isEmpty()) {
                        IconButton(
                            onClick = launchVoiceSearch,
                            modifier = Modifier.testTag("home_voice_search_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Mic,
                                contentDescription = "Voice search",
                                tint = TextSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { homeQuery = "" },
                            modifier = Modifier.testTag("home_clear_search_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Clear search",
                                tint = TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(enabled = homeQuery.isNotBlank()) {
                                focusManager.clearFocus()
                                onSubmitQuery(homeQuery)
                            }
                            .testTag("home_search_submit"),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .background(
                                    color = if (homeQuery.isNotBlank()) CyberMint else ObsidianSurface,
                                    shape = CircleShape,
                                ),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = "Search",
                                tint = if (homeQuery.isNotBlank()) VoidBlack else TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Compact Category Chips Row directly below Search Bar
            SearchCategoryFilterRow(
                selectedCategory = uiState.selectedCategory,
                onSelectCategory = onSelectCategory,
                tagPrefix = "home_category_chip",
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Clean 4-Column Chrome-Style Quick Shortcuts Grid (2 rows x 4 columns)
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CHROME_SHORTCUTS.chunked(4).forEach { rowItems ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        rowItems.forEach { shortcut ->
                            ChromeShortcutTile(
                                shortcut = shortcut,
                                onClick = { onSubmitQuery(shortcut.url) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Compact Ephemeral Privacy Status Strip (Shield • Route • Agent)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CompactStatusPill(
                    icon = Icons.Outlined.Shield,
                    label = if (uiState.isAdBlockEnabled) "${uiState.blockedCount} blk" else "Paused",
                    accent = if (uiState.isAdBlockEnabled) CyberMint else AmberSignal,
                    onClick = onToggleAdBlock,
                    modifier = Modifier.weight(1f),
                )
                CompactStatusPill(
                    icon = Icons.Outlined.Dns,
                    label = uiState.routeBadge,
                    accent = IceCyan,
                    onClick = onOpenNetworkDrawer,
                    modifier = Modifier.weight(1f),
                )
                CompactStatusPill(
                    icon = Icons.Outlined.Fingerprint,
                    label = uiState.userAgentLabel.substringBefore(' '),
                    accent = EmberCoral,
                    onClick = onRotateUserAgent,
                    modifier = Modifier.weight(1f),
                )
            }

            if (uiState.burnCount > 0) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalFireDepartment,
                        contentDescription = null,
                        tint = EmberCoral,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${uiState.burnCount} session wipe${if (uiState.burnCount > 1) "s" else ""} • 0 bytes persisted",
                        style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChromeShortcutTile(
    shortcut: QuickShortcut,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp)
            .testTag("shortcut_${shortcut.label.lowercase().replace(' ', '_')}"),
    ) {
        Surface(
            shape = CircleShape,
            color = ObsidianSurface,
            border = BorderStroke(1.dp, shortcut.accent.copy(alpha = 0.28f)),
            modifier = Modifier.size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .background(shortcut.accent.copy(alpha = 0.14f), CircleShape),
                ) {
                    Text(
                        text = shortcut.badge,
                        style = MaterialTheme.typography.titleSmall.copy(
                            color = shortcut.accent,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = shortcut.label,
            style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun CompactStatusPill(
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun SearchCategoryFilterRow(
    selectedCategory: SearchCategory,
    onSelectCategory: (SearchCategory) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        SearchCategory.entries.forEach { category ->
            val isSelected = category == selectedCategory
            val isTorChip = category == SearchCategory.TOR
            val icon = when (category) {
                SearchCategory.ALL -> Icons.Outlined.Apps
                SearchCategory.VIDEOS -> Icons.Outlined.PlayCircle
                SearchCategory.IMAGES -> Icons.Outlined.Image
                SearchCategory.PDF -> Icons.Outlined.PictureAsPdf
                SearchCategory.MUSIC -> Icons.Outlined.MusicNote
                SearchCategory.TOR -> Icons.Outlined.Security
            }
            val activeAccent = if (isTorChip) VioletTor else CyberMint
            val activeBg = if (isTorChip) VioletTorDim else CyberMintDim
            val idleBorder = if (isTorChip) {
                VioletTor.copy(alpha = 0.38f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
            val idleText = if (isTorChip) VioletTor.copy(alpha = 0.9f) else TextSecondary

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable { onSelectCategory(category) }
                    .testTag("${tagPrefix}_${category.queryTag}"),
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isSelected) activeBg else ObsidianSurface,
                    border = BorderStroke(
                        width = if (isSelected) 1.3.dp else 1.dp,
                        color = if (isSelected) activeAccent else idleBorder,
                    ),
                    shadowElevation = if (isSelected) 6.dp else 0.dp,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSelected) activeAccent else idleText,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (isSelected) activeAccent else idleText,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
