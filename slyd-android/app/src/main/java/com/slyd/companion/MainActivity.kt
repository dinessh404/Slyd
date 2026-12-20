package com.slyd.companion

import android.Manifest
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.slyd.companion.ui.DiscoveredDeviceRowUi
import com.slyd.companion.ui.SlydDeviceSearchSheet
import com.slyd.companion.ui.SlydDeviceUi
import com.slyd.companion.ui.SlydDialogs
import com.slyd.companion.ui.SlydHomeScreen
import com.slyd.companion.ui.SlydHomeUiState
import com.slyd.companion.ui.SlydIntroScreen
import com.slyd.companion.ui.SlydRecentItemUi
import com.slyd.companion.ui.SlydSettingsSheet
import com.slyd.companion.ui.SlydSettingsUiState
import com.slyd.companion.ui.StagedItemUi
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private data class CalmPalette(
        val isDark: Boolean,
        val canvas: Int,
        val surfaceLow: Int,
        val surfaceContainer: Int,
        val card: Int,
        val border: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val primary: Int,
        val onPrimary: Int,
        val sageTint: Int,
        val sageInk: Int,
        val skyTint: Int,
        val skyInk: Int,
        val sandTint: Int,
        val sandInk: Int
    )

    private data class StashItem(
        val id: String,
        val kind: String, // "file" | "text" | "url"
        val label: String,
        val uri: Uri? = null,
        val mimeType: String? = null,
        val sizeBytes: Long? = null,
        val textValue: String? = null
    )

    private lateinit var pairingStore: PairingStore
    private lateinit var transport: SlydTransport

    private var activeAddNodeDialog: BottomSheetDialog? = null
    private var sheetNearbyList: LinearLayout? = null
    private var sheetNearbyEmpty: TextView? = null
    private var sheetPairedList: LinearLayout? = null
    private var latestNearbyPcs: List<NearbyPc> = emptyList()
    private var latestPairedPcs: List<PairedPc> = emptyList()
    private var latestActivePcId: String? = null
    private var latestExchangeFeed: List<ExchangeItem> = emptyList()
    private var latestConnState: ConnectionState = ConnectionState.Scanning
    private var latestWsLive: Boolean = false
    private var targetAllDevices: Boolean = false

    private val stashItems = mutableListOf<StashItem>()
    private val stagedFiles = mutableStateListOf<StashItem>()
    private val failedStashBatch = mutableListOf<StashItem>()
    private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

    private val showSettingsSheetState = mutableStateOf(false)
    private val showDeviceSearchSheetState = mutableStateOf(false)
    private val showManualIpDialogState = mutableStateOf(false)

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents?.trim().orEmpty()
        if (raw.isEmpty()) return@registerForActivityResult
        runCatching {
            val json = JSONObject(raw)
            if (json.optString("app").equals("SLYD", ignoreCase = true)) {
                val ip = json.optString("ip").trim()
                val port = json.optInt("port", SlydTransport.HTTP_PORT)
                val pin = json.optString("pin").trim()
                val pcName = json.optString("name", ip)
                if (ip.isNotEmpty() && pin.length == 6) {
                    Toast.makeText(this, "Connecting to $pcName ($ip)…", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val res = transport.pairWithPc(ip, port, pin)
                        res.onSuccess { paired ->
                            Toast.makeText(this@MainActivity, "Paired with ${paired.name}", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(
                                this@MainActivity,
                                err.message ?: "Pairing failed — check Wi-Fi/Hotspot",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                } else {
                    Toast.makeText(this, "QR code missing IP or 6-digit PIN", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Not a SLYD QR code", Toast.LENGTH_SHORT).show()
            }
        }.onFailure {
            Toast.makeText(this, "Invalid QR code format", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickFilesLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                appendStagedUris(uris)
            }
        }

    private val pickGalleryLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            if (uris.isNotEmpty()) {
                appendStagedUris(uris)
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            SlydConnectionService.start(applicationContext)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.parseColor("#0D0D0F")
        window.navigationBarColor = Color.parseColor("#ECECE7")
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = true
        }

        pairingStore = SlydApp.instance.pairingStore
        transport = SlydApp.instance.transport

        setContent {
            var showIntro by remember { mutableStateOf(pairingStore.isIntroAnimationEnabled()) }
            var showDisconnectDialog by remember { mutableStateOf(false) }
            var pendingConnectPcId by remember { mutableStateOf<String?>(null) }
            var pendingConnectPcName by remember { mutableStateOf<String?>(null) }
            var showSettingsSheet by showSettingsSheetState
            var showDeviceSearchSheet by showDeviceSearchSheetState
            var showManualIpDialog by showManualIpDialogState
            var pendingPinTarget by remember { mutableStateOf<DiscoveredDeviceRowUi?>(null) }

            var introEnabled by remember { mutableStateOf(pairingStore.isIntroAnimationEnabled()) }
            var ringAnimEnabled by remember { mutableStateOf(pairingStore.isProgressRingAnimationEnabled()) }
            var keepScreenOnEnabled by remember { mutableStateOf(pairingStore.isKeepScreenOnEnabled()) }
            var autoConnectEnabled by remember { mutableStateOf(pairingStore.isAutoConnectEnabled()) }
            var localDeviceName by remember { mutableStateOf(pairingStore.getLocalDeviceName()) }

            val connState by transport.connectionState.collectAsState()
            val wsLive by transport.wsLive.collectAsState()
            val pairedPcs by transport.pairedPcs.collectAsState()
            val nearbyPcs by transport.nearbyPcs.collectAsState()
            val isScanning by transport.isScanning.collectAsState()
            val activePcId by transport.activePcId.collectAsState()
            val exchangeFeed by transport.exchangeFeed.collectAsState()
            val transferUi by transport.transferUiState.collectAsState()

            LaunchedEffect(transferUi.isTransferring, keepScreenOnEnabled) {
                if (transferUi.isTransferring && keepScreenOnEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            val activePc = pairedPcs.firstOrNull { it.id == activePcId } ?: pairedPcs.firstOrNull()
            val isConnected = activePc != null && (
                wsLive ||
                    connState is ConnectionState.ConnectedWlan ||
                    connState is ConnectionState.ConnectedBluetooth
                )
            val statusLine = when {
                isConnected && connState is ConnectionState.ConnectedBluetooth -> "Connected · Bluetooth"
                isConnected -> "Strong · Ready both ways"
                activePc != null -> "Searching on local Wi-Fi…"
                else -> "Searching on local Wi-Fi…"
            }

            val uiState = SlydHomeUiState(
                localDeviceName = localDeviceName,
                isConnected = isConnected,
                connectedPcName = activePc?.name,
                statusLine = statusLine,
                devices = pairedPcs.map { pc ->
                    SlydDeviceUi(
                        id = pc.id,
                        name = pc.name,
                        isActive = pc.id == activePc?.id
                    )
                },
                recentItems = exchangeFeed.take(3).map { item ->
                    val isImg = item.mimeType?.startsWith("image/") == true ||
                        item.label.endsWith(".jpg", true) ||
                        item.label.endsWith(".jpeg", true) ||
                        item.label.endsWith(".png", true) ||
                        item.label.endsWith(".webp", true)
                    SlydRecentItemUi(
                        id = item.id,
                        label = item.label.substringAfterLast('/'),
                        sizeText = item.sizeBytes?.let { formatSize(it) },
                        isFile = item.kind == "file",
                        isImage = isImg,
                        isIncoming = item.direction.startsWith("From", ignoreCase = true)
                    )
                },
                stagedFiles = stagedFiles.map { item ->
                    val isImg = item.mimeType?.startsWith("image/") == true ||
                        item.label.endsWith(".jpg", true) ||
                        item.label.endsWith(".jpeg", true) ||
                        item.label.endsWith(".png", true) ||
                        item.label.endsWith(".webp", true)
                    StagedItemUi(
                        id = item.id,
                        name = item.label,
                        sizeText = item.sizeBytes?.let { formatSize(it) } ?: "File",
                        isImage = isImg
                    )
                },
                isTransferring = transferUi.isTransferring,
                transferPercent = (transferUi.transferProgress * 100f).toInt().coerceIn(0, 100),
                transferProgressFraction = transferUi.transferProgress,
                transferSpeedText = transferUi.transferSpeedLabel,
                transferDirection = transferUi.transferDirection,
                completedFlash = transferUi.completedFlash,
                progressRingAnimationEnabled = ringAnimEnabled,
                transferTransportLabel = transferUi.transportLabel
            )

            SlydHomeScreen(
                state = uiState,
                onOpenSettings = { showSettingsSheet = true },
                onRequestDisconnect = { showDisconnectDialog = true },
                onOpenPairSheet = {
                    showDeviceSearchSheet = true
                    transport.refreshDiscovery()
                },
                onDeviceChipClick = { dev ->
                    if (isConnected && dev.isActive) {
                        showDisconnectDialog = true
                    } else {
                        pendingConnectPcId = dev.id
                        pendingConnectPcName = dev.name
                    }
                },
                onPickFiles = { pickFilesLauncher.launch(arrayOf("*/*")) },
                onPickGallery = {
                    pickGalleryLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                },
                onPasteText = { sendClipboardImmediately() },
                onViewAllRecent = { openViewAllRecentSheet() },
                onRecentItemClick = { recent ->
                    val match = exchangeFeed.firstOrNull { it.id == recent.id }
                    if (match != null) openExchangeItem(match)
                },
                onRemoveStaged = { id ->
                    stagedFiles.removeAll { it.id == id }
                },
                onHeroButtonClick = {
                    when {
                        transferUi.isTransferring -> transport.cancelActiveTransfer()
                        isConnected && stagedFiles.isNotEmpty() -> sendStagedBatch()
                        isConnected -> {
                            // Idle connected tap gives haptic pulse + radar ripple only (never opens Files)
                        }
                        else -> {
                            transport.reconnectActiveSession()
                            transport.refreshDiscovery()
                        }
                    }
                }
            )

            SlydDialogs(
                showDisconnectDialog = showDisconnectDialog,
                connectedPcName = activePc?.name,
                pendingConnectDevice = pendingConnectPcName,
                onDismissDisconnect = { showDisconnectDialog = false },
                onConfirmDisconnect = {
                    showDisconnectDialog = false
                    transport.disconnectActiveSession()
                },
                onDismissConnect = {
                    pendingConnectPcId = null
                    pendingConnectPcName = null
                },
                onConfirmConnect = {
                    val targetId = pendingConnectPcId
                    pendingConnectPcId = null
                    pendingConnectPcName = null
                    if (targetId != null) {
                        transport.selectActivePc(targetId)
                    }
                }
            )

            if (showSettingsSheet) {
                SlydSettingsSheet(
                    state = SlydSettingsUiState(
                        introAnimationEnabled = introEnabled,
                        progressRingAnimationEnabled = ringAnimEnabled,
                        keepScreenOnEnabled = keepScreenOnEnabled,
                        autoConnectLastPc = autoConnectEnabled,
                        deviceName = localDeviceName
                    ),
                    onDismiss = { showSettingsSheet = false },
                    onToggleIntroAnimation = {
                        introEnabled = it
                        pairingStore.setIntroAnimationEnabled(it)
                    },
                    onToggleProgressRing = {
                        ringAnimEnabled = it
                        pairingStore.setProgressRingAnimationEnabled(it)
                    },
                    onToggleKeepScreenOn = {
                        keepScreenOnEnabled = it
                        pairingStore.setKeepScreenOnEnabled(it)
                    },
                    onToggleAutoConnect = {
                        autoConnectEnabled = it
                        pairingStore.setAutoConnectEnabled(it)
                    },
                    onDeviceNameChange = { name ->
                        if (name.isNotBlank()) {
                            pairingStore.setLocalDeviceName(name)
                            localDeviceName = pairingStore.getLocalDeviceName()
                            transport.refreshLocalDeviceName()
                        }
                    },
                    onUnpairAll = {
                        showSettingsSheet = false
                        transport.unpairAllDevices()
                    }
                )
            }

            if (showDeviceSearchSheet) {
                val mergedRows = buildList {
                    nearbyPcs.forEachIndexed { idx, pc ->
                        add(
                            DiscoveredDeviceRowUi(
                                id = pc.id,
                                name = pc.name,
                                ip = pc.ip,
                                port = pc.port,
                                isOnline = true,
                                isPrimary = idx == 0,
                                isPaired = pairedPcs.any { it.id == pc.id },
                                signalLabel = if (idx == 0) "Strong" else "Good"
                            )
                        )
                    }
                    pairedPcs.filter { paired -> nearbyPcs.none { it.id == paired.id } }.forEach { off ->
                        add(
                            DiscoveredDeviceRowUi(
                                id = off.id,
                                name = off.name,
                                ip = null,
                                port = SlydTransport.HTTP_PORT,
                                isOnline = false,
                                isPrimary = false,
                                isPaired = true,
                                signalLabel = "Tap Retry"
                            )
                        )
                    }
                }

                SlydDeviceSearchSheet(
                    devices = mergedRows,
                    isScanning = isScanning || nearbyPcs.isEmpty(),
                    onDismiss = { showDeviceSearchSheet = false },
                    onRescan = { transport.refreshDiscovery() },
                    onConnectClick = { row ->
                        showDeviceSearchSheet = false
                        if (row.isPaired && row.isOnline) {
                            transport.selectActivePc(row.id)
                        } else if (row.isPaired) {
                            Toast.makeText(this@MainActivity, "Retrying ${row.name}…", Toast.LENGTH_SHORT).show()
                            lifecycleScope.launch {
                                val res = transport.retryConnectOrPing(row.id)
                                if (res.getOrDefault(false)) {
                                    Toast.makeText(this@MainActivity, "Connected to ${row.name}", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "${row.name} still offline — check Wi-Fi/Hotspot",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } else if (!row.ip.isNullOrBlank()) {
                            pendingPinTarget = row
                        } else {
                            transport.refreshDiscovery()
                        }
                    },
                    onScanQrClick = {
                        showDeviceSearchSheet = false
                        val opts = ScanOptions().apply {
                            setCaptureActivity(PortraitCaptureActivity::class.java)
                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            setPrompt("Scan the QR code on SLYD PC")
                            setBeepEnabled(false)
                            setOrientationLocked(true)
                        }
                        qrScanLauncher.launch(opts)
                    },
                    onManualIpClick = {
                        showDeviceSearchSheet = false
                        showManualIpDialog = true
                    }
                )
            }

            if (pendingPinTarget != null) {
                val target = pendingPinTarget!!
                var pinInput by remember(target.id) { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { pendingPinTarget = null },
                    containerColor = androidx.compose.ui.graphics.Color(0xFF141416),
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text("Pair with ${target.name}", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.SemiBold)
                    },
                    text = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Enter the 6-digit PIN shown on ${target.name} (${target.ip})",
                                color = androidx.compose.ui.graphics.Color(0xFFA1A1AA)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = pinInput,
                                onValueChange = { pinInput = it.filter { ch -> ch.isDigit() }.take(6) },
                                label = { Text("6-digit PIN") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    unfocusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                                    unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFF27272A)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingPinTarget = null }) {
                            Text("Cancel", color = androidx.compose.ui.graphics.Color(0xFF8E939C))
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val pin = pinInput.trim()
                                val ip = target.ip
                                if (!ip.isNullOrBlank() && pin.length == 6) {
                                    pendingPinTarget = null
                                    lifecycleScope.launch {
                                        transport.pairWithPc(ip, target.port, pin)
                                    }
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                                contentColor = androidx.compose.ui.graphics.Color(0xFF0D0D0F)
                            )
                        ) {
                            Text("Pair", fontWeight = FontWeight.SemiBold)
                        }
                    }
                )
            }

            if (showManualIpDialog) {
                var ipText by remember { mutableStateOf("") }
                var pinText by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { showManualIpDialog = false },
                    containerColor = androidx.compose.ui.graphics.Color(0xFF141416),
                    shape = RoundedCornerShape(24.dp),
                    title = {
                        Text("Pair PC Manually", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.SemiBold)
                    },
                    text = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = ipText,
                                onValueChange = { ipText = it },
                                label = { Text("PC IP (e.g. 192.168.1.12)") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    unfocusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                                    unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFF27272A)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = pinText,
                                onValueChange = { pinText = it.filter { ch -> ch.isDigit() }.take(6) },
                                label = { Text("6-digit PIN") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    unfocusedTextColor = androidx.compose.ui.graphics.Color.White,
                                    focusedBorderColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                                    unfocusedBorderColor = androidx.compose.ui.graphics.Color(0xFF27272A)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showManualIpDialog = false }) {
                            Text("Cancel", color = androidx.compose.ui.graphics.Color(0xFF8E939C))
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val host = ipText.trim()
                                val pin = pinText.trim()
                                if (host.isNotEmpty() && pin.length == 6) {
                                    showManualIpDialog = false
                                    lifecycleScope.launch {
                                        val res = transport.pairWithPc(host, SlydTransport.HTTP_PORT, pin)
                                        res.onSuccess { paired ->
                                            Toast.makeText(this@MainActivity, "Paired with ${paired.name}", Toast.LENGTH_SHORT).show()
                                        }.onFailure { err ->
                                            Toast.makeText(
                                                this@MainActivity,
                                                err.message ?: "Pairing failed",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                                contentColor = androidx.compose.ui.graphics.Color(0xFF0D0D0F)
                            )
                        ) {
                            Text("Pair", fontWeight = FontWeight.SemiBold)
                        }
                    }
                )
            }

            if (showIntro) {
                SlydIntroScreen(
                    enableIntroAnimation = introEnabled,
                    onAnimationFinished = { showIntro = false }
                )
            }
        }

        observeTransport()
        requestRuntimePermissions()
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        SlydApp.instance.isForegroundUiVisible = true
        transport.triggerImmediatePoll()
        refreshBatteryPrompt()
        if (pairingStore.isAutoCatchClipboardEnabled() && stashItems.isEmpty()) {
            // Silently offer clipboard if user enabled auto-catch and clipboard has non-empty text
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (clipText.isNotEmpty() && latestExchangeFeed.none { it.label == clipText }) {
                stashText(clipText)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        SlydApp.instance.isForegroundUiVisible = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun currentPalette(): CalmPalette {
        val mode = pairingStore.getThemeMode()
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val isDark = when (mode) {
            "dark" -> true
            "light" -> false
            else -> systemDark
        }

        return if (isDark) {
            CalmPalette(
                isDark = true,
                canvas = Color.parseColor("#0E1511"),
                surfaceLow = Color.parseColor("#161D19"),
                surfaceContainer = Color.parseColor("#1A211D"),
                card = Color.parseColor("#161D19"),
                border = Color.parseColor("#414944"),
                textPrimary = Color.parseColor("#DDE4DE"),
                textSecondary = Color.parseColor("#C0C9C2"),
                primary = Color.parseColor("#A0D1BA"),
                onPrimary = Color.parseColor("#033828"),
                sageTint = Color.parseColor("#245341"),
                sageInk = Color.parseColor("#D6EDE1"),
                skyTint = Color.parseColor("#004E5C"),
                skyInk = Color.parseColor("#D8F2F7"),
                sandTint = Color.parseColor("#643F00"),
                sandInk = Color.parseColor("#FFEEDD")
            )
        } else {
            CalmPalette(
                isDark = false,
                canvas = Color.parseColor("#F4FBF5"),
                surfaceLow = Color.parseColor("#EFF5EF"),
                surfaceContainer = Color.parseColor("#E9F0E9"),
                card = Color.parseColor("#FFFFFF"),
                border = Color.parseColor("#C9D2CB"),
                textPrimary = Color.parseColor("#161D19"),
                textSecondary = Color.parseColor("#414944"),
                primary = Color.parseColor("#245341"),
                onPrimary = Color.parseColor("#FFFFFF"),
                sageTint = Color.parseColor("#E3EFE9"),
                sageInk = Color.parseColor("#204F3D"),
                skyTint = Color.parseColor("#D8F2F7"),
                skyInk = Color.parseColor("#003640"),
                sandTint = Color.parseColor("#F9EFE0"),
                sandInk = Color.parseColor("#643F00")
            )
        }
    }

    private fun roundedBox(fill: Int, stroke: Int, radiusDp: Float, strokeDp: Float = 1f): GradientDrawable {
        val dp = resources.displayMetrics.density
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusDp * dp
            if (strokeDp > 0f) {
                setStroke((strokeDp * dp).toInt(), stroke)
            }
        }
    }

    private fun gentleHaptic(view: View) {
        if (pairingStore.isHapticFeedbackEnabled()) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (!hasPerm(Manifest.permission.READ_MEDIA_IMAGES)) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (!hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) {
                needed.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (!hasPerm(Manifest.permission.BLUETOOTH_SCAN)) {
                needed.add(Manifest.permission.BLUETOOTH_SCAN)
            }
        }

        if (needed.isEmpty()) {
            SlydConnectionService.start(applicationContext)
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasPerm(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun stageUrisIntoStash(uris: List<Uri>) {
        for (uri in uris) {
            var name = "shared-file.bin"
            var size: Long? = null
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
            val mime = contentResolver.getType(uri)
            if (stashItems.none { it.uri == uri }) {
                stashItems.add(
                    StashItem(
                        id = "stash-${System.currentTimeMillis()}-${stashItems.size}",
                        kind = "file",
                        label = name,
                        uri = uri,
                        mimeType = mime,
                        sizeBytes = size
                    )
                )
            }
        }
        renderStashTray()
    }

    private fun stashCurrentClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (clipText.isEmpty()) return
        stashText(clipText)
    }

    private fun stashText(text: String) {
        val kind = if (text.startsWith("http://") || text.startsWith("https://")) "url" else "text"
        if (stashItems.none { it.textValue == text }) {
            stashItems.add(
                StashItem(
                    id = "stash-${System.currentTimeMillis()}-${stashItems.size}",
                    kind = kind,
                    label = text,
                    sizeBytes = text.toByteArray().size.toLong(),
                    textValue = text
                )
            )
            renderStashTray()
        }
    }

    private fun appendStagedUris(uris: List<Uri>) {
        for (uri in uris) {
            if (stagedFiles.any { it.uri == uri }) continue
            var name = "shared-file.bin"
            var size: Long? = null
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                }
            }
            val mime = contentResolver.getType(uri)
            stagedFiles.add(
                StashItem(
                    id = "stg-${System.currentTimeMillis()}-${stagedFiles.size}-${uri.hashCode()}",
                    kind = "file",
                    label = name,
                    uri = uri,
                    mimeType = mime,
                    sizeBytes = size
                )
            )
        }
    }

    private fun sendStagedBatch() {
        if (stagedFiles.isEmpty()) return
        if (pairingStore.getPairedPc() == null) {
            openAddNodeSheet()
            return
        }
        val batch = stagedFiles.toList()
        stagedFiles.clear()
        lifecycleScope.launch {
            for (item in batch) {
                if (item.kind == "file" && item.uri != null) {
                    transport.sendFile(item.uri)
                } else if (item.textValue != null) {
                    transport.sendText(item.textValue)
                }
            }
        }
    }

    private fun sendUrisImmediately(uris: List<Uri>) {
        if (pairingStore.getPairedPc() == null) {
            stageUrisIntoStash(uris)
            openAddNodeSheet()
            return
        }
        stageUrisIntoStash(uris)
        sendAllStashed()
    }

    private fun sendClipboardImmediately() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (clipText.isEmpty()) return
        if (pairingStore.getPairedPc() == null) {
            stashText(clipText)
            openAddNodeSheet()
            return
        }
        lifecycleScope.launch {
            transport.sendText(clipText)
        }
    }

    private fun openViewAllRecentSheet() {
        val p = currentPalette()
        val dp = resources.displayMetrics.density
        val dialog = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.canvas)
            setPadding((20 * dp).toInt(), (18 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt())
        }
        val header = TextView(this).apply {
            text = "Recent Transfers"
            textSize = 18f
            setTextColor(p.textPrimary)
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        container.addView(header)

        if (latestExchangeFeed.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No transfers yet"
                textSize = 13.5f
                setTextColor(p.textSecondary)
                setPadding(0, (12 * dp).toInt(), 0, (12 * dp).toInt())
            }
            container.addView(empty)
        } else {
            val scroll = android.widget.ScrollView(this)
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for (item in latestExchangeFeed) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                    background = roundedBox(p.card, p.border, 16f, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * dp).toInt() }
                    setOnClickListener {
                        openExchangeItem(item)
                        dialog.dismiss()
                    }
                }
                val title = TextView(this).apply {
                    text = item.label.substringAfterLast('/')
                    textSize = 13.5f
                    setTextColor(p.textPrimary)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val badge = TextView(this).apply {
                    text = item.status
                    textSize = 11.5f
                    setTextColor(p.textSecondary)
                }
                row.addView(title)
                row.addView(badge)
                list.addView(row)
            }
            scroll.addView(list)
            container.addView(scroll)
        }
        dialog.setContentView(container)
        dialog.show()
    }

    private fun applyCalmTheme() {
        // Handled reactively by Compose UI
    }

    private fun refreshBatteryPrompt() {
        // Handled non-intrusively
    }

    private fun renderStashTray() {
        // Handled reactively by Compose UI
    }

    private fun updateConnectionUi(state: ConnectionState) {
        // Handled reactively by Compose UI
    }

    private fun renderPairedDevicesStrip() {
        // Handled reactively by Compose UI
    }

    private fun renderExchangeFeed() {
        // Handled reactively by Compose UI
    }

    private fun sendAllStashed() {
        if (stashItems.isEmpty()) return
        if (pairingStore.getPairedPc() == null) {
            openAddNodeSheet()
            return
        }
        val toSend = stashItems.toList()
        stashItems.clear()
        renderStashTray()

        if (pairingStore.isKeepScreenOnEnabled()) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        lifecycleScope.launch {
            val failed = mutableListOf<StashItem>()
            try {
                val targets = if (targetAllDevices && latestPairedPcs.size > 1) {
                    latestPairedPcs.map { it.id }
                } else {
                    listOfNotNull(latestActivePcId ?: pairingStore.getActivePcId())
                }
                val originalId = latestActivePcId
                for (targetId in targets) {
                    if (targets.size > 1) transport.selectActivePc(targetId)
                    for (item in toSend) {
                        val res = if (item.kind == "file" && item.uri != null) {
                            transport.sendFile(item.uri)
                        } else if (item.textValue != null) {
                            transport.sendText(item.textValue)
                        } else {
                            Result.success("ok")
                        }
                        if (res.isFailure && !failed.contains(item)) {
                            failed.add(item)
                        }
                    }
                }
                if (targets.size > 1 && originalId != null) {
                    transport.selectActivePc(originalId)
                }
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            if (failed.isNotEmpty()) {
                failedStashBatch.clear()
                failedStashBatch.addAll(failed)
            }
        }
    }

    private fun loadThumbnailAsync(uri: Uri, target: ImageView) {
        lifecycleScope.launch {
            val bmp: Bitmap? = withContext(Dispatchers.IO) {
                runCatching {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, opts)
                    }
                }.getOrNull()
            }
            if (bmp != null) {
                target.setImageBitmap(bmp)
            }
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val cn = ComponentName(this, SlydNotificationListener::class.java).flattenToString()
        return flat.split(":").any { it.equals(cn, ignoreCase = true) }
    }

    private fun openSettingsSheet() {
        showSettingsSheetState.value = true
    }

    private fun openAddNodeSheet() {
        showDeviceSearchSheetState.value = true
        transport.refreshDiscovery()
    }

    private fun renderSheetPairedList() {
        val container = sheetPairedList ?: return
        val p = currentPalette()
        val dp = resources.displayMetrics.density
        container.removeAllViews()

        if (latestPairedPcs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No paired PCs yet."
                setTextColor(p.textSecondary)
                textSize = 12.5f
            }
            container.addView(empty)
            return
        }

        for (pc in latestPairedPcs) {
            val isActive = pc.id == latestActivePcId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                background = roundedBox(p.surfaceLow, if (isActive) p.primary else p.border, 16f, if (isActive) 1.5f else 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * dp).toInt()
                }
                setOnClickListener {
                    targetAllDevices = false
                    transport.selectActivePc(pc.id)
                    renderSheetPairedList()
                }
            }

            val name = TextView(this).apply {
                text = pc.name
                setTextColor(p.textPrimary)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val unpairBtn = TextView(this).apply {
                text = "Unpair"
                setTextColor(p.sandInk)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                background = roundedBox(p.sandTint, p.sandTint, 999f, 0f)
                setOnClickListener {
                    transport.removePairedPc(pc.id)
                    renderSheetPairedList()
                }
            }

            row.addView(name)
            row.addView(unpairBtn)
            container.addView(row)
        }
    }

    private fun renderSheetNearbyList() {
        val container = sheetNearbyList ?: return
        val emptyText = sheetNearbyEmpty ?: return
        val p = currentPalette()

        container.removeAllViews()
        if (latestNearbyPcs.isEmpty()) {
            emptyText.visibility = View.VISIBLE
            return
        }
        emptyText.visibility = View.GONE

        val dp = resources.displayMetrics.density
        for (pc in latestNearbyPcs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
                background = roundedBox(p.surfaceLow, p.border, 16f, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * dp).toInt()
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    activeAddNodeDialog?.dismiss()
                    openPinSheet(pc.name, pc.ip, pc.port)
                }
            }

            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val title = TextView(this).apply {
                text = pc.name
                setTextColor(p.textPrimary)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
            }
            val sub = TextView(this).apply {
                text = "${pc.ip}:${pc.port} · Tap to pair"
                fontFeatureSettings = "tnum"
                setTextColor(p.textSecondary)
                textSize = 12f
            }
            meta.addView(title)
            meta.addView(sub)

            val badge = TextView(this).apply {
                text = "Pair"
                setTextColor(p.onPrimary)
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
                background = roundedBox(p.primary, p.primary, 999f, 0f)
            }

            row.addView(meta)
            row.addView(badge)
            container.addView(row)
        }
    }

    private fun openPinSheet(pcName: String, ip: String, port: Int) {
        val p = currentPalette()
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_pin, null)
        dialog.setContentView(view)
        view.setBackgroundColor(p.card)

        val title = view.findViewById<TextView>(R.id.pinDialogTitle)
        val subtitle = view.findViewById<TextView>(R.id.pinDialogSubtitle)
        val errText = view.findViewById<TextView>(R.id.pinDialogError)
        val cancelBtn = view.findViewById<Button>(R.id.pinCancelBtn)
        val confirmBtn = view.findViewById<Button>(R.id.pinConfirmBtn)

        title.text = "Pair with $pcName"
        title.typeface = Typeface.SERIF
        title.setTextColor(p.textPrimary)
        subtitle.text = "Enter the 6-digit PIN shown in Slyd ($ip:$port)"
        subtitle.setTextColor(p.textSecondary)
        cancelBtn.setTextColor(p.textSecondary)
        confirmBtn.setBackgroundColor(p.primary)
        confirmBtn.setTextColor(p.onPrimary)

        val digits = listOf<EditText>(
            view.findViewById(R.id.pinDigit1),
            view.findViewById(R.id.pinDigit2),
            view.findViewById(R.id.pinDigit3),
            view.findViewById(R.id.pinDigit4),
            view.findViewById(R.id.pinDigit5),
            view.findViewById(R.id.pinDigit6)
        )

        for (i in digits.indices) {
            digits[i].typeface = Typeface.MONOSPACE
            digits[i].background = roundedBox(p.surfaceLow, p.border, 12f, 1.5f)
            digits[i].setTextColor(p.textPrimary)
            digits[i].addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (s?.length == 1 && i < digits.lastIndex) {
                        digits[i + 1].requestFocus()
                    }
                }
            })
            digits[i].setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DEL &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    digits[i].text.isEmpty() &&
                    i > 0
                ) {
                    digits[i - 1].requestFocus()
                    digits[i - 1].setText("")
                    true
                } else {
                    false
                }
            }
        }

        cancelBtn.setOnClickListener { dialog.dismiss() }

        confirmBtn.setOnClickListener {
            val pin = digits.joinToString("") { it.text.toString().trim() }
            if (pin.length != 6) {
                errText.visibility = View.VISIBLE
                errText.setTextColor(p.sandInk)
                errText.text = "Enter all 6 digits."
                return@setOnClickListener
            }

            errText.visibility = View.GONE
            confirmBtn.isEnabled = false
            confirmBtn.text = "Pairing…"

            lifecycleScope.launch {
                val res = transport.pairWithPc(ip, port, pin)
                res.onSuccess {
                    targetAllDevices = false
                    dialog.dismiss()
                }.onFailure { err ->
                    confirmBtn.isEnabled = true
                    confirmBtn.text = "Pair"
                    errText.visibility = View.VISIBLE
                    errText.setTextColor(p.sandInk)
                    errText.text = err.message ?: "Could not verify PIN"
                }
            }
        }

        digits[0].requestFocus()
        dialog.show()
    }

    private fun observeTransport() {
        lifecycleScope.launch {
            transport.connectionState.collect { state ->
                latestConnState = state
                updateConnectionUi(state)
            }
        }

        lifecycleScope.launch {
            transport.wsLive.collect { live ->
                latestWsLive = live
                updateConnectionUi(latestConnState)
            }
        }

        lifecycleScope.launch {
            transport.pairedPcs.collect { pcs ->
                latestPairedPcs = pcs
                renderPairedDevicesStrip()
                renderSheetPairedList()
                updateConnectionUi(latestConnState)
            }
        }

        lifecycleScope.launch {
            transport.activePcId.collect { id ->
                latestActivePcId = id
                renderPairedDevicesStrip()
                renderSheetPairedList()
                updateConnectionUi(latestConnState)
            }
        }

        lifecycleScope.launch {
            transport.nearbyPcs.collect { list ->
                latestNearbyPcs = list
                renderSheetNearbyList()
            }
        }

        lifecycleScope.launch {
            transport.transferProgress.collect { _ ->
                // Rendered reactively in Compose HeroCircularAction
            }
        }

        lifecycleScope.launch {
            transport.exchangeFeed.collect { items ->
                latestExchangeFeed = items
                renderExchangeFeed()
            }
        }
    }

    private fun buildDevicePill(
        label: String,
        selected: Boolean,
        palette: CalmPalette,
        dp: Float,
        onClick: (View) -> Unit,
        onLongClick: (() -> Boolean)? = null
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (selected) palette.onPrimary else palette.textPrimary)
            gravity = Gravity.CENTER
            minHeight = (36 * dp).toInt()
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
            background = if (selected) {
                roundedBox(palette.primary, palette.primary, 999f, 0f)
            } else {
                roundedBox(palette.card, palette.border, 999f, 1f)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8 * dp).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener(onClick)
            if (onLongClick != null) {
                setOnLongClickListener { onLongClick() }
            }
        }
    }

    private fun openExchangeItem(item: ExchangeItem) {
        runCatching {
            if (item.kind == "file" && item.fileUri != null) {
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(item.fileUri, item.mimeType ?: "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(viewIntent, "Open file"))
            } else if (item.kind == "url") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.label)))
            } else {
                DownloadSaver.copyTextToClipboard(this, item.label)
            }
        }
    }

    private fun formatSpeed(bps: Long): String {
        if (bps <= 0L) return "0 KB/s"
        if (bps >= 1024L * 1024L) {
            return String.format("%.1f MB/s", bps / (1024.0 * 1024.0))
        }
        if (bps >= 1024L) {
            return "${bps / 1024L} KB/s"
        }
        return "$bps B/s"
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        if (bytes < 1024L * 1024L) return "${bytes / 1024L} KB"
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!sharedText.isNullOrBlank()) {
                    stashText(sharedText)
                }
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri != null) {
                    stageUrisIntoStash(listOf(uri))
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (!uris.isNullOrEmpty()) {
                    stageUrisIntoStash(uris)
                }
            }
        }
    }
}
