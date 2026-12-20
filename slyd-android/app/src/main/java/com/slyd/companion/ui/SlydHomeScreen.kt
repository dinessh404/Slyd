package com.slyd.companion.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.slyd.companion.R
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope

private val TopDarkBg = Color(0xFF0D0D0F)
private val SheetWarmBg = Color(0xFFECECE7)
private val SheetDivider = Color(0xFFD4D4CE)
private val SheetInk = Color(0xFF18181B)
private val SheetMuted = Color(0xFF6B7280)
private val Emerald = Color(0xFF10B981)
private val Amber = Color(0xFFF59E0B)
private val HeroBlack = Color(0xFF111111)
private val HeroDisconnected = Color(0xFF2B2B30)

data class SlydDeviceUi(
    val id: String,
    val name: String,
    val isActive: Boolean
)

data class SlydRecentItemUi(
    val id: String,
    val label: String,
    val sizeText: String?,
    val isFile: Boolean,
    val isImage: Boolean,
    val isIncoming: Boolean
)

data class StagedItemUi(
    val id: String,
    val name: String,
    val sizeText: String,
    val isImage: Boolean
)

data class SlydHomeUiState(
    val localDeviceName: String,
    val isConnected: Boolean,
    val connectedPcName: String?,
    val statusLine: String,
    val devices: List<SlydDeviceUi>,
    val recentItems: List<SlydRecentItemUi>,
    val stagedFiles: List<StagedItemUi> = emptyList(),
    val isTransferring: Boolean,
    val transferPercent: Int,
    val transferProgressFraction: Float = transferPercent / 100f,
    val transferSpeedText: String,
    val transferDirection: String = "sent",
    val completedFlash: Boolean = false,
    val progressRingAnimationEnabled: Boolean = true,
    val transferTransportLabel: String = "Wi-Fi Direct"
)

