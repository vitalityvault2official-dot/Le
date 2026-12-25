package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CodeOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NoEncryption
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.RouteStatus
import com.example.SearchCategory
import com.example.TabManager
import com.example.ui.theme.CyberMint
import com.example.ui.theme.CyberMintDim
import com.example.ui.theme.EmberCoral
import com.example.ui.theme.EmberCoralDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.IceCyanDim
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim

private val DirectDohOrange = Color(0xFFFB923C)

@Composable
fun BrowserTopBar(
    addressText: String,
    isHomeVisible: Boolean,
    isSearchResultsPage: Boolean,
    selectedCategory: SearchCategory,
    isSecureHttps: Boolean,
    isLoading: Boolean,
    loadProgress: Float,
    routeStatus: RouteStatus,
    isDohActive: Boolean,
    isSafeModeEnabled: Boolean,
    isTorModeActive: Boolean,
    isTorOrbotConnected: Boolean,
    isScriptGuardEnabled: Boolean,
    isCurrentSiteWhitelisted: Boolean,
    currentWebHost: String,
    blockedScriptsCount: Long,
    tabCount: Int,
    mediaCount: Int,
    onAddressChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onSelectCategory: (SearchCategory) -> Unit,
    onToggleWhitelistSite: () -> Unit,
    onNetworkDotClick: () -> Unit,
    onTabBadgeClick: () -> Unit,
    onMediaBadgeClick: () -> Unit,
    onBurnClick: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }

    val isTunnelRouted = routeStatus != RouteStatus.DIRECT
    val statusDotColor by animateColorAsState(
        targetValue = when {
            isTorModeActive -> VioletTor
            isTunnelRouted -> CyberMint
            isDohActive -> DirectDohOrange
            else -> TextMuted
        },
        label = "statusDotColor",
    )
    val statusLabel = when {
        isTorModeActive -> "TOR"
        routeStatus == RouteStatus.PROXY_AND_VPN -> "VPN"
        routeStatus == RouteStatus.VPN -> "VPN"
        routeStatus == RouteStatus.PROXY -> "PRX"
        isDohActive -> "DoH"
        else -> "SYS"
    }

    val pulseTransition = rememberInfiniteTransition(label = "routePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )

    val borderColor by animateColorAsState(
        targetValue = when {
            isFocused -> MaterialTheme.colorScheme.primary
            isTorModeActive -> VioletTor.copy(alpha = 0.65f)
            isScriptGuardEnabled -> VioletTor.copy(alpha = 0.45f)
            isSafeModeEnabled -> CyberMint.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        label = "urlBorderColor",
    )

    val tabBadgeText = TabManager.formatTabBadge(tabCount)

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            ) {
                // Real-time Connection Badge (Green = Proxy/VPN Active, Orange = Direct DoH)
                val statusDescription = when {
                    isTunnelRouted -> "Proxy or VPN tunnel active"
                    isDohActive -> "Direct DNS over HTTPS active"
                    else -> "Direct system DNS"
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onNetworkDotClick)
                        .semantics { contentDescription = statusDescription }
                        .padding(horizontal = 2.dp)
                        .testTag("network_status_dot"),
                ) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = statusDotColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, statusDotColor.copy(alpha = 0.42f)),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .alpha(if (isTunnelRouted || isDohActive) pulseAlpha else 0.7f)
                                    .background(statusDotColor, CircleShape),
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = statusDotColor,
                                    fontSize = 8.sp,
                                ),
                            )
                        }
                    }
                }

                // URL / Meta-Search Input Pill
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateContainer,
                    border = BorderStroke(1.dp, borderColor),
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 9.dp),
                    ) {
                        Icon(
                            imageVector = when {
                                isHomeVisible || isFocused -> Icons.Rounded.Search
                                isSecureHttps -> Icons.Outlined.Lock
                                else -> Icons.Outlined.NoEncryption
                            },
                            contentDescription = null,
                            tint = when {
                                isHomeVisible || isFocused -> TextMuted
                                isSecureHttps -> CyberMint
                                else -> EmberCoral
                            },
                            modifier = Modifier.size(15.dp),
                        )

                        Spacer(modifier = Modifier.width(6.dp))

                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier.weight(1f),
                        ) {
                            if (addressText.isEmpty()) {
                                Text(
                                    text = selectedCategory.hintText,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = TextMuted,
                                        fontSize = 12.sp,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            BasicTextField(
                                value = addressText,
                                onValueChange = onAddressChange,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.labelLarge.copy(
                                    color = TextPrimary,
                                    fontSize = 12.sp,
                                ),
                                cursorBrush = SolidColor(CyberMint),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go,
                                    autoCorrectEnabled = false,
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        focusManager.clearFocus()
                                        onSubmit(addressText)
                                    },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { isFocused = it.isFocused }
                                    .testTag("url_search_input"),
                            )
                        }

                        if (selectedCategory != SearchCategory.ALL && !isFocused) {
                            Spacer(modifier = Modifier.width(4.dp))
                            val isTorBadge = selectedCategory == SearchCategory.TOR
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = if (isTorBadge) VioletTorDim else CyberMintDim,
                                border = BorderStroke(
                                    0.8.dp,
                                    (if (isTorBadge) VioletTor else CyberMint).copy(alpha = 0.45f),
                                ),
                            ) {
                                Text(
                                    text = selectedCategory.badgeText ?: selectedCategory.label.uppercase(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = if (isTorBadge) VioletTor else CyberMint,
                                        fontSize = 7.sp,
                                    ),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }

                        if (isSafeModeEnabled && !isFocused) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = CyberMintDim,
                            ) {
                                Text(
                                    text = "SAFE",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = CyberMint,
                                        fontSize = 7.sp,
                                    ),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }

                        if (addressText.isNotEmpty() && isFocused) {
                            IconButton(
                                onClick = { onAddressChange("") },
                                modifier = Modifier.testTag("clear_url_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Clear address",
                                    tint = TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                // Chrome-Style Tab Counter Badge Button (exact 1..99, then "99+")
                IconButton(
                    onClick = onTabBadgeClick,
                    modifier = Modifier.testTag("tab_counter_button"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(26.dp)
                            .border(
                                width = 1.6.dp,
                                color = if (tabCount > 99) CyberMint else MaterialTheme.colorScheme.onSurfaceVariant,
                                shape = RoundedCornerShape(7.dp),
                            ),
                    ) {
                        Text(
                            text = tabBadgeText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = if (tabCount > 99) CyberMint else TextPrimary,
                                fontSize = if (tabBadgeText.length >= 3) 8.sp else 10.sp,
                            ),
                        )
                    }
                }

                // Detected Media Downloads Badge Button
                IconButton(
                    onClick = onMediaBadgeClick,
                    modifier = Modifier.testTag("media_badge_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .background(
                                    if (mediaCount > 0) IceCyanDim else SlateContainer,
                                    RoundedCornerShape(9.dp),
                                ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = stringResource(R.string.detected_media),
                                tint = if (mediaCount > 0) IceCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (mediaCount > 0) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 5.dp, y = (-4).dp)
                                    .height(16.dp)
                                    .clip(CircleShape)
                                    .background(IceCyan)
                                    .padding(horizontal = 4.dp),
                            ) {
                                Text(
                                    text = if (mediaCount > 99) "99+" else mediaCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MaterialTheme.colorScheme.background,
                                        fontSize = 8.sp,
                                    ),
                                )
                            }
                        }
                    }
                }

                // Burn / Wipe Session (Fire) Button
                IconButton(
                    onClick = {
                        focusManager.clearFocus()
                        onBurnClick()
                    },
                    modifier = Modifier.testTag("burn_session_button"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .background(EmberCoralDim, RoundedCornerShape(9.dp)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalFireDepartment,
                            contentDescription = stringResource(R.string.burn_session),
                            tint = EmberCoral,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }

            // Distinct Purple/Violet "TOR SHIELD ACTIVE" / Safest Mode status strip
            AnimatedVisibility(
                visible = isTorModeActive || isScriptGuardEnabled,
                enter = expandVertically(tween(150)),
                exit = shrinkVertically(tween(140)),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = VioletTorDim,
                    border = BorderStroke(1.dp, VioletTor.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 6.dp)
                        .testTag("tor_shield_top_badge"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (isTorModeActive) Icons.Outlined.Security else Icons.Outlined.CodeOff,
                                contentDescription = null,
                                tint = VioletTor,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isTorModeActive) {
                                    stringResource(R.string.tor_shield_active)
                                } else {
                                    "SAFEST MODE"
                                },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = VioletTor,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                ),
                                maxLines = 1,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val subInfo = when {
                                isTorModeActive && isTorOrbotConnected -> "• Orbot 127.0.0.1:9050"
                                isTorModeActive -> "• DoH + Zero-JS"
                                blockedScriptsCount > 0L -> "• $blockedScriptsCount scripts blocked"
                                else -> "• Zero-JS Active"
                            }
                            Text(
                                text = subInfo,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = TextPrimary.copy(alpha = 0.85f),
                                    fontSize = 9.sp,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (!isHomeVisible && !isSearchResultsPage && currentWebHost.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable(onClick = onToggleWhitelistSite)
                                    .testTag("whitelist_site_button"),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (isCurrentSiteWhitelisted) CyberMintDim else SlateContainer,
                                    border = BorderStroke(
                                        width = 0.8.dp,
                                        color = if (isCurrentSiteWhitelisted) CyberMint else VioletTor.copy(alpha = 0.55f),
                                    ),
                                ) {
                                    Text(
                                        text = if (isCurrentSiteWhitelisted) {
                                            stringResource(R.string.site_whitelisted)
                                        } else {
                                            stringResource(R.string.whitelist_site)
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = if (isCurrentSiteWhitelisted) CyberMint else VioletTor,
                                            fontSize = 9.sp,
                                        ),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = (isFocused && !isHomeVisible) || isSearchResultsPage,
                enter = expandVertically(tween(150)),
                exit = shrinkVertically(tween(140)),
            ) {
                SearchCategoryFilterRow(
                    selectedCategory = selectedCategory,
                    onSelectCategory = onSelectCategory,
                    tagPrefix = "topbar_category_chip",
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 4.dp),
                )
            }

            if (isLoading) {
                val barColor = if (isTorModeActive) VioletTor else CyberMint
                if (loadProgress in 0.01f..0.22f) {
                    LinearProgressIndicator(
                        color = barColor,
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { loadProgress.coerceIn(0.05f, 1f) },
                        color = CyberMint,
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
    }
}
