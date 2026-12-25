package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CodeOff
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.CodeOff
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.CyberMint
import com.example.ui.theme.CyberMintDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.IceCyanDim
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim

@Composable
fun BrowserBottomBar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    isHomeVisible: Boolean,
    isLoading: Boolean,
    isAdBlockEnabled: Boolean,
    isSafeModeEnabled: Boolean,
    isScriptGuardEnabled: Boolean,
    isTorModeActive: Boolean,
    blockedCount: Long,
    blockedScriptsCount: Long,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onHome: () -> Unit,
    onToggleSafeMode: () -> Unit,
    onToggleScriptGuard: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val shieldBg by animateColorAsState(
        targetValue = if (isAdBlockEnabled) CyberMintDim else SlateContainer,
        label = "shieldBg",
    )
    val shieldTint by animateColorAsState(
        targetValue = if (isAdBlockEnabled) CyberMint else TextMuted,
        label = "shieldTint",
    )
    val safeBg by animateColorAsState(
        targetValue = if (isSafeModeEnabled) IceCyanDim else SlateContainer,
        label = "safeBg",
    )
    val safeTint by animateColorAsState(
        targetValue = if (isSafeModeEnabled) IceCyan else TextMuted,
        label = "safeTint",
    )
    val scriptGuardActive = isScriptGuardEnabled || isTorModeActive
    val scriptBg by animateColorAsState(
        targetValue = if (scriptGuardActive) VioletTorDim else SlateContainer,
        label = "scriptBg",
    )
    val scriptTint by animateColorAsState(
        targetValue = if (scriptGuardActive) VioletTor else TextMuted,
        label = "scriptTint",
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )

            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 2.dp),
            ) {
                IconButton(
                    onClick = onBack,
                    enabled = canGoBack || !isHomeVisible,
                    modifier = Modifier.testTag("nav_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.nav_back),
                        tint = if (canGoBack || !isHomeVisible) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            TextMuted.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = onForward,
                    enabled = canGoForward && !isHomeVisible,
                    modifier = Modifier.testTag("nav_forward_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = stringResource(R.string.nav_forward),
                        tint = if (canGoForward && !isHomeVisible) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            TextMuted.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = if (isHomeVisible) onHome else onReloadOrStop,
                    modifier = Modifier.testTag("nav_reload_button"),
                ) {
                    Icon(
                        imageVector = when {
                            isHomeVisible -> Icons.Outlined.Home
                            isLoading -> Icons.Outlined.Close
                            else -> Icons.Outlined.Refresh
                        },
                        contentDescription = stringResource(
                            when {
                                isHomeVisible -> R.string.nav_home
                                isLoading -> R.string.nav_stop
                                else -> R.string.nav_reload
                            },
                        ),
                        tint = if (isHomeVisible) CyberMint else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }

                // Safe / Reader Mode Toggle
                IconButton(
                    onClick = onToggleSafeMode,
                    modifier = Modifier.testTag("safe_mode_toggle_button"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .background(safeBg, RoundedCornerShape(9.dp)),
                    ) {
                        Icon(
                            imageVector = if (isSafeModeEnabled) Icons.Rounded.MenuBook else Icons.Outlined.MenuBook,
                            contentDescription = stringResource(R.string.safe_mode_toggle),
                            tint = safeTint,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }

                // Anti-Script / Anti-Exploit Shield ("Safest Mode") Toggle
                IconButton(
                    onClick = onToggleScriptGuard,
                    modifier = Modifier.testTag("script_guard_toggle_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .background(scriptBg, RoundedCornerShape(9.dp)),
                        ) {
                            Icon(
                                imageVector = if (scriptGuardActive) Icons.Rounded.CodeOff else Icons.Outlined.CodeOff,
                                contentDescription = stringResource(R.string.script_guard_toggle),
                                tint = scriptTint,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        if (scriptGuardActive && blockedScriptsCount > 0L) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 6.dp, y = (-4).dp)
                                    .height(15.dp)
                                    .clip(CircleShape)
                                    .background(VioletTor)
                                    .padding(horizontal = 3.dp),
                            ) {
                                Text(
                                    text = if (blockedScriptsCount > 99) "99+" else blockedScriptsCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MaterialTheme.colorScheme.background,
                                        fontSize = 8.sp,
                                    ),
                                )
                            }
                        }
                    }
                }

                // AdBlock Shield Toggle
                IconButton(
                    onClick = onToggleAdBlock,
                    modifier = Modifier.testTag("adblock_toggle_button"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(32.dp)
                                .background(shieldBg, RoundedCornerShape(9.dp)),
                        ) {
                            Icon(
                                imageVector = if (isAdBlockEnabled) Icons.Rounded.Shield else Icons.Outlined.Shield,
                                contentDescription = stringResource(R.string.adblock_toggle),
                                tint = shieldTint,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        if (isAdBlockEnabled && blockedCount > 0L) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 6.dp, y = (-4).dp)
                                    .height(15.dp)
                                    .clip(CircleShape)
                                    .background(CyberMint)
                                    .padding(horizontal = 3.dp),
                            ) {
                                Text(
                                    text = if (blockedCount > 99) "99+" else blockedCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MaterialTheme.colorScheme.background,
                                        fontSize = 8.sp,
                                    ),
                                )
                            }
                        }
                    }
                }

                // Chrome-Style History Button
                IconButton(
                    onClick = onOpenHistory,
                    modifier = Modifier.testTag("nav_history_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = stringResource(R.string.nav_history),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("nav_settings_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.nav_settings),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