@Composable
fun SlydHomeScreen(
    state: SlydHomeUiState,
    onOpenSettings: () -> Unit,
    onRequestDisconnect: () -> Unit,
    onOpenPairSheet: () -> Unit,
    onDeviceChipClick: (SlydDeviceUi) -> Unit,
    onPickFiles: () -> Unit,
    onPickGallery: () -> Unit,
    onPasteText: () -> Unit,
    onViewAllRecent: () -> Unit,
    onRecentItemClick: (SlydRecentItemUi) -> Unit,
    onRemoveStaged: (String) -> Unit = {},
    onHeroButtonClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(TopDarkBg)
    ) {
        // TOP DARK ZONE (~42%)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.42f)
                .background(TopDarkBg)
        ) {
            MicroDotGrid(modifier = Modifier.fillMaxSize())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 8.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.slyd_logo),
                        contentDescription = "SLYD",
                        colorFilter = ColorFilter.tint(Color.White),
                        contentScale = ContentScale.FillHeight,
                        modifier = Modifier.height(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = state.localDeviceName,
                        color = Color(0xFF9CA3AF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }

                // Radar + Host Status
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    RadarHostBadge(isConnected = state.isConnected)

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = if (state.isConnected) {
                            state.connectedPcName ?: "Connected PC"
                        } else {
                            "No PC connected"
                        },
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    color = if (state.isConnected) Emerald else Amber,
                                    shape = CircleShape
                                )
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text(
                            text = state.statusLine,
                            color = Color(0xFFA1A1AA),
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (state.isConnected) {
                        Surface(
                            onClick = onRequestDisconnect,
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF1A1A1E),
                            border = BorderStroke(1.dp, Color(0xFF2C2C32))
                        ) {
                            Text(
                                text = "Disconnect",
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    } else {
                        Surface(
                            onClick = onOpenPairSheet,
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF1A1A1E),
                            border = BorderStroke(1.dp, Color(0xFF2E2E35))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.QrCodeScanner,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.9f),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Scan QR / Pair",
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // Device Chips Strip
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.devices.isEmpty()) {
                        item {
                            Surface(
                                onClick = onOpenPairSheet,
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xFF161619),
                                border = BorderStroke(1.dp, Color(0xFF26262B))
                            ) {
                                Text(
                                    text = "+ pair pc",
                                    color = Color(0xFF9CA3AF),
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                )
                            }
                        }
                    } else {
                        items(state.devices, key = { it.id }) { dev ->
                            val isSelectedConnected = state.isConnected && dev.isActive
                            Surface(
                                onClick = { onDeviceChipClick(dev) },
                                shape = RoundedCornerShape(999.dp),
                                color = when {
                                    isSelectedConnected -> Color.White
                                    state.isConnected -> Color(0xFF19191D)
                                    else -> Color(0xFF151518)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        isSelectedConnected -> Color.White
                                        state.isConnected -> Color(0xFF2C2C32)
                                        else -> Color(0xFF232328)
                                    }
                                )
                            ) {
                                Text(
                                    text = dev.name.lowercase(),
                                    color = when {
                                        isSelectedConnected -> TopDarkBg
                                        state.isConnected -> Color(0xFFD1D5DB)
                                        else -> Color(0xFF71717A)
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelectedConnected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // BOTTOM SHEET (~58%)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.58f)
                .clip(RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
                .background(SheetWarmBg)
        ) {
            TechDoodlePattern(modifier = Modifier.fillMaxSize())

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Drag Handle
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.dp)
                        .background(Color(0xFFC8C8C2), RoundedCornerShape(999.dp))
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Drop / Action Area (no enclosing box border)
                Text(
                    text = if (state.isConnected) {
                        "Drop or pick to slide to PC"
                    } else {
                        "Connect your PC on local Wi-Fi to start sliding"
                    },
                    color = SheetInk.copy(alpha = if (state.isConnected) 0.85f else 0.60f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (state.isConnected) 1f else 0.45f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ActionPillButton(
                        icon = Icons.Outlined.FolderOpen,
                        label = "Files",
                        enabled = state.isConnected,
                        onClick = onPickFiles,
                        modifier = Modifier.weight(1f)
                    )
                    ActionPillButton(
                        icon = Icons.Outlined.Image,
                        label = "Gallery",
                        enabled = state.isConnected,
                        onClick = onPickGallery,
                        modifier = Modifier.weight(1f)
                    )
                    ActionPillButton(
                        icon = Icons.Outlined.ContentPaste,
                        label = "Paste Text",
                        enabled = state.isConnected,
                        onClick = onPasteText,
                        modifier = Modifier.weight(1.15f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(thickness = 1.dp, color = SheetDivider)
                Spacer(modifier = Modifier.height(10.dp))

                // RECENT Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RECENT",
                        color = SheetMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "View all",
                        color = SheetInk.copy(alpha = 0.85f),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onViewAllRecent)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 3 Ultra-Clean Single-Line Transfer Rows (always interactive)
                val visibleRecent = state.recentItems.take(3)
                if (visibleRecent.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No recent transfers yet",
                            color = SheetMuted,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        visibleRecent.forEachIndexed { idx, item ->
                            RecentTransferRow(
                                item = item,
                                onClick = { onRecentItemClick(item) }
                            )
                            if (idx < visibleRecent.lastIndex) {
                                HorizontalDivider(thickness = 0.8.dp, color = SheetDivider)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                }

                // Staged Files Queue (horizontal chips right above Hero button)
                if (state.stagedFiles.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.stagedFiles, key = { it.id }) { staged ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White.copy(alpha = 0.92f),
                                border = BorderStroke(1.dp, SheetDivider)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (staged.isImage) Icons.Outlined.Image else Icons.Outlined.Description,
                                        contentDescription = null,
                                        tint = SheetInk.copy(alpha = 0.8f),
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column(modifier = Modifier.width(88.dp)) {
                                        Text(
                                            text = staged.name,
                                            color = SheetInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = staged.sizeText,
                                            color = SheetMuted,
                                            fontSize = 9.5.sp,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                            maxLines = 1
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .clickable { onRemoveStaged(staged.id) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "Remove",
                                            tint = SheetMuted,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Hero Circular Action Button + Telemetry Caption
                HeroCircularAction(
                    isConnected = state.isConnected,
                    isTransferring = state.isTransferring,
                    stagedCount = state.stagedFiles.size,
                    progressFraction = state.transferProgressFraction,
                    percent = state.transferPercent,
                    speedText = state.transferSpeedText,
                    direction = state.transferDirection,
                    completedFlash = state.completedFlash,
                    ringAnimationEnabled = state.progressRingAnimationEnabled,
                    transportLabel = state.transferTransportLabel,
                    onClick = onHeroButtonClick
                )

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun RadarHostBadge(isConnected: Boolean) {
    val transition = rememberInfiniteTransition(label = "radar")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    Box(
        modifier = Modifier.size(62.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width * 0.5f, size.height * 0.5f)
            if (isConnected) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.08f),
                    radius = size.minDimension * 0.48f,
                    center = c,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = Emerald.copy(alpha = 0.28f),
                    radius = size.minDimension * 0.36f,
                    center = c,
                    style = Stroke(width = 1.2.dp.toPx())
                )
            } else {
                val pulseRadius = size.minDimension * (0.34f + 0.16f * pulse)
                val pulseAlpha = (1f - pulse) * 0.45f
                drawCircle(
                    color = Amber.copy(alpha = pulseAlpha),
                    radius = pulseRadius,
                    center = c,
                    style = Stroke(width = 1.2.dp.toPx())
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.09f),
                    radius = size.minDimension * 0.48f,
                    center = c,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawCircle(
                    color = Amber.copy(alpha = 0.25f),
                    radius = size.minDimension * 0.34f,
                    center = c,
                    style = Stroke(width = 1.dp.toPx())
                )
            }
        }

        if (isConnected) {
            Icon(
                imageVector = Icons.Outlined.LaptopMac,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        } else {
            // Muted dashed laptop icon
            Canvas(modifier = Modifier.size(22.dp)) {
                val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)
                val stroke = Stroke(width = 1.5.dp.toPx(), pathEffect = dash)
                drawRoundRect(
                    color = Color(0xFF8E939C),
                    topLeft = Offset(2.dp.toPx(), 3.dp.toPx()),
                    size = Size(size.width - 4.dp.toPx(), size.height - 9.dp.toPx()),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
                drawLine(
                    color = Color(0xFF8E939C),
                    start = Offset(0.5.dp.toPx(), size.height - 3.dp.toPx()),
                    end = Offset(size.width - 0.5.dp.toPx(), size.height - 3.dp.toPx()),
                    strokeWidth = 1.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

@Composable
private fun ActionPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(999.dp),
        color = Color.White.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, Color(0xFFD9D9D3))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SheetInk,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                color = SheetInk,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun RecentTransferRow(
    item: SlydRecentItemUi,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = when {
                item.isImage -> Icons.Outlined.Image
                item.isFile -> Icons.Outlined.Description
                else -> Icons.Outlined.Description
            },
            contentDescription = null,
            tint = SheetInk.copy(alpha = 0.72f),
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))

        val display = if (!item.sizeText.isNullOrBlank()) {
            "${item.label} · ${item.sizeText}"
        } else {
            item.label
        }

        Text(
            text = display,
            color = SheetInk,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier.weight(1f)
        )

        Spacer(modifier = Modifier.width(10.dp))

        if (item.isIncoming) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = SheetMuted,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Received",
                    color = SheetInk.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = Emerald,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Sent",
                    color = SheetInk.copy(alpha = 0.85f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HeroCircularAction(
    isConnected: Boolean,
    isTransferring: Boolean,
    stagedCount: Int,
    progressFraction: Float,
    percent: Int,
    speedText: String,
    direction: String,
    completedFlash: Boolean,
    ringAnimationEnabled: Boolean,
    transportLabel: String,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val rippleAnim = remember { Animatable(0f) }
    val animatedPercent by animateFloatAsState(
        targetValue = when {
            isTransferring -> progressFraction.coerceIn(0f, 1f)
            completedFlash -> 1f
            else -> 0f
        },
        animationSpec = tween(durationMillis = if (ringAnimationEnabled) 120 else 0),
        label = "progressArc"
    )
    val checkScale by animateFloatAsState(
        targetValue = if (completedFlash) 1.0f else 0.88f,
        animationSpec = tween(durationMillis = 180),
        label = "checkScale"
    )
    val buttonScale by animateFloatAsState(
        targetValue = if (completedFlash) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 140),
        label = "buttonScale"
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.size(96.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val outerR = size.minDimension * 0.47f
                val innerR = size.minDimension * 0.40f

                if (isConnected) {
                    if (rippleAnim.value > 0f && rippleAnim.value < 1f) {
                        drawCircle(
                            color = Emerald.copy(alpha = (1f - rippleAnim.value) * 0.45f),
                            radius = innerR + (outerR * 1.18f - innerR) * rippleAnim.value,
                            center = c,
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                    drawCircle(
                        color = Emerald.copy(alpha = 0.16f),
                        radius = outerR,
                        center = c,
                        style = Stroke(width = 1.dp.toPx())
                    )
                    drawCircle(
                        color = Emerald.copy(alpha = 0.25f),
                        radius = innerR,
                        center = c,
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                    val sweep = when {
                        isTransferring || completedFlash -> (animatedPercent * 360f).coerceAtLeast(18f)
                        ringAnimationEnabled -> 110f
                        else -> 0f
                    }
                    if (sweep > 0f) {
                        val topLeft = Offset(c.x - innerR, c.y - innerR)
                        val arcSize = Size(innerR * 2f, innerR * 2f)
                        drawArc(
                            color = Emerald,
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = 2.8.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                } else {
                    drawCircle(
                        color = Amber.copy(alpha = 0.18f),
                        radius = outerR,
                        center = c,
                        style = Stroke(width = 1.dp.toPx())
                    )
                    drawCircle(
                        color = Amber.copy(alpha = 0.30f),
                        radius = innerR,
                        center = c,
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }
            }

            Box(contentAlignment = Alignment.Center) {
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (isConnected && !isTransferring && stagedCount == 0) {
                            scope.launch {
                                rippleAnim.snapTo(0f)
                                rippleAnim.animateTo(1f, animationSpec = tween(420))
                                rippleAnim.snapTo(0f)
                            }
                        }
                        onClick()
                    },
                    modifier = Modifier
                        .size(68.dp)
                        .graphicsLayer {
                            scaleX = buttonScale
                            scaleY = buttonScale
                        },
                    shape = CircleShape,
                    color = when {
                        !isConnected -> HeroDisconnected
                        stagedCount > 0 && !isTransferring -> HeroBlack
                        else -> HeroBlack
                    },
                    shadowElevation = if (isConnected) 6.dp else 2.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when {
                                completedFlash -> Icons.Outlined.Check
                                isConnected && !isTransferring && stagedCount > 0 -> Icons.Rounded.ArrowUpward
                                isConnected -> Icons.Rounded.SwapVert
                                else -> Icons.Outlined.Sensors
                            },
                            contentDescription = when {
                                completedFlash -> "Done"
                                isTransferring -> "Cancel transfer"
                                stagedCount > 0 -> "Send staged files"
                                isConnected -> "Pulse"
                                else -> "Scan"
                            },
                            tint = when {
                                completedFlash -> Emerald
                                isConnected && !isTransferring && stagedCount > 0 -> Emerald
                                else -> Color.White
                            },
                            modifier = Modifier
                                .size(if (completedFlash) 30.dp else 28.dp)
                                .graphicsLayer {
                                    if (completedFlash) {
                                        scaleX = checkScale
                                        scaleY = checkScale
                                    }
                                }
                        )
                    }
                }

                if (stagedCount > 0 && !isTransferring && !completedFlash) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 4.dp, end = 4.dp)
                            .size(22.dp)
                            .background(Emerald, CircleShape)
                            .border(1.5.dp, SheetWarmBg, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (stagedCount > 99) "99" else stagedCount.toString(),
                            color = TopDarkBg,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        val caption = when {
            !isConnected && stagedCount > 0 -> "$stagedCount staged · Connect PC to send"
            !isConnected -> "Waiting for host · Wi-Fi ready"
            completedFlash -> "100% $direction · $transportLabel"
            isTransferring -> "$speedText · $percent% $direction · $transportLabel"
            stagedCount > 0 -> "Tap to send $stagedCount ${if (stagedCount == 1) "item" else "items"}"
            else -> "$transportLabel · Ready to slide"
        }

        Text(
            text = caption,
            color = SheetInk.copy(alpha = 0.78f),
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Subtle WhatsApp-style repeating tech doodle line-art background at ~7% dark gray opacity.
 */
@Composable
private fun TechDoodlePattern(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val ink = Color(0xFF1F2937).copy(alpha = 0.065f)
        val stroke = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
        val cell = 84.dp.toPx()
        val cols = (size.width / cell).toInt() + 2
        val rows = (size.height / cell).toInt() + 2

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val ox = c * cell + if (r % 2 == 1) cell * 0.45f else 0f
                val oy = r * cell
                when ((r * 3 + c) % 6) {
                    0 -> drawMiniLaptop(ox + 16f, oy + 16f, ink, stroke)
                    1 -> drawMiniPhone(ox + 22f, oy + 14f, ink, stroke)
                    2 -> drawMiniPaperPlane(ox + 16f, oy + 18f, ink, stroke)
                    3 -> drawMiniFolder(ox + 16f, oy + 18f, ink, stroke)
                    4 -> drawMiniWifi(ox + 20f, oy + 22f, ink, stroke)
                    else -> drawMiniCloud(ox + 14f, oy + 20f, ink, stroke)
                }
            }
        }
    }
}

private fun DrawScope.drawMiniLaptop(x: Float, y: Float, color: Color, stroke: Stroke) {
    val w = 24.dp.toPx()
    val h = 15.dp.toPx()
    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(3f, 3f), style = stroke)
    drawLine(color, Offset(x - 4.dp.toPx(), y + h + 3.dp.toPx()), Offset(x + w + 4.dp.toPx(), y + h + 3.dp.toPx()), strokeWidth = stroke.width, cap = StrokeCap.Round)
}

private fun DrawScope.drawMiniPhone(x: Float, y: Float, color: Color, stroke: Stroke) {
    val w = 13.dp.toPx()
    val h = 22.dp.toPx()
    drawRoundRect(color, Offset(x, y), Size(w, h), CornerRadius(4f, 4f), style = stroke)
    drawCircle(color, radius = 1.2.dp.toPx(), center = Offset(x + w * 0.5f, y + h - 3.dp.toPx()))
}

private fun DrawScope.drawMiniPaperPlane(x: Float, y: Float, color: Color, stroke: Stroke) {
    val s = 20.dp.toPx()
    val p = Path().apply {
        moveTo(x, y + s * 0.45f)
        lineTo(x + s, y)
        lineTo(x + s * 0.65f, y + s)
        lineTo(x + s * 0.45f, y + s * 0.58f)
        close()
    }
    drawPath(p, color, style = stroke)
}

private fun DrawScope.drawMiniFolder(x: Float, y: Float, color: Color, stroke: Stroke) {
    val w = 22.dp.toPx()
    val h = 16.dp.toPx()
    val p = Path().apply {
        moveTo(x, y + 3.dp.toPx())
        lineTo(x + 8.dp.toPx(), y + 3.dp.toPx())
        lineTo(x + 10.dp.toPx(), y)
        lineTo(x + w, y)
        lineTo(x + w, y + h)
        lineTo(x, y + h)
        close()
    }
    drawPath(p, color, style = stroke)
}

private fun DrawScope.drawMiniWifi(x: Float, y: Float, color: Color, stroke: Stroke) {
    val r1 = 10.dp.toPx()
    val r2 = 16.dp.toPx()
    drawArc(color, -135f, 90f, false, Offset(x - r1, y - r1), Size(r1 * 2, r1 * 2), style = stroke)
    drawArc(color, -135f, 90f, false, Offset(x - r2, y - r2), Size(r2 * 2, r2 * 2), style = stroke)
    drawCircle(color, radius = 1.6.dp.toPx(), center = Offset(x, y + 2.dp.toPx()))
}

private fun DrawScope.drawMiniCloud(x: Float, y: Float, color: Color, stroke: Stroke) {
    drawRoundRect(color, Offset(x, y + 5.dp.toPx()), Size(22.dp.toPx(), 11.dp.toPx()), CornerRadius(12f, 12f), style = stroke)
    drawCircle(color, radius = 5.dp.toPx(), center = Offset(x + 9.dp.toPx(), y + 5.dp.toPx()), style = stroke)
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SlydHomeConnectedPreview() {
    SlydHomeScreen(
        state = SlydHomeUiState(
            localDeviceName = "Realme C21Y",
            isConnected = true,
            connectedPcName = "DESKTOP-HOME",
            statusLine = "Strong · Ready both ways",
            devices = listOf(
                SlydDeviceUi("1", "desktop-home", true),
                SlydDeviceUi("2", "laptop-work", false),
                SlydDeviceUi("3", "home-pc", false),
                SlydDeviceUi("4", "lab-pc", false)
            ),
            recentItems = listOf(
                SlydRecentItemUi("1", "IMG_2048.jpg", "4.2 MB", isFile = true, isImage = true, isIncoming = false),
                SlydRecentItemUi("2", "github.com/slyd-app...", null, isFile = false, isImage = false, isIncoming = true),
                SlydRecentItemUi("3", "ReleaseNotes_v2.pdf", "1.8 MB", isFile = true, isImage = false, isIncoming = false)
            ),
            isTransferring = true,
            transferPercent = 65,
            transferSpeedText = "14.2 MB/s"
        ),
        onOpenSettings = {},
        onRequestDisconnect = {},
        onOpenPairSheet = {},
        onDeviceChipClick = {},
        onPickFiles = {},
        onPickGallery = {},
        onPasteText = {},
        onViewAllRecent = {},
        onRecentItemClick = {},
        onHeroButtonClick = {}
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SlydHomeDisconnectedPreview() {
    SlydHomeScreen(
        state = SlydHomeUiState(
            localDeviceName = "Realme C21Y",
            isConnected = false,
            connectedPcName = null,
            statusLine = "Searching on local Wi-Fi…",
            devices = listOf(
                SlydDeviceUi("1", "desktop-home", true),
                SlydDeviceUi("2", "laptop-work", false),
                SlydDeviceUi("3", "home-pc", false)
            ),
            recentItems = listOf(
                SlydRecentItemUi("1", "IMG_2048.jpg", "4.2 MB", isFile = true, isImage = true, isIncoming = false),
                SlydRecentItemUi("2", "github.com/slyd-app...", null, isFile = false, isImage = false, isIncoming = true),
                SlydRecentItemUi("3", "ReleaseNotes_v2.pdf", "1.8 MB", isFile = true, isImage = false, isIncoming = false)
            ),
            isTransferring = false,
            transferPercent = 0,
            transferSpeedText = ""
        ),
        onOpenSettings = {},
        onRequestDisconnect = {},
        onOpenPairSheet = {},
        onDeviceChipClick = {},
        onPickFiles = {},
        onPickGallery = {},
        onPasteText = {},
        onViewAllRecent = {},
        onRecentItemClick = {},
        onHeroButtonClick = {}
    )
}
