package com.slyd.companion.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val DialogBg = Color(0xFF141416)
private val DialogBorder = Color(0xFF27272A)
private val EmeraldAccent = Color(0xFF10B981)
private val SoftRedAccent = Color(0xFFEF4444)
private val MutedText = Color(0xFFA1A1AA)
private val DeepObsidian = Color(0xFF0D0D0F)

@Composable
fun SlydDialogs(
    showDisconnectDialog: Boolean,
    connectedPcName: String?,
    pendingConnectDevice: String?,
    onDismissDisconnect: () -> Unit,
    onConfirmDisconnect: () -> Unit,
    onDismissConnect: () -> Unit,
    onConfirmConnect: (String) -> Unit
) {
    if (showDisconnectDialog && !connectedPcName.isNullOrBlank()) {
        DisconnectConfirmDialog(
            pcName = connectedPcName,
            onDismiss = onDismissDisconnect,
            onConfirm = onConfirmDisconnect
        )
    }

    if (!pendingConnectDevice.isNullOrBlank()) {
        ConnectConfirmDialog(
            targetPcName = pendingConnectDevice,
            currentPcName = connectedPcName,
            onDismiss = onDismissConnect,
            onConfirm = { onConfirmConnect(pendingConnectDevice) }
        )
    }
}

@Composable
fun DisconnectConfirmDialog(
    pcName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    SlydConfirmationDialogShell(
        icon = Icons.Outlined.LinkOff,
        accentColor = SoftRedAccent,
        title = "Disconnect from $pcName?",
        subtitle = "Active file or text transfers with $pcName will stop immediately.",
        confirmLabel = "Disconnect",
        confirmContainerColor = SoftRedAccent,
        confirmContentColor = Color.White,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

@Composable
fun ConnectConfirmDialog(
    targetPcName: String,
    currentPcName: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val subtitle = if (!currentPcName.isNullOrBlank() && !currentPcName.equals(targetPcName, ignoreCase = true)) {
        "Connecting to $targetPcName will disconnect your current link to $currentPcName."
    } else {
        "Establish a direct Wi-Fi link with $targetPcName for bidirectional transfers."
    }

    SlydConfirmationDialogShell(
        icon = Icons.Outlined.LaptopMac,
        accentColor = EmeraldAccent,
        title = "Connect to $targetPcName?",
        subtitle = subtitle,
        confirmLabel = "Connect",
        confirmContainerColor = EmeraldAccent,
        confirmContentColor = DeepObsidian,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

@Composable
private fun SlydConfirmationDialogShell(
    icon: ImageVector,
    accentColor: Color,
    title: String,
    subtitle: String,
    confirmLabel: String,
    confirmContainerColor: Color,
    confirmContentColor: Color,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.60f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            SlydDialogCard(
                icon = icon,
                accentColor = accentColor,
                title = title,
                subtitle = subtitle,
                confirmLabel = confirmLabel,
                confirmContainerColor = confirmContainerColor,
                confirmContentColor = confirmContentColor,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
            )
        }
    }
}

@Composable
private fun SlydDialogCard(
    icon: ImageVector,
    accentColor: Color,
    title: String,
    subtitle: String,
    confirmLabel: String,
    confirmContainerColor: Color,
    confirmContentColor: Color,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp),
        shape = RoundedCornerShape(24.dp),
        color = DialogBg,
        border = BorderStroke(1.dp, DialogBorder)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .background(accentColor.copy(alpha = 0.14f), CircleShape)
                    .border(1.dp, accentColor.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(24.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = title,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = subtitle,
                color = MutedText,
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, DialogBorder),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Text(
                        text = "Cancel",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = confirmContainerColor,
                        contentColor = confirmContentColor
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) {
                    Text(
                        text = confirmLabel,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 400)
@Composable
private fun DisconnectDialogPreview() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.60f))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        SlydDialogCard(
            icon = Icons.Outlined.LinkOff,
            accentColor = SoftRedAccent,
            title = "Disconnect from DESKTOP-HOME?",
            subtitle = "Active file or text transfers with DESKTOP-HOME will stop immediately.",
            confirmLabel = "Disconnect",
            confirmContainerColor = SoftRedAccent,
            confirmContentColor = Color.White,
            onDismiss = {},
            onConfirm = {}
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 400)
@Composable
private fun ConnectDialogPreview() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.60f))
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        SlydDialogCard(
            icon = Icons.Outlined.LaptopMac,
            accentColor = EmeraldAccent,
            title = "Connect to laptop-work?",
            subtitle = "Connecting to laptop-work will disconnect your current link to DESKTOP-HOME.",
            confirmLabel = "Connect",
            confirmContainerColor = EmeraldAccent,
            confirmContentColor = DeepObsidian,
            onDismiss = {},
            onConfirm = {}
        )
    }
}
