package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BrowserUiState
import com.example.DohProvider
import com.example.ProxyProtocol
import com.example.R
import com.example.RouteStatus
import com.example.ui.theme.AmberSignal
import com.example.ui.theme.CyberMint
import com.example.ui.theme.CyberMintDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim
import com.example.ui.theme.VoidBlack

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkPrivacyDrawer(
    uiState: BrowserUiState,
    onDismiss: () -> Unit,
    onSelectDoh: (DohProvider) -> Unit,
    onApplyProxy: (ProxyProtocol, String, String) -> Unit,
    onDisableProxy: () -> Unit,
    onLaunchWireGuard: () -> Unit,
    onLaunchOrbot: () -> Unit,
    onToggleAdBlock: () -> Unit,
    onToggleScriptGuard: () -> Unit,
    onToggleJavaScript: () -> Unit,
    onRotateUserAgent: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedProtocol by remember(uiState.proxySettings.protocol) {
        mutableStateOf(uiState.proxySettings.protocol)
    }
    var proxyHost by remember(uiState.proxySettings.host) {
        mutableStateOf(uiState.proxySettings.host)
    }
    var proxyPort by remember(uiState.proxySettings.port) {
        mutableStateOf(uiState.proxySettings.port.toString())
    }
    var showAboutDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianSurface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.testTag("network_privacy_drawer"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
        ) {
            // Header + Live Route Pill
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.network_privacy),
                    style = MaterialTheme.typography.headlineSmall,
                )
                val pillColor = when {
                    uiState.routeStatus != RouteStatus.DIRECT -> CyberMint
                    uiState.isDohActive -> androidx.compose.ui.graphics.Color(0xFFFB923C)
                    else -> TextMuted
                }
                Surface(
                    shape = CircleShape,
                    color = pillColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, pillColor.copy(alpha = 0.45f)),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(pillColor, CircleShape),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = uiState.routeBadge,
                            style = MaterialTheme.typography.labelSmall.copy(color = pillColor),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Section 1: DNS over HTTPS (DoH)
            SectionHeader(icon = Icons.Outlined.Dns, title = "DNS OVER HTTPS (DoH)")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DohProvider.entries.forEach { provider ->
                    val selected = uiState.dohProvider == provider
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectDoh(provider) },
                        label = {
                            Text(
                                text = provider.shortCode,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyberMintDim,
                            selectedLabelColor = CyberMint,
                            containerColor = SlateContainer,
                            labelColor = TextSecondary,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = MaterialTheme.colorScheme.outlineVariant,
                            selectedBorderColor = CyberMint.copy(alpha = 0.6f),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Section 2: Custom SOCKS5 / HTTP Proxy
            SectionHeader(icon = Icons.Outlined.Lan, title = "CUSTOM PROXY (SOCKS5 / HTTP)")
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProxyProtocol.entries.forEach { proto ->
                            val selected = selectedProtocol == proto
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    selectedProtocol = proto
                                    if (proto == ProxyProtocol.SOCKS5 && proxyPort == "8118") {
                                        proxyPort = "9050"
                                    } else if (proto == ProxyProtocol.HTTP && proxyPort == "9050") {
                                        proxyPort = "8118"
                                    }
                                },
                                label = {
                                    Text(
                                        text = proto.label,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = VioletTorDim,
                                    selectedLabelColor = VioletTor,
                                    containerColor = ObsidianSurface,
                                    labelColor = TextSecondary,
                                ),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = { proxyHost = it },
                            label = { Text("Host") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.labelLarge,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = VioletTor,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("proxy_host_input"),
                        )
                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { proxyPort = it.filter(Char::isDigit).take(5) },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = MaterialTheme.typography.labelLarge,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = VioletTor,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier
                                .width(104.dp)
                                .testTag("proxy_port_input"),
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (uiState.proxySettings.enabled) {
                            OutlinedButton(
                                onClick = onDisableProxy,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.disable_proxy))
                            }
                        }
                        Button(
                            onClick = { onApplyProxy(selectedProtocol, proxyHost, proxyPort) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = VioletTor,
                                contentColor = VoidBlack,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("apply_proxy_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.apply_proxy),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Section 3: VPN & Tor Companion Intent Triggers
            SectionHeader(icon = Icons.Outlined.VpnKey, title = "EXTERNAL VPN & TOR TUNNELS")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                CompanionLaunchCard(
                    title = "WireGuard",
                    subtitle = if (uiState.isWireGuardInstalled) "Installed" else "Not found",
                    accent = IceCyan,
                    onClick = onLaunchWireGuard,
                    modifier = Modifier.weight(1f),
                )
                CompanionLaunchCard(
                    title = "Orbot (Tor)",
                    subtitle = if (uiState.isOrbotInstalled) "Installed" else "Not found",
                    accent = VioletTor,
                    onClick = onLaunchOrbot,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Section 4: Session Hardening Controls
            SectionHeader(icon = Icons.Outlined.Security, title = "EPHEMERAL HARDENING")
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = SlateContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    ToggleRow(
                        title = stringResource(R.string.adblock_toggle),
                        subtitle = "${uiState.blockedCount} trackers blocked this session",
                        checked = uiState.isAdBlockEnabled,
                        onCheckedChange = { onToggleAdBlock() },
                    )
                    ToggleRow(
                        title = stringResource(R.string.script_guard_toggle),
                        subtitle = if (uiState.isTorModeActive) {
                            "Locked ON in Tor Shield (${uiState.blockedScriptsCount} scripts blocked)"
                        } else {
                            "Blocks JS, popups & exploit scripts (${uiState.blockedScriptsCount} blocked)"
                        },
                        checked = uiState.effectiveScriptGuard,
                        onCheckedChange = { onToggleScriptGuard() },
                    )
                    ToggleRow(
                        title = stringResource(R.string.javascript_toggle),
                        subtitle = if (uiState.effectiveScriptGuard && !uiState.isCurrentSiteWhitelisted) {
                            "Disabled automatically by Safest Mode"
                        } else {
                            "Disable for maximum fingerprint resistance"
                        },
                        checked = uiState.isJavaScriptEnabled && !(uiState.effectiveScriptGuard && !uiState.isCurrentSiteWhitelisted),
                        onCheckedChange = { onToggleJavaScript() },
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.dnt_header_label),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "Enforced on all WebView & OkHttp requests",
                                style = MaterialTheme.typography.bodySmall.copy(color = TextMuted),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = CyberMintDim,
                        ) {
                            Text(
                                text = "ON",
                                style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onRotateUserAgent,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rotate_ua_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fingerprint,
                            contentDescription = null,
                            tint = CyberMint,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Rotate UA • ${uiState.userAgentLabel}",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Section 5: About D Browser
            SectionHeader(icon = Icons.Outlined.Info, title = "ABOUT")
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                onClick = { showAboutDialog = true },
                shape = RoundedCornerShape(14.dp),
                color = SlateContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_browser_card"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${stringResource(R.string.app_name)} (${stringResource(R.string.app_name_bn)})",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Zero-trace ephemeral privacy browser",
                            style = MaterialTheme.typography.bodySmall.copy(color = TextMuted),
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = stringResource(R.string.about_browser_title),
                        tint = CyberMint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            containerColor = ObsidianSurface,
            title = {
                Text(
                    text = "${stringResource(R.string.app_name)} (${stringResource(R.string.app_name_bn)})",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.about_browser_body),
                    style = MaterialTheme.typography.bodyMedium.copy(color = TextSecondary),
                )
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text(
                        text = stringResource(R.string.close),
                        color = CyberMint,
                    )
                }
            },
        )
    }
}

@Composable
private fun SectionHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = TextMuted,
            modifier = Modifier.size(15.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
        )
    }
}

@Composable
private fun CompanionLaunchCard(
    title: String,
    subtitle: String,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = SlateContainer,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(color = accent),
                )
            }
            Icon(
                imageVector = Icons.Outlined.OpenInNew,
                contentDescription = "Launch $title",
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(color = TextMuted),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = VoidBlack,
                checkedTrackColor = CyberMint,
                uncheckedThumbColor = TextSecondary,
                uncheckedTrackColor = ObsidianSurface,
            ),
        )
    }
}
