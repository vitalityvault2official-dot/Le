package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidBlack

private data class QuickBookmark(val label: String, val url: String)

private val QUICK_TARGETS = listOf(
    QuickBookmark("DDG Lite", "https://lite.duckduckgo.com/lite/"),
    QuickBookmark("Mojeek", "https://www.mojeek.com/"),
    QuickBookmark("Wikipedia", "https://en.m.wikipedia.org/"),
    QuickBookmark("Archive.org", "https://archive.org/"),
    QuickBookmark("EFF Privacy", "https://www.eff.org/"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZeroTraceHomeScreen(
    uiState: BrowserUiState,
    onSubmitQuery: (String) -> Unit,
    onSelectCategory: (SearchCategory) -> Unit,
    onOpenNetworkDrawer: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onRotateUserAgent: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var homeQuery by remember { mutableStateOf("") }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(VoidBlack)
            .drawBehind {
                // Atmospheric emerald & ember radial glow behind hero emblem
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            CyberMint.copy(alpha = 0.14f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.16f),
                        radius = size.minDimension * 0.72f,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.16f),
                    radius = size.minDimension * 0.72f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            EmberCoral.copy(alpha = 0.08f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.85f, size.height * 0.42f),
                        radius = size.minDimension * 0.48f,
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.42f),
                    radius = size.minDimension * 0.48f,
                )
            },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
        ) {
            Spacer(modifier = Modifier.height(12.dp))

            // Brand Shield-Flame Emblem
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = ObsidianSurface,
                border = BorderStroke(1.dp, CyberMint.copy(alpha = 0.28f)),
                tonalElevation = 4.dp,
                modifier = Modifier.size(84.dp),
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_cinder_foreground_1798007384007),
                    contentDescription = "Cinder logo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Zero-Trace Status Pill
            Surface(
                shape = CircleShape,
                color = CyberMintDim,
                border = BorderStroke(1.dp, CyberMint.copy(alpha = 0.35f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(CyberMint, CircleShape),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.privacy_badge),
                        style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Cinder",
                style = MaterialTheme.typography.displaySmall.copy(
                    color = MaterialTheme.colorScheme.onBackground,
                ),
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(R.string.meta_search_tagline),
                style = MaterialTheme.typography.bodyMedium.copy(color = TextSecondary),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Centered Meta-Search Command Bar
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = SlateContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = CyberMint,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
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
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(CyberMint),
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
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (homeQuery.isNotBlank()) CyberMint else ObsidianSurface,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = homeQuery.isNotBlank()) {
                                focusManager.clearFocus()
                                onSubmitQuery(homeQuery)
                            }
                            .testTag("home_search_submit"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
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

            // Horizontal Direct Search Category Filter Chips (All, Videos, Images, PDF, Music)
            SearchCategoryFilterRow(
                selectedCategory = uiState.selectedCategory,
                onSelectCategory = onSelectCategory,
                tagPrefix = "home_category_chip",
            )

            Spacer(modifier = Modifier.height(16.dp))

            // 3-Column Live Telemetry Status Strip
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TelemetryCard(
                    icon = Icons.Outlined.Shield,
                    label = "SHIELD",
                    value = if (uiState.isAdBlockEnabled) "${uiState.blockedCount} blk" else "Paused",
                    accent = if (uiState.isAdBlockEnabled) CyberMint else AmberSignal,
                    onClick = onToggleAdBlock,
                    modifier = Modifier.weight(1f),
                )
                TelemetryCard(
                    icon = Icons.Outlined.Dns,
                    label = "ROUTE",
                    value = uiState.routeBadge,
                    accent = IceCyan,
                    onClick = onOpenNetworkDrawer,
                    modifier = Modifier.weight(1f),
                )
                TelemetryCard(
                    icon = Icons.Outlined.Fingerprint,
                    label = "AGENT",
                    value = uiState.userAgentLabel.substringBefore(' '),
                    accent = EmberCoral,
                    onClick = onRotateUserAgent,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Quick Unfiltered Destinations
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Public,
                    contentDescription = null,
                    tint = TextMuted,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "DIRECT JUMPS",
                    style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                QUICK_TARGETS.forEach { target ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSubmitQuery(target.url) },
                    ) {
                        Text(
                            text = target.label,
                            style = MaterialTheme.typography.titleSmall.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
            }

            if (uiState.burnCount > 0) {
                Spacer(modifier = Modifier.height(20.dp))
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
                        text = "${uiState.burnCount} session wipe${if (uiState.burnCount > 1) "s" else ""} this run • 0 bytes persisted",
                        style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryCard(
    icon: ImageVector,
    label: String,
    value: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(17.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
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
            val icon = when (category) {
                SearchCategory.ALL -> Icons.Outlined.Apps
                SearchCategory.VIDEOS -> Icons.Outlined.PlayCircle
                SearchCategory.IMAGES -> Icons.Outlined.Image
                SearchCategory.PDF -> Icons.Outlined.PictureAsPdf
                SearchCategory.MUSIC -> Icons.Outlined.MusicNote
            }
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
                    color = if (isSelected) CyberMintDim else ObsidianSurface,
                    border = BorderStroke(
                        width = if (isSelected) 1.3.dp else 1.dp,
                        color = if (isSelected) CyberMint else MaterialTheme.colorScheme.outlineVariant,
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
                            tint = if (isSelected) CyberMint else TextSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (isSelected) CyberMint else TextSecondary,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
