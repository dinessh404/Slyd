package com.slyd.companion.ui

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SheetBg = Color(0xFF141416)
private val SheetBorder = Color(0xFF27272A)
private val SheetScrim = Color(0xFF0D0D0F).copy(alpha = 0.72f)
private val Emerald = Color(0xFF10B981)
private val SoftRed = Color(0xFFEF4444)
private val MutedLabel = Color(0xFF8E939C)
private val MutedSub = Color(0xFF7B8089)
private val SwitchOffTrack = Color(0xFF2C2C32)
private val SwitchOffThumb = Color(0xFF8E939C)

data class SlydSettingsUiState(
    val introAnimationEnabled: Boolean,
    val progressRingAnimationEnabled: Boolean,
    val keepScreenOnEnabled: Boolean,
    val autoConnectLastPc: Boolean,
    val deviceName: String,
    val saveLocation: String = "Downloads/SLYD/",
    val appVersionLabel: String = "v1.0.0 · Local LAN"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlydSettingsSheet(
    state: SlydSettingsUiState,
    onDismiss: () -> Unit,
    onToggleIntroAnimation: (Boolean) -> Unit,
    onToggleProgressRing: (Boolean) -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onDeviceNameChange: (String) -> Unit,
    onUnpairAll: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showNameDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        containerColor = SheetBg,
        scrimColor = SheetScrim,
        dragHandle = null
    ) {
        SlydSettingsSheetContent(
            state = state,
            onDismiss = onDismiss,
            onToggleIntroAnimation = onToggleIntroAnimation,
            onToggleProgressRing = onToggleProgressRing,
            onToggleKeepScreenOn = onToggleKeepScreenOn,
            onToggleAutoConnect = onToggleAutoConnect,
            onEditDeviceNameClick = { showNameDialog = true },
            onUnpairAll = onUnpairAll
        )
    }

    if (showNameDialog) {
        var draft by remember(state.deviceName) { mutableStateOf(state.deviceName) }
        AlertDialog(
            onDismissRequest = { showNameDialog = false },
            containerColor = SheetBg,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text("Device Name", color = Color.White, fontWeight = FontWeight.SemiBold)
            },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Emerald,
                        unfocusedBorderColor = SheetBorder,
                        cursorColor = Emerald
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                TextButton(onClick = { showNameDialog = false }) {
                    Text("Cancel", color = MutedLabel)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeviceNameChange(draft.trim())
                        showNameDialog = false
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Emerald,
                        contentColor = Color(0xFF0D0D0F)
                    )
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun SlydSettingsSheetContent(
    state: SlydSettingsUiState,
    onDismiss: () -> Unit,
    onToggleIntroAnimation: (Boolean) -> Unit,
    onToggleProgressRing: (Boolean) -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit,
    onEditDeviceNameClick: () -> Unit,
    onUnpairAll: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = SheetBorder,
                shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)
            )
            .background(SheetBg, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp))
            .verticalScroll(rememberScrollState())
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
            Text(
                text = "Settings",
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                onClick = onDismiss,
                shape = CircleShape,
                color = Color(0xFF1F1F23),
                border = BorderStroke(1.dp, SheetBorder),
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        // EXPERIENCE
        SettingsSectionHeader("EXPERIENCE")
        Spacer(modifier = Modifier.height(10.dp))

        SettingsToggleRow(
            title = "Opening Intro Animation",
            subtitle = "Play diagonal slice logo on launch",
            checked = state.introAnimationEnabled,
            onCheckedChange = onToggleIntroAnimation
        )
        SettingsToggleRow(
            title = "Progress Ring Animation",
            subtitle = "Live radar & transfer arc effects",
            checked = state.progressRingAnimationEnabled,
            onCheckedChange = onToggleProgressRing
        )
        SettingsToggleRow(
            title = "Keep Screen On",
            subtitle = "Prevent sleep during large transfers",
            checked = state.keepScreenOnEnabled,
            onCheckedChange = onToggleKeepScreenOn
        )

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(thickness = 1.dp, color = SheetBorder)
        Spacer(modifier = Modifier.height(20.dp))

        // CONNECTION
        SettingsSectionHeader("CONNECTION")
        Spacer(modifier = Modifier.height(10.dp))

        SettingsToggleRow(
            title = "Auto-Connect Last PC",
            subtitle = "Reconnect automatically on Wi-Fi",
            checked = state.autoConnectLastPc,
            onCheckedChange = onToggleAutoConnect
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onEditDeviceNameClick)
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Device Name",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.deviceName,
                    color = Color(0xFFD4D4D8),
                    fontSize = 13.5.sp,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = MutedLabel,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "Save Location",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = state.saveLocation,
                    color = MutedSub,
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MutedLabel,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(thickness = 1.dp, color = SheetBorder)
        Spacer(modifier = Modifier.height(20.dp))

        // ABOUT
        SettingsSectionHeader("ABOUT")
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "App Version",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = state.appVersionLabel,
                color = MutedSub,
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Unpair All Devices",
            color = SoftRed,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onUnpairAll)
                .padding(vertical = 8.dp, horizontal = 2.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        color = MutedLabel,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.9.sp
    )
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = MutedSub,
                fontSize = 12.5.sp
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = Emerald,
                uncheckedThumbColor = SwitchOffThumb,
                uncheckedTrackColor = SwitchOffTrack,
                uncheckedBorderColor = SheetBorder
            )
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 760)
@Composable
private fun SlydSettingsSheetPreview() {
    SlydSettingsSheetContent(
        state = SlydSettingsUiState(
            introAnimationEnabled = true,
            progressRingAnimationEnabled = true,
            keepScreenOnEnabled = false,
            autoConnectLastPc = true,
            deviceName = "Realme C21Y"
        ),
        onDismiss = {},
        onToggleIntroAnimation = {},
        onToggleProgressRing = {},
        onToggleKeepScreenOn = {},
        onToggleAutoConnect = {},
        onEditDeviceNameClick = {},
        onUnpairAll = {}
    )
}
