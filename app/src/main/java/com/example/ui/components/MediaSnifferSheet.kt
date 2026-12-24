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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.DetectedMediaItem
import com.example.MediaCategory
import com.example.R
import com.example.ui.theme.CyberMint
import com.example.ui.theme.CyberMintDim
import com.example.ui.theme.IceCyan
import com.example.ui.theme.IceCyanDim
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletTor
import com.example.ui.theme.VioletTorDim
import com.example.ui.theme.VoidBlack

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaSnifferSheet(
    items: List<DetectedMediaItem>,
    onDismiss: () -> Unit,
    onDownload: (DetectedMediaItem) -> Unit,
    onCopyUrl: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianSurface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.testTag("media_sniffer_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.detected_media),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = "${items.size} open resource${if (items.size == 1) "" else "s"} captured",
                        style = MaterialTheme.typography.labelMedium.copy(color = IceCyan),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CyberMintDim,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = CyberMint,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "NON-DRM",
                            style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = stringResource(R.string.drm_notice),
                style = MaterialTheme.typography.bodySmall.copy(color = TextMuted),
            )

            Spacer(modifier = Modifier.height(14.dp))

            if (items.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SlateContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 34.dp, horizontal = 20.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(52.dp)
                                .background(IceCyanDim, RoundedCornerShape(14.dp)),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = IceCyan,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.no_media_title),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.no_media_subtitle),
                            style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height((items.size * 116).coerceAtMost(420).dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        MediaItemCard(
                            item = item,
                            onDownload = { onDownload(item) },
                            onCopyUrl = { onCopyUrl(item.url) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaItemCard(
    item: DetectedMediaItem,
    onDownload: () -> Unit,
    onCopyUrl: () -> Unit,
) {
    val icon = when {
        item.isAudio -> Icons.Outlined.AudioFile
        item.category == MediaCategory.DOCUMENT && item.extension == "PDF" -> Icons.Outlined.PictureAsPdf
        item.category == MediaCategory.DOCUMENT -> Icons.Outlined.Description
        else -> Icons.Outlined.Movie
    }
    val badgeBg = when {
        item.isAudio -> VioletTorDim
        item.category == MediaCategory.DOCUMENT -> CyberMintDim
        else -> IceCyanDim
    }
    val badgeTint = when {
        item.isAudio -> VioletTor
        item.category == MediaCategory.DOCUMENT -> CyberMint
        else -> IceCyan
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = SlateContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .background(badgeBg, RoundedCornerShape(10.dp)),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = item.smartTypeBadge,
                        tint = badgeTint,
                        modifier = Modifier.size(21.dp),
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = badgeBg,
                        ) {
                            Text(
                                text = item.smartTypeBadge,
                                style = MaterialTheme.typography.labelSmall.copy(color = badgeTint),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = ObsidianSurface,
                        ) {
                            Text(
                                text = item.extension,
                                style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary),
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                            )
                        }
                        if (!item.resolution.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = ObsidianSurface,
                            ) {
                                Text(
                                    text = item.resolution,
                                    style = MaterialTheme.typography.labelSmall.copy(color = CyberMint),
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(
                            text = item.formattedSize,
                            style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary),
                        )
                    }
                }

                IconButton(onClick = onCopyUrl) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.copy_url),
                        tint = TextMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            if (item.hlsProgress != null && item.hlsProgress in 0f..0.999f) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { item.hlsProgress },
                    color = IceCyan,
                    trackColor = ObsidianSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                )
                if (!item.hlsStatus.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.hlsStatus,
                        style = MaterialTheme.typography.labelSmall.copy(color = IceCyan),
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = item.hlsStatus ?: item.fileName,
                        style = MaterialTheme.typography.labelSmall.copy(color = TextMuted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onDownload,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = badgeTint,
                            contentColor = VoidBlack,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (item.category == MediaCategory.HLS_PLAYLIST) {
                                stringResource(R.string.merge_hls)
                            } else {
                                stringResource(R.string.download)
                            },
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}
