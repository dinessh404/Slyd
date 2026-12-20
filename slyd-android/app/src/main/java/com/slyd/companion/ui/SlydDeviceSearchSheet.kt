package com.slyd.companion.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SheetDarkBg = Color(0xFF141416)
private val SheetHairline = Color(0xFF27272A)
private val SheetScrimColor = Color(0xFF0D0D0F).copy(alpha = 0.72f)
private val EmeraldDot = Color(0xFF10B981)
private val AmberDot = Color(0xFFF59E0B)
private val MutedTextGray = Color(0xFF8E939C)

data class DiscoveredDeviceRowUi(
    val id: String,
    val name: String,
    val ip: String?,
    val port: Int,
    val isOnline: Boolean,
    val isPrimary: Boolean,
    val isPaired: Boolean,
    val signalLabel: String // "Strong" | "Good" | "Offline"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlydDeviceSearchSheet(
    devices: List<DiscoveredDeviceRowUi>,
    isScanning: Boolean,
    onDismiss: () -> Unit,
    onRescan: () -> Unit,
    onConnectClick: (DiscoveredDeviceRowUi) -> Unit,
    onScanQrClick: () -> Unit,
    onManualIpClick: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = SheetDarkBg,
        scrimColor = SheetScrimColor,
        dragHandle = null
    ) {
        SlydDeviceSearchSheetContent(
            devices = devices,
            isScanning = isScanning,
            onRescan = onRescan,
            onConnectClick = onConnectClick,
            onScanQrClick = onScanQrClick,
            onManualIpClick = onManualIpClick
        )
    }
}

@Composable
private fun SlydDeviceSearchSheetContent(
    devices: List<DiscoveredDeviceRowUi>,
    isScanning: Boolean,
    onRescan: () -> Unit,
    onConnectClick: (DiscoveredDeviceRowUi) -> Unit,
    onScanQrClick: () -> Unit,
    onManualIpClick: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "scanRadar")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = SheetHairline,
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
            )
            .background(SheetDarkBg, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 14.dp)
    ) {
        // Drag handle
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(38.dp)
                .height(4.dp)
                .background(Color(0xFF3F3F46), RoundedCornerShape(999.dp))
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Nearby PCs",
                        color = Color.White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .alpha(if (isScanning) (0.45f + 0.55f * (1f - pulse)) else 1f)
                            .background(AmberDot, CircleShape)
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (isScanning) "Scanning local Wi-Fi…" else "Tap a PC to connect",
                    color = MutedTextGray,
                    fontSize = 13.sp
                )
            }

            Surface(
                onClick = onRescan,
                shape = CircleShape,
                color = Color(0xFF1F1F23),
                border = BorderStroke(1.dp, SheetHairline),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Rescan",
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Compact centered live radar graphic
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(128.dp)) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val maxR = size.minDimension * 0.49f

                drawCircle(Color.White.copy(alpha = 0.06f), maxR, c, style = Stroke(1.dp.toPx()))
                drawCircle(EmeraldDot.copy(alpha = 0.18f), maxR * 0.72f, c, style = Stroke(1.dp.toPx()))
                drawCircle(EmeraldDot.copy(alpha = 0.28f), maxR * 0.50f, c, style = Stroke(1.2.dp.toPx()))

                if (isScanning) {
                    val pr = maxR * (0.32f + 0.65f * pulse)
                    drawCircle(
                        color = EmeraldDot.copy(alpha = (1f - pulse) * 0.35f),
                        radius = pr,
                        center = c,
                        style = Stroke(1.4.dp.toPx())
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(Color(0xFF1B1B1F), CircleShape)
                    .border(1.2.dp, EmeraldDot.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Devices,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Discovered Devices List (hairline dividers only)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            if (devices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No Slyd PCs found yet on this Wi-Fi",
                        color = MutedTextGray,
                        fontSize = 13.sp
                    )
                }
            } else {
                devices.forEachIndexed { idx, dev ->
                    DeviceSearchRow(
                        device = dev,
                        onConnect = { onConnectClick(dev) }
                    )
                    if (idx < devices.lastIndex) {
                        HorizontalDivider(thickness = 1.dp, color = SheetHairline)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(thickness = 1.dp, color = SheetHairline)
        Spacer(modifier = Modifier.height(16.dp))

        // Bottom Fallback Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            OutlinedButton(
                onClick = onScanQrClick,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, Color(0xFF34343B)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.QrCodeScanner,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Scan QR Code",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Text(
                text = "Enter IP manually",
                color = Color(0xFFD4D4D8),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onManualIpClick)
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun DeviceSearchRow(
    device: DiscoveredDeviceRowUi,
    onConnect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (device.isOnline) 1f else 0.55f)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(
                    if (device.isOnline && device.isPrimary) EmeraldDot.copy(alpha = 0.14f) else Color(0xFF1D1D21),
                    CircleShape
                )
                .border(
                    width = 1.dp,
                    color = if (device.isOnline && device.isPrimary) EmeraldDot.copy(alpha = 0.55f) else SheetHairline,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.LaptopMac,
                contentDescription = null,
                tint = if (device.isOnline) Color.White else MutedTextGray,
                modifier = Modifier.size(19.dp)
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (device.isOnline && !device.ip.isNullOrBlank()) {
                        "${device.ip} · "
                    } else {
                        "Offline · "
                    },
                    color = MutedTextGray,
                    fontSize = 12.sp,
                    fontFamily = if (device.isOnline) FontFamily.Monospace else FontFamily.Default
                )
                Text(
                    text = device.signalLabel,
                    color = if (device.isOnline && device.isPrimary) EmeraldDot else MutedTextGray,
                    fontSize = 12.sp,
                    fontWeight = if (device.isOnline && device.isPrimary) FontWeight.Medium else FontWeight.Normal
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        when {
            device.isOnline && device.isPrimary -> {
                Button(
                    onClick = onConnect,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF0D0D0F)
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Text("Connect", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            device.isOnline -> {
                OutlinedButton(
                    onClick = onConnect,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, Color(0xFF3A3A42)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.height(36.dp)
                ) {
                    Text("Connect", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            else -> {
                Text(
                    text = "Retry",
                    color = Color(0xFFA1A1AA),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clickable(onClick = onConnect)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun SlydDeviceSearchSheetPreview() {
    SlydDeviceSearchSheetContent(
        devices = listOf(
            DiscoveredDeviceRowUi("1", "DESKTOP-HOME", "192.168.1.12", 47821, isOnline = true, isPrimary = true, isPaired = true, signalLabel = "Strong"),
            DiscoveredDeviceRowUi("2", "LAPTOP-WORK", "192.168.1.18", 47821, isOnline = true, isPrimary = false, isPaired = false, signalLabel = "Good"),
            DiscoveredDeviceRowUi("3", "HOME-PC", null, 47821, isOnline = false, isPrimary = false, isPaired = true, signalLabel = "Last seen 2h ago")
        ),
        isScanning = true,
        onRescan = {},
        onConnectClick = {},
        onScanQrClick = {},
        onManualIpClick = {}
    )
}
