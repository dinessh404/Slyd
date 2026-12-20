package com.slyd.companion

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed class ConnectionState {
    data object Scanning : ConnectionState()
    data object Disconnected : ConnectionState()
    data class ConnectedWlan(val pcName: String, val ip: String, val port: Int) : ConnectionState()
    data class ConnectedBluetooth(val pcName: String, val btAddress: String) : ConnectionState()
}

data class NearbyPc(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val lastSeenMs: Long
)

data class ExchangeItem(
    val id: String,
    val direction: String, // "From <Device>" | "To <Device>"
    val kind: String, // "text" | "url" | "file"
    val label: String,
    val transport: String,
    val status: String, // "Queued…" | "Delivered" | "Received"
    val sizeBytes: Long? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val fileUri: Uri? = null,
    val mimeType: String? = null
)

data class IncomingEvent(
    val kind: String,
    val label: String,
    val transport: String,
    val fileUri: Uri? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null
)

data class TransferProgress(
    val active: Boolean,
    val percent: Int,
    val speedBps: Long,
    val transport: String
)

data class TransferUiState(
    val isTransferring: Boolean = false,
    val transferProgress: Float = 0f,
    val transferSpeedLabel: String = "",
    val transferDirection: String = "sent", // "sent" | "received"
    val activeFileName: String? = null,
    val completedFlash: Boolean = false,
    val transportLabel: String = "Wi-Fi Direct"
)

class SlydTransport(
    private val context: Context,
    private val pairingStore: PairingStore
) {
    companion object {
        private const val TAG = "SLYD_NET"
        const val HTTP_PORT = 47821
        const val UDP_DISCOVERY_PORT = 47822
        val SLYD_SPP_UUID: UUID = UUID.fromString("7a5b9c10-4d2e-4f8a-9b3c-1e2d3f4a5b6c")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Scanning)
    val connectionState: StateFlow<ConnectionState> = _connectionState

    private val _nearbyPcs = MutableStateFlow<List<NearbyPc>>(emptyList())
    val nearbyPcs: StateFlow<List<NearbyPc>> = _nearbyPcs

    private val nearbyMap = LinkedHashMap<String, NearbyPc>()
    private val discoveredEndpoints = ConcurrentHashMap<String, Pair<String, Int>>()
    private val inFlightPullIds = ConcurrentHashMap.newKeySet<String>()
    private val completedPullIds = ConcurrentHashMap.newKeySet<String>()
    private val sweepInProgress = AtomicBoolean(false)
    private var discoveryJob: Job? = null

    @Volatile
    private var lastSubnetSweepMs: Long = 0L

    @Volatile
    private var lastSubnetSweepPrefix: String? = null

    private val _incomingEvents = MutableSharedFlow<IncomingEvent>(extraBufferCapacity = 16)
    val incomingEvents: SharedFlow<IncomingEvent> = _incomingEvents

    private val _incomingHistory = MutableStateFlow<List<IncomingEvent>>(emptyList())
    val incomingHistory: StateFlow<List<IncomingEvent>> = _incomingHistory

    private val _exchangeFeed = MutableStateFlow<List<ExchangeItem>>(emptyList())
    val exchangeFeed: StateFlow<List<ExchangeItem>> = _exchangeFeed

    private val _pairedPcs = MutableStateFlow<List<PairedPc>>(pairingStore.getPairedPcs())
    val pairedPcs: StateFlow<List<PairedPc>> = _pairedPcs

    private val _activePcId = MutableStateFlow<String?>(pairingStore.getActivePcId())
    val activePcId: StateFlow<String?> = _activePcId

    private val _discoveryError = MutableStateFlow<String?>(null)
    val discoveryError: StateFlow<String?> = _discoveryError

    private val _wsLive = MutableStateFlow(false)
    val wsLive: StateFlow<Boolean> = _wsLive

    private val _transferProgress = MutableStateFlow(TransferProgress(false, 0, 0L, "WLAN"))
    val transferProgress: StateFlow<TransferProgress> = _transferProgress

    private val _transferUiState = MutableStateFlow(TransferUiState())
    val transferUiState: StateFlow<TransferUiState> = _transferUiState

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning

    private val cancelTransferFlag = AtomicBoolean(false)
    private var lastPongMs: Long = 0L
    private var heartbeatJob: Job? = null
    private var flashResetJob: Job? = null

    private var started = false
    private var monitorJob: Job? = null
    private var pollJob: Job? = null
    private var wsJob: Job? = null
    private var activeWs: WebSocket? = null

    @Volatile
    private var activeWifiNetwork: Network? = null

    @Volatile
    private var wsClient: OkHttpClient = buildWsClient(null)
    private var btServerSocket: BluetoothServerSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null

    @Volatile
    private var discoveredWlanIp: String? = null

    @Volatile
    private var discoveredWlanPort: Int = HTTP_PORT

    @Volatile
    private var manualDisconnected: Boolean = false

    private fun buildWsClient(network: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .pingInterval(5, TimeUnit.SECONDS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
        if (network != null) {
            builder.socketFactory(network.socketFactory)
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return runCatching { network.getAllByName(hostname).toList() }
                        .getOrElse { Dns.SYSTEM.lookup(hostname) }
                }
            })
        }
        return builder.build()
    }

    fun setWifiNetwork(network: Network?) {
        activeWifiNetwork = network
        wsClient = buildWsClient(network)
    }

    private fun openWifiConnection(url: URL): HttpURLConnection {
        val net = activeWifiNetwork
        if (net != null) {
            try {
                return net.openConnection(url) as HttpURLConnection
            } catch (err: Throwable) {
                Log.w(TAG, "openWifiConnection via TRANSPORT_WIFI failed, falling back to default route: ${err.message}")
            }
        }
        return url.openConnection() as HttpURLConnection
    }

    private fun ipPriority(ip: String): Int = when {
        ip.startsWith("169.254.") -> 2
        ip == "192.168.137.1" -> 1
        else -> 0
    }

    fun start() {
        if (started) return
        started = true
        acquireMulticastLock()
        startUdpDiscovery()
        startNsdDiscovery()
        startBluetoothServer()
        startConnectionMonitor()
        startOutboxPoller()
        startWebSocketLoop()
    }

    fun stop() {
        started = false
        monitorJob?.cancel()
        pollJob?.cancel()
        wsJob?.cancel()
        runCatching { activeWs?.close(1000, "Service stopped") }
        activeWs = null
        _wsLive.value = false
        runCatching { btServerSocket?.close() }
        runCatching {
            nsdDiscoveryListener?.let {
                (context.getSystemService(Context.NSD_SERVICE) as? NsdManager)?.stopServiceDiscovery(it)
            }
        }
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun acquireMulticastLock() {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        multicastLock = wifi.createMulticastLock("slyd_mdns_lock").apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "slyd_wifi_lock").apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun startConnectionMonitor() {
        monitorJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                synchronized(nearbyMap) {
                    val iter = nearbyMap.entries.iterator()
                    var changed = false
                    while (iter.hasNext()) {
                        if (now - iter.next().value.lastSeenMs > 20_000L) {
                            iter.remove()
                            changed = true
                        }
                    }
                    if (changed) {
                        _nearbyPcs.value = nearbyMap.values.toList()
                    }
                }

                val paired = pairingStore.getPairedPc()
                if (paired == null) {
                    _connectionState.value = ConnectionState.Scanning
                    delay(4000)
                    continue
                }

                if (manualDisconnected) {
                    _connectionState.value = ConnectionState.Disconnected
                    delay(4000)
                    continue
                }

                if (_wsLive.value) {
                    delay(4000)
                    continue
                }

                val liveEndpoint = discoveredEndpoints[paired.id]
                val candidateIp = liveEndpoint?.first ?: discoveredWlanIp
                val candidatePort = liveEndpoint?.second ?: discoveredWlanPort

                if (!candidateIp.isNullOrBlank() && pingWlan(candidateIp, candidatePort)) {
                    _connectionState.value = ConnectionState.ConnectedWlan(paired.name, candidateIp, candidatePort)
                } else {
                    val btDevice = findPairedBluetoothDevice(paired)
                    if (btDevice != null) {
                        _connectionState.value = ConnectionState.ConnectedBluetooth(paired.name, btDevice.address)
                    } else {
                        _connectionState.value = ConnectionState.Disconnected
                    }
                }
                delay(4000)
            }
        }
    }

    fun refreshDiscovery() {
        discoverFast(network = null, forceSubnetFallback = true, bypassCooldown = true)
    }

    fun onNetworkChanged(network: Network? = null) {
        discoverFast(network = network, forceSubnetFallback = true, bypassCooldown = false)
    }

    fun onNetworkLost() {
        discoveredWlanIp = null
        runCatching { activeWs?.close(1000, "Network lost") }
        activeWs = null
        _wsLive.value = false
        val paired = pairingStore.getPairedPc()
        _connectionState.value = if (paired == null) {
            ConnectionState.Scanning
        } else {
            val btDevice = findPairedBluetoothDevice(paired)
            if (btDevice != null) {
                ConnectionState.ConnectedBluetooth(paired.name, btDevice.address)
            } else {
                ConnectionState.Disconnected
            }
        }
    }

    private fun discoverFast(
        network: Network?,
        forceSubnetFallback: Boolean,
        bypassCooldown: Boolean
    ) {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            _discoveryError.value = null
            val activeNet = network ?: runCatching {
                (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.activeNetwork
            }.getOrNull()

            val gateways = collectGatewayIps(activeNet)
            val neighbors = readArpNeighbors()
            val udpTargets = linkedSetOf("255.255.255.255").apply {
                getSubnetBroadcast()?.let { add(it) }
                addAll(gateways)
            }

            // 1) Fire UDP :47822 probes immediately
            runCatching {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    val probe = "SLYD_DISCOVER".toByteArray(Charsets.UTF_8)
                    for (host in udpTargets) {
                        runCatching {
                            val pkt = DatagramPacket(probe, probe.size, InetAddress.getByName(host), UDP_DISCOVERY_PORT)
                            sock.send(pkt)
                        }
                    }
                }
            }.onFailure { err ->
                _discoveryError.value = "Discovery probe error: ${err.message}"
            }

            // 2) Probe active gateways & neighbor/ARP entries first with short 180ms timeouts
            val fastCandidates = linkedSetOf<String>().apply {
                addAll(gateways)
                addAll(neighbors)
            }
            if (fastCandidates.isNotEmpty()) {
                val pool = Executors.newFixedThreadPool(fastCandidates.size.coerceAtMost(8))
                for (ip in fastCandidates) {
                    pool.submit { probeHttpPing(ip, HTTP_PORT, timeoutMs = 180) }
                }
                pool.shutdown()
                pool.awaitTermination(240, TimeUnit.MILLISECONDS)
            } else {
                delay(200)
            }

            // 3) Fall back to a single bounded subnet /health check only if PC not yet resolved
            if (forceSubnetFallback && !isTargetResolved()) {
                sweepSubnetHealth(bypassCooldown = bypassCooldown)
            }
        }
    }

    private fun isTargetResolved(): Boolean {
        val paired = pairingStore.getPairedPc()
        if (paired != null) {
            return discoveredEndpoints.containsKey(paired.id) || !discoveredWlanIp.isNullOrBlank()
        }
        return synchronized(nearbyMap) { nearbyMap.isNotEmpty() }
    }

    private fun collectGatewayIps(network: Network?): List<String> {
        val result = linkedSetOf<String>()
        if (network != null) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val lp = runCatching { cm?.getLinkProperties(network) }.getOrNull()
            lp?.routes?.forEach { route ->
                val gw = route.gateway
                if (gw is Inet4Address && !gw.isLoopbackAddress) {
                    gw.hostAddress?.let { result.add(it) }
                }
            }
        }
        getGatewayIp()?.let { result.add(it) }
        return result.toList()
    }

    private fun readArpNeighbors(): List<String> {
        val result = linkedSetOf<String>()
        runCatching {
            val arp = File("/proc/net/arp")
            if (!arp.canRead()) return@runCatching
            arp.bufferedReader().useLines { lines ->
                lines.drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size >= 6) {
                        val ip = cols[0]
                        val flags = cols[2]
                        val mac = cols[3]
                        val iface = cols[5]
                        if (flags != "0x0" &&
                            mac != "00:00:00:00:00:00" &&
                            ip != "0.0.0.0" &&
                            (iface.startsWith("wlan") || iface.startsWith("ap") || iface.startsWith("swlan"))
                        ) {
                            result.add(ip)
                        }
                    }
                }
            }
        }
        return result.toList()
    }

    fun unpairAllDevices() {
        manualDisconnected = false
        disconnectActiveSession()
        pairingStore.unpairAll()
        discoveredEndpoints.clear()
        discoveredWlanIp = null
        _pairedPcs.value = emptyList()
        _activePcId.value = null
        _connectionState.value = ConnectionState.Scanning
    }

    fun cancelActiveTransfer() {
        cancelTransferFlag.set(true)
        Log.d(TAG, "Transfer cancelled by user")
    }

    fun refreshLocalDeviceName() {
        _pairedPcs.value = pairingStore.getPairedPcs()
    }

    private fun startTransferUi(filename: String, direction: String, transportLabel: String) {
        cancelTransferFlag.set(false)
        flashResetJob?.cancel()
        _transferUiState.value = TransferUiState(
            isTransferring = true,
            transferProgress = 0.02f,
            transferSpeedLabel = "0 KB/s",
            transferDirection = direction,
            activeFileName = filename,
            completedFlash = false,
            transportLabel = transportLabel
        )
    }

    private fun finishTransferUiWithMinAnim(
        filename: String,
        direction: String,
        transportLabel: String,
        elapsedMs: Long,
        finalSpeedBps: Long
    ) {
        flashResetJob?.cancel()
        flashResetJob = scope.launch {
            if (elapsedMs < 150L) {
                // Smooth minimum sweep for small/fast files (<1 MB)
                val steps = 9
                for (i in 1..steps) {
                    val p = (i.toFloat() / steps.toFloat()).coerceIn(0f, 1f)
                    _transferUiState.value = TransferUiState(
                        isTransferring = true,
                        transferProgress = p,
                        transferSpeedLabel = if (finalSpeedBps > 0) formatBps(finalSpeedBps) else "Fast",
                        transferDirection = direction,
                        activeFileName = filename,
                        completedFlash = false,
                        transportLabel = transportLabel
                    )
                    delay(48)
                }
            } else {
                _transferUiState.value = _transferUiState.value.copy(
                    isTransferring = true,
                    transferProgress = 1f,
                    transferSpeedLabel = formatBps(finalSpeedBps)
                )
                delay(120)
            }
            _transferUiState.value = TransferUiState(
                isTransferring = false,
                transferProgress = 1f,
                transferSpeedLabel = "Done",
                transferDirection = direction,
                activeFileName = filename,
                completedFlash = true,
                transportLabel = transportLabel
            )
            delay(1200)
            _transferUiState.value = TransferUiState(transportLabel = transportLabel)
        }
    }

    private fun formatBps(bps: Long): String {
        if (bps <= 0L) return "0 KB/s"
        if (bps >= 1024L * 1024L) return String.format("%.1f MB/s", bps / (1024.0 * 1024.0))
        if (bps >= 1024L) return "${bps / 1024L} KB/s"
        return "$bps B/s"
    }

    private fun probeHttpPing(ip: String, port: Int, timeoutMs: Int = 1500) {
        runCatching {
            val conn = openWifiConnection(URL("http://$ip:$port/health")).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                setRequestProperty("Connection", "close")
            }
            if (conn.responseCode == 200) {
                val body = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(body)
                if (json.optBoolean("ok", false)) {
                    val id = json.optString("device_id", json.optString("id", ip))
                    val name = json.optString("device_name", json.optString("name", "Slyd PC"))
                    val p = json.optInt("port", port)
                    recordNearbyPc(id, name, ip, p)
                }
            }
            conn.disconnect()
        }
    }

    private fun getGatewayIp(): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val dhcp = wifi.dhcpInfo ?: return null
        val gw = if (dhcp.gateway != 0) dhcp.gateway else dhcp.serverAddress
        if (gw == 0) return null
        return "${gw and 0xff}.${gw shr 8 and 0xff}.${gw shr 16 and 0xff}.${gw shr 24 and 0xff}"
    }

    private fun getSubnetBroadcast(): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val ipInt = wifi.connectionInfo?.ipAddress ?: return null
        if (ipInt == 0) return null
        return "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.255"
    }

    private fun recordNearbyPc(id: String, name: String, ip: String, port: Int) {
        val selfId = pairingStore.getOrCreateDeviceId()
        if (id == selfId) return
        val key = id.ifBlank { "$ip:$port" }
        val existingEp = discoveredEndpoints[key]
        if (existingEp == null || ipPriority(ip) <= ipPriority(existingEp.first)) {
            discoveredEndpoints[key] = ip to port
        }
        val chosenIp = discoveredEndpoints[key]?.first ?: ip
        val chosenPort = discoveredEndpoints[key]?.second ?: port
        synchronized(nearbyMap) {
            nearbyMap[key] = NearbyPc(key, name.ifBlank { chosenIp }, chosenIp, chosenPort, System.currentTimeMillis())
            _nearbyPcs.value = nearbyMap.values.toList()
        }
        val paired = pairingStore.getPairedPc()
        if (paired != null && paired.id == id) {
            discoveredWlanIp = chosenIp
            discoveredWlanPort = chosenPort
        }
    }

    private fun sweepSubnetHealth(bypassCooldown: Boolean = false) {
        val prefix = getLocalSubnetPrefix() ?: return
        val now = System.currentTimeMillis()
        if (!bypassCooldown && prefix == lastSubnetSweepPrefix && (now - lastSubnetSweepMs) < 10_000L) {
            return
        }
        if (!sweepInProgress.compareAndSet(false, true)) return
        lastSubnetSweepPrefix = prefix
        lastSubnetSweepMs = now
        scope.launch {
            try {
                val pool = Executors.newFixedThreadPool(32)
                for (host in 1..254) {
                    val ip = "$prefix.$host"
                    pool.submit {
                        if (!isTargetResolved()) {
                            probeHttpPing(ip, HTTP_PORT, timeoutMs = 180)
                        }
                    }
                }
                pool.shutdown()
                pool.awaitTermination(1200, TimeUnit.MILLISECONDS)
            } finally {
                sweepInProgress.set(false)
            }
        }
    }

    private fun getLocalSubnetPrefix(): String? {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
        @Suppress("DEPRECATION")
        val ipInt = wifi.connectionInfo?.ipAddress ?: return null
        if (ipInt == 0) return null
        return "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}"
    }

    fun triggerImmediatePoll() {
        scope.launch {
            val paired = pairingStore.getPairedPc() ?: return@launch
            val ep = discoveredEndpoints[paired.id]
            val ip = ep?.first ?: discoveredWlanIp ?: return@launch
            val port = ep?.second ?: discoveredWlanPort
            runCatching { pollPendingFromPc(ip, port, paired.token) }
        }
    }

    fun disconnectActiveSession() {
        manualDisconnected = true
        runCatching { activeWs?.close(1000, "User disconnected") }
        activeWs = null
        _wsLive.value = false
        _connectionState.value = ConnectionState.Disconnected
    }

    fun reconnectActiveSession() {
        manualDisconnected = false
        onNetworkChanged(activeWifiNetwork)
    }

    fun selectActivePc(id: String) {
        manualDisconnected = false
        pairingStore.setActivePcId(id)
        _activePcId.value = pairingStore.getActivePcId()
        _pairedPcs.value = pairingStore.getPairedPcs()
        discoveredWlanIp = null
        runCatching { activeWs?.close(1000, "Switched PC") }
        activeWs = null
        _wsLive.value = false
        scope.launch {
            val paired = pairingStore.getPairedPc() ?: return@launch
            val ep = discoveredEndpoints[paired.id]
            if (ep != null && pingWlan(ep.first, ep.second)) {
                _connectionState.value = ConnectionState.ConnectedWlan(paired.name, ep.first, ep.second)
            } else {
                _connectionState.value = ConnectionState.Disconnected
                onNetworkChanged(activeWifiNetwork)
            }
        }
    }

    fun removePairedPc(id: String) {
        pairingStore.removePairedPc(id)
        _pairedPcs.value = pairingStore.getPairedPcs()
        _activePcId.value = pairingStore.getActivePcId()
        if (_pairedPcs.value.isEmpty()) {
            _connectionState.value = ConnectionState.Scanning
        }
    }

    fun clearExchangeFeed() {
        _exchangeFeed.value = emptyList()
    }

    fun sendPhoneNotification(
        packageName: String,
        appName: String,
        title: String,
        text: String,
        otp: String?,
        postTime: Long
    ) {
        val ws = activeWs ?: return
        val payload = JSONObject().apply {
            put("type", "phone_notification")
            put("packageName", packageName)
            put("appName", appName)
            put("title", title)
            put("text", text)
            if (!otp.isNullOrBlank()) put("otp", otp)
            put("postTime", postTime)
        }.toString()
        ws.send(payload)
    }

    private fun startWebSocketLoop() {
        wsJob = scope.launch {
            var backoffMs = 1000L
            while (isActive) {
                val paired = pairingStore.getPairedPc()
                val ep = paired?.let { discoveredEndpoints[it.id] }
                val ip = ep?.first ?: discoveredWlanIp
                val port = ep?.second ?: discoveredWlanPort

                if (manualDisconnected || paired == null || ip.isNullOrBlank()) {
                    _wsLive.value = false
                    delay(1500)
                    continue
                }

                if (_wsLive.value && activeWs != null) {
                    delay(1000)
                    continue
                }

                val deviceId = pairingStore.getOrCreateDeviceId()
                val wsUrl = "ws://$ip:$port/ws?device_id=$deviceId&token=${paired.token}"
                Log.d(TAG, "Opening WebSocket: $wsUrl")
                val latch = kotlinx.coroutines.CompletableDeferred<Unit>()

                val request = Request.Builder().url(wsUrl).build()
                val socket = wsClient.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        Log.d(TAG, "WS open: ${paired.name} ($ip:$port)")
                        activeWs = webSocket
                        _wsLive.value = true
                        backoffMs = 1000L
                        lastPongMs = System.currentTimeMillis()
                        _connectionState.value = ConnectionState.ConnectedWlan(paired.name, ip, port)
                        heartbeatJob?.cancel()
                        heartbeatJob = scope.launch {
                            while (isActive && activeWs == webSocket && _wsLive.value) {
                                delay(5000L)
                                if (activeWs != webSocket || !_wsLive.value) break
                                val pingSentAt = System.currentTimeMillis()
                                val sent = webSocket.send("""{"type":"ping"}""")
                                if (!sent) {
                                    Log.w(TAG, "WS heartbeat ping send failed, closing")
                                    webSocket.cancel()
                                    break
                                }
                                delay(4000L)
                                if (lastPongMs < pingSentAt) {
                                    Log.w(TAG, "WS heartbeat pong timeout (>4s), closing & reconnecting")
                                    webSocket.cancel()
                                    if (activeWs == webSocket) activeWs = null
                                    _wsLive.value = false
                                    _connectionState.value = ConnectionState.Disconnected
                                    break
                                }
                            }
                        }
                        scope.launch {
                            runCatching { pollPendingFromPc(ip, port, paired.token) }
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        lastPongMs = System.currentTimeMillis()
                        if (text.contains("\"pong\"")) return
                        Log.d(TAG, "WS msg: ${text.take(200)}")
                        scope.launch {
                            handleWsMessage(webSocket, text, ip, port, paired)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        Log.w(TAG, "WS failure: code=${response?.code} err=${t.message}")
                        heartbeatJob?.cancel()
                        if (activeWs == webSocket) activeWs = null
                        _wsLive.value = false
                        _connectionState.value = ConnectionState.Disconnected
                        val code = response?.code
                        if (code == 401 || code == 403) {
                            scope.launch {
                                refreshPairingSync(paired, ip, port)
                            }
                        }
                        latch.complete(Unit)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        Log.d(TAG, "WS closed: code=$code reason=$reason")
                        heartbeatJob?.cancel()
                        if (activeWs == webSocket) activeWs = null
                        _wsLive.value = false
                        _connectionState.value = ConnectionState.Disconnected
                        latch.complete(Unit)
                    }
                })
                activeWs = socket
                latch.await()
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun handleWsMessage(
        ws: WebSocket,
        raw: String,
        ip: String,
        port: Int,
        paired: PairedPc
    ) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val kind = json.optString("type")
        when (kind) {
            "text" -> {
                val id = json.optString("id")
                val text = json.optString("payload", json.optString("text"))
                val textKind = json.optString("kind", if (text.startsWith("http")) "url" else "text")
                if (text.isNotBlank()) {
                    DownloadSaver.copyTextToClipboard(context, text)
                    recordIncoming(IncomingEvent(textKind, text, "WLAN"))
                }
                if (id.isNotBlank()) {
                    sendWsAck(ws, id)
                }
            }
            "file_offer" -> {
                val itemObj = json.optJSONObject("item")
                val id = json.optString("id").ifBlank { itemObj?.optString("id").orEmpty() }
                val filename = json.optString("name")
                    .ifBlank { itemObj?.optString("filename").orEmpty() }
                    .ifBlank { "slyd-file.bin" }
                val expectedSize = json.optLong("size", itemObj?.optLong("size", 0L) ?: 0L)
                if (id.isBlank()) return

                val err = pullFileWithRetries(ip, port, paired, id, filename, expectedSize)
                if (err == null) {
                    sendWsAck(ws, id)
                } else {
                    sendWsNack(ws, id, err)
                }
            }
            "outbox_item" -> {
                val item = json.optJSONObject("item") ?: return
                val id = item.optString("id")
                val itemKind = item.optString("kind", "text")
                if (itemKind == "file") {
                    val filename = item.optString("filename", "slyd-file.bin")
                    val expectedSize = item.optLong("size", 0L)
                    val err = pullFileWithRetries(ip, port, paired, id, filename, expectedSize)
                    if (err == null) {
                        sendWsAck(ws, id)
                    } else {
                        sendWsNack(ws, id, err)
                    }
                } else {
                    val text = item.optString("text")
                    if (text.isNotBlank()) {
                        DownloadSaver.copyTextToClipboard(context, text)
                        recordIncoming(IncomingEvent(itemKind, text, "WLAN"))
                    }
                    sendWsAck(ws, id)
                }
            }
        }
    }

    private fun sendWsAck(ws: WebSocket, id: String) {
        val ack = JSONObject().apply {
            put("type", "ack")
            put("id", id)
            put("ids", org.json.JSONArray(listOf(id)))
        }.toString()
        Log.d(TAG, "Sending WS ack for id=$id")
        ws.send(ack)
    }

    private fun sendWsNack(ws: WebSocket, id: String, reason: String) {
        val nack = JSONObject().apply {
            put("type", "nack")
            put("id", id)
            put("error", reason)
        }.toString()
        Log.w(TAG, "Sending WS nack for id=$id reason=$reason")
        ws.send(nack)
    }

    /**
     * Returns null on verified success, or an error string on failure.
     */
    private fun pullFileWithRetries(
        ip: String,
        port: Int,
        paired: PairedPc,
        id: String,
        filename: String,
        expectedSize: Long
    ): String? {
        if (completedPullIds.contains(id)) {
            Log.d(TAG, "Skipping already-completed pull id=$id")
            return null
        }
        if (!inFlightPullIds.add(id)) {
            Log.d(TAG, "Skipping already-in-flight pull id=$id")
            return "Download already in progress"
        }
        var lastError = "Download failed"
        try {
            var activeToken = paired.token
            val partFile = File(context.cacheDir, "slyd_${id}.part")
            val startedAt = System.currentTimeMillis()
            startTransferUi(filename, direction = "received", transportLabel = "Wi-Fi Direct")

            for (attempt in 0 until 3) {
                if (cancelTransferFlag.get()) {
                    runCatching { if (partFile.exists()) partFile.delete() }
                    _transferUiState.value = TransferUiState()
                    return "Cancelled by user"
                }
                var conn: HttpURLConnection? = null
                try {
                    if (partFile.exists()) partFile.delete()
                    val downloadUrl = "http://$ip:$port/download/$id"
                    Log.d(TAG, "Pulling $downloadUrl attempt=${attempt + 1} expected=$expectedSize tokenLen=${activeToken.length}")
                    conn = openWifiConnection(URL(downloadUrl)).apply {
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 30000
                        setRequestProperty("Authorization", "Bearer $activeToken")
                        setRequestProperty("Connection", "close")
                    }
                    val code = conn.responseCode
                    Log.d(TAG, "GET $downloadUrl -> HTTP $code (contentLength=${conn.contentLengthLong})")
                    if (code == 401 || code == 403) {
                        conn.disconnect()
                        val refreshed = refreshPairingSync(paired, ip, port)
                        if (refreshed != null) {
                            activeToken = refreshed.token
                            continue
                        }
                        _transferUiState.value = TransferUiState()
                        return "Auth rejected (HTTP $code)"
                    }
                    if (code == 404 || code == 410) {
                        conn.disconnect()
                        _transferUiState.value = TransferUiState()
                        return "Transfer unavailable (HTTP $code)"
                    }
                    if (code != 200) {
                        lastError = "HTTP $code"
                        conn.disconnect()
                        continue
                    }

                    val totalBytes = conn.contentLengthLong.takeIf { it > 0 } ?: expectedSize
                    val buf = ByteArray(64 * 1024)
                    var received = 0L
                    var lastSampleTime = System.currentTimeMillis()
                    var lastSampleBytes = 0L
                    var smoothedBps = 0L

                    partFile.outputStream().use { out ->
                        conn.inputStream.use { input ->
                            while (true) {
                                if (cancelTransferFlag.get()) {
                                    throw InterruptedException("Cancelled")
                                }
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                val dtMs = now - lastSampleTime
                                if (dtMs >= 250) {
                                    val delta = received - lastSampleBytes
                                    val totalDt = (now - startedAt).coerceAtLeast(1L)
                                    val windowBps = (delta * 1000L) / dtMs
                                    smoothedBps = if (windowBps > 0L) windowBps else ((received * 1000L) / totalDt)
                                    lastSampleTime = now
                                    lastSampleBytes = received
                                    val pct = if (totalBytes > 0) ((received * 100) / totalBytes).toInt().coerceIn(0, 100) else 50
                                    _transferProgress.value = TransferProgress(true, pct, smoothedBps, "WLAN")
                                    _transferUiState.value = TransferUiState(
                                        isTransferring = true,
                                        transferProgress = (pct / 100f).coerceIn(0f, 1f),
                                        transferSpeedLabel = formatBps(smoothedBps),
                                        transferDirection = "received",
                                        activeFileName = filename,
                                        completedFlash = false,
                                        transportLabel = "Wi-Fi Direct"
                                    )
                                }
                            }
                        }
                        out.flush()
                    }
                    conn.disconnect()

                    if (totalBytes > 0L && received < totalBytes) {
                        error("Incomplete download for $filename: received $received of $totalBytes bytes")
                    }
                    if (!partFile.exists() || partFile.length() != received) {
                        error("Temp part file mismatch for $filename: disk=${partFile.length()} received=$received")
                    }

                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                    val finalSpeed = if (smoothedBps > 0L) smoothedBps else ((received * 1000L) / elapsed)
                    _transferProgress.value = TransferProgress(false, 100, finalSpeed, "WLAN")
                    Log.d(TAG, "Pulled $filename ($received bytes in ${elapsed}ms), finalizing…")

                    val saved = DownloadSaver.finalizePartFile(context, partFile, filename)
                    Log.d(TAG, "Saved $filename -> ${saved.displayPath} (uri=${saved.contentUri}, bytes=$received)")
                    completedPullIds.add(id)
                    recordIncoming(
                        IncomingEvent(
                            kind = "file",
                            label = saved.displayPath,
                            transport = "WLAN",
                            fileUri = saved.contentUri,
                            mimeType = saved.mimeType,
                            sizeBytes = received
                        )
                    )
                    finishTransferUiWithMinAnim(filename, "received", "Wi-Fi Direct", elapsed, finalSpeed)
                    return null
                } catch (err: Throwable) {
                    lastError = err.message ?: err.javaClass.simpleName
                    Log.e(TAG, "Pull error for http://$ip:$port/download/$id attempt=${attempt + 1}: ${err.javaClass.simpleName}: ${err.message}", err)
                    runCatching { conn?.disconnect() }
                    runCatching { if (partFile.exists()) partFile.delete() }
                    _transferProgress.value = TransferProgress(false, 0, 0L, "WLAN")
                    if (cancelTransferFlag.get()) {
                        _transferUiState.value = TransferUiState()
                        return "Cancelled by user"
                    }
                    if (attempt < 2) {
                        Thread.sleep(400L * (attempt + 1))
                    }
                }
            }
            _transferUiState.value = TransferUiState()
            return lastError
        } finally {
            inFlightPullIds.remove(id)
        }
    }

    private fun startOutboxPoller() {
        pollJob = scope.launch {
            while (isActive) {
                if (!_wsLive.value) {
                    val paired = pairingStore.getPairedPc()
                    val ep = paired?.let { discoveredEndpoints[it.id] }
                    val ip = ep?.first ?: discoveredWlanIp
                    val port = ep?.second ?: discoveredWlanPort
                    if (paired != null && !ip.isNullOrBlank()) {
                        runCatching { pollPendingFromPc(ip, port, paired.token) }
                    }
                }
                delay(650)
            }
        }
    }

    private fun pollPendingFromPc(ip: String, port: Int, token: String, allowRefresh: Boolean = true) {
        val deviceId = pairingStore.getOrCreateDeviceId()
        val url = URL("http://$ip:$port/pending?device_id=$deviceId&port=$HTTP_PORT")
        val conn = openWifiConnection(url).apply {
            requestMethod = "GET"
            connectTimeout = 1500
            readTimeout = 3000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Connection", "close")
        }
        val code = conn.responseCode
        if ((code == 401 || code == 403) && allowRefresh) {
            conn.disconnect()
            val paired = pairingStore.getPairedPc() ?: return
            val refreshed = refreshPairingSync(paired, ip, port) ?: return
            pollPendingFromPc(ip, port, refreshed.token, allowRefresh = false)
            return
        }
        val body = if (code == 200) conn.inputStream.bufferedReader().readText() else ""
        conn.disconnect()
        if (code != 200 || body.isBlank()) return

        val json = JSONObject(body)
        val items = json.optJSONArray("items") ?: return
        if (items.length() == 0) return

        val paired = pairingStore.getPairedPc()
        val ackIds = mutableListOf<String>()
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val id = item.optString("id")
            val kind = item.optString("kind", "text")
            if (kind == "file") {
                val filename = item.optString("filename", "slyd-file.bin")
                val expectedSize = item.optLong("size", 0L)
                if (paired != null && pullFileWithRetries(ip, port, paired, id, filename, expectedSize) == null) {
                    ackIds.add(id)
                }
            } else {
                val text = item.optString("text")
                if (text.isNotBlank()) {
                    DownloadSaver.copyTextToClipboard(context, text)
                    recordIncoming(IncomingEvent(kind, text, "WLAN"))
                }
                ackIds.add(id)
            }
        }

        if (ackIds.isNotEmpty()) {
            val ackJson = JSONObject().apply {
                put("ids", org.json.JSONArray(ackIds))
            }.toString()
            val ackConn = openWifiConnection(URL("http://$ip:$port/pending/ack")).apply {
                requestMethod = "POST"
                connectTimeout = 1500
                readTimeout = 1500
                doOutput = true
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connection", "close")
            }
            ackConn.outputStream.use { it.write(ackJson.toByteArray(Charsets.UTF_8)) }
            ackConn.responseCode
            ackConn.disconnect()
        }
    }

    private fun pingWlan(ip: String, port: Int): Boolean {
        return runCatching {
            val conn = openWifiConnection(URL("http://$ip:$port/health")).apply {
                connectTimeout = 1000
                readTimeout = 1000
                requestMethod = "GET"
                setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            conn.disconnect()
            code == 200
        }.getOrDefault(false)
    }

    private fun startUdpDiscovery() {
        // Listen for Windows UDP beacons
        scope.launch {
            runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 3000
                    bind(java.net.InetSocketAddress(UDP_DISCOVERY_PORT))
                }.use { sock ->
                    Log.d(TAG, "UDP discovery listener bound on 0.0.0.0:$UDP_DISCOVERY_PORT (SO_BROADCAST=true)")
                    val buf = ByteArray(2048)
                    while (isActive) {
                        try {
                            val pkt = DatagramPacket(buf, buf.size)
                            sock.receive(pkt)
                            val json = JSONObject(String(pkt.data, 0, pkt.length, Charsets.UTF_8))
                            val isSlyd = json.optString("app").equals("slyd", ignoreCase = true) ||
                                json.optString("service") == "_slyd._tcp.local"
                            if (isSlyd) {
                                val id = json.optString("device_id", json.optString("id"))
                                val name = json.optString("device_name", json.optString("name", "Slyd PC"))
                                val port = json.optInt("port", HTTP_PORT)
                                val ip = pkt.address.hostAddress ?: continue
                                Log.d(TAG, "UDP beacon: $name @ $ip:$port (id=$id)")
                                recordNearbyPc(id, name, ip, port)
                            }
                        } catch (_: java.net.SocketTimeoutException) {
                            // Event-driven discovery handles active probing
                        }
                    }
                }
            }.onFailure { err ->
                _discoveryError.value = "UDP discovery listener failed: ${err.message}"
            }
        }
    }

    private fun startNsdDiscovery() {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = info.host?.hostAddress ?: return
                        val name = info.serviceName.ifBlank { host }
                        recordNearbyPc(name, name, host, info.port)
                    }
                })
            }
        }
        nsdDiscoveryListener = listener
        runCatching {
            nsd.discoverServices("_slyd._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    suspend fun retryConnectOrPing(pcId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val paired = pairingStore.getPairedPcs().firstOrNull { it.id == pcId }
            ?: return@withContext Result.failure(IllegalStateException("Device not paired"))
        val ep = discoveredEndpoints[pcId]
        val candidateIp = ep?.first ?: discoveredWlanIp
        val candidatePort = ep?.second ?: discoveredWlanPort
        if (!candidateIp.isNullOrBlank()) {
            Log.d(TAG, "Retry: pinging http://$candidateIp:$candidatePort/health")
            if (pingWlan(candidateIp, candidatePort)) {
                manualDisconnected = false
                pairingStore.setActivePcId(pcId)
                _activePcId.value = pcId
                _connectionState.value = ConnectionState.ConnectedWlan(paired.name, candidateIp, candidatePort)
                return@withContext Result.success(true)
            }
        }
        manualDisconnected = false
        onNetworkChanged(activeWifiNetwork)
        Result.success(false)
    }

    suspend fun pairWithPc(hostIp: String, port: Int, pin: String): Result<PairedPc> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanIp = hostIp.trim()
            Log.d(TAG, "pairWithPc: checking http://$cleanIp:$port/health first")
            val healthOk = runCatching {
                val hConn = openWifiConnection(URL("http://$cleanIp:$port/health")).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                    setRequestProperty("Connection", "close")
                }
                val hCode = hConn.responseCode
                hConn.disconnect()
                Log.d(TAG, "pairWithPc: /health HTTP $hCode for $cleanIp:$port")
                hCode == 200
            }.getOrElse { err ->
                Log.e(TAG, "pairWithPc: /health failed for $cleanIp:$port -> ${err.message}")
                false
            }
            if (!healthOk) {
                error("Cannot reach PC at $cleanIp:$port — check Wi-Fi/Hotspot or Windows Firewall port $port")
            }

            val payload = JSONObject().apply {
                put("deviceId", pairingStore.getOrCreateDeviceId())
                put("deviceName", pairingStore.getLocalDeviceName())
                put("pin", pin.trim())
                put("port", HTTP_PORT)
            }.toString()

            val conn = openWifiConnection(URL("http://$cleanIp:$port/pair")).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connection", "close")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            Log.d(TAG, "pairWithPc: /pair HTTP $code body=${body.take(180)}")

            val json = JSONObject(body)
            if (code !in 200..299 || !json.optBoolean("ok", false)) {
                error(json.optString("error", "Pairing rejected ($code)"))
            }

            val pc = PairedPc(
                id = json.getString("deviceId"),
                name = json.getString("deviceName"),
                token = json.getString("token"),
                btAddress = findPairedBluetoothAddressByName(json.getString("deviceName")),
                pin = pin.trim()
            )
            // Overwrite any stale cached IP for this PC
            manualDisconnected = false
            discoveredEndpoints[pc.id] = cleanIp to port
            pairingStore.savePairedPc(pc)
            _pairedPcs.value = pairingStore.getPairedPcs()
            _activePcId.value = pc.id
            discoveredWlanIp = cleanIp
            discoveredWlanPort = port
            _connectionState.value = ConnectionState.ConnectedWlan(pc.name, cleanIp, port)
            pc
        }
    }

    private fun refreshPairingSync(paired: PairedPc, ip: String, port: Int): PairedPc? {
        val savedPin = paired.pin?.takeIf { it.isNotBlank() } ?: return null
        return runCatching {
            val payload = JSONObject().apply {
                put("deviceId", pairingStore.getOrCreateDeviceId())
                put("deviceName", pairingStore.getLocalDeviceName())
                put("pin", savedPin)
                put("port", HTTP_PORT)
            }.toString()

            val conn = openWifiConnection(URL("http://$ip:$port/pair")).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 2500
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connection", "close")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) return@runCatching null

            val json = JSONObject(body)
            if (!json.optBoolean("ok", false)) return@runCatching null

            val updated = paired.copy(
                id = json.optString("deviceId", paired.id),
                name = json.optString("deviceName", paired.name),
                token = json.getString("token"),
                lastSeenMs = System.currentTimeMillis(),
                pin = savedPin
            )
            pairingStore.savePairedPc(updated)
            _pairedPcs.value = pairingStore.getPairedPcs()
            updated
        }.getOrNull()
    }

    suspend fun sendText(text: String): Result<String> = withContext(Dispatchers.IO) {
        val paired = pairingStore.getPairedPc() ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val kind = if (text.startsWith("http://") || text.startsWith("https://")) "url" else "text"
        val itemId = "tx-${System.currentTimeMillis()}"
        addOutgoingExchange(itemId, paired.name, kind, text, "WLAN", text.toByteArray().size.toLong())

        val ep = discoveredEndpoints[paired.id]
        val wlanIp = ep?.first ?: discoveredWlanIp
        val wlanPort = ep?.second ?: discoveredWlanPort
        if (!wlanIp.isNullOrBlank()) {
            val wlanRes = runCatching {
                val payload = JSONObject().apply {
                    put("text", text)
                    put("kind", kind)
                }.toString()
                var activeToken = paired.token
                var code = postTextOnce(wlanIp, wlanPort, activeToken, payload)
                if (code == 401 || code == 403) {
                    val refreshed = refreshPairingSync(paired, wlanIp, wlanPort)
                    if (refreshed != null) {
                        activeToken = refreshed.token
                        code = postTextOnce(wlanIp, wlanPort, activeToken, payload)
                    }
                }
                if (code !in 200..299) error("HTTP $code")
                markOutgoingDelivered(itemId, "WLAN")
                "WLAN"
            }
            if (wlanRes.isSuccess) return@withContext wlanRes
        }

        val btDevice = findPairedBluetoothDevice(paired)
            ?: return@withContext Result.failure(IllegalStateException("WLAN unreachable and no paired Bluetooth PC found"))
        sendTextOverBluetooth(btDevice, paired.token, kind, text).map {
            markOutgoingDelivered(itemId, "Bluetooth")
            "Bluetooth"
        }
    }

    suspend fun sendFile(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        val paired = pairingStore.getPairedPc() ?: return@withContext Result.failure(IllegalStateException("Not paired"))
        val (filename, size) = queryFileMeta(uri)
        val itemId = "tx-${System.currentTimeMillis()}"
        addOutgoingExchange(itemId, paired.name, "file", filename, "WLAN", size, uri)

        val ep = discoveredEndpoints[paired.id]
        val wlanIp = ep?.first ?: discoveredWlanIp
        val wlanPort = ep?.second ?: discoveredWlanPort
        if (!wlanIp.isNullOrBlank()) {
            val wlanRes = runCatching {
                var activeToken = paired.token
                var code = uploadFileOnce(wlanIp, wlanPort, activeToken, uri, filename, size)
                if (code == 401 || code == 403) {
                    val refreshed = refreshPairingSync(paired, wlanIp, wlanPort)
                    if (refreshed != null) {
                        activeToken = refreshed.token
                        code = uploadFileOnce(wlanIp, wlanPort, activeToken, uri, filename, size)
                    }
                }
                if (code !in 200..299) error("HTTP $code")
                markOutgoingDelivered(itemId, "WLAN")
                "WLAN"
            }
            if (wlanRes.isSuccess) return@withContext wlanRes
        }

        val btDevice = findPairedBluetoothDevice(paired)
            ?: return@withContext Result.failure(IllegalStateException("WLAN unreachable and no paired Bluetooth PC found"))
        sendFileOverBluetooth(btDevice, paired.token, uri, filename, size).map {
            markOutgoingDelivered(itemId, "Bluetooth")
            "Bluetooth"
        }
    }

    private fun postTextOnce(ip: String, port: Int, token: String, payload: String): Int {
        val conn = openWifiConnection(URL("http://$ip:$port/send-text")).apply {
            requestMethod = "POST"
            connectTimeout = 2500
            readTimeout = 4000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Connection", "close")
        }
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        conn.disconnect()
        return code
    }

    private fun uploadFileOnce(
        ip: String,
        port: Int,
        token: String,
        uri: Uri,
        filename: String,
        size: Long
    ): Int {
        val encodedName = java.net.URLEncoder.encode(filename, "UTF-8")
        val conn = openWifiConnection(URL("http://$ip:$port/upload?filename=$encodedName")).apply {
            requestMethod = "POST"
            connectTimeout = 3000
            readTimeout = 30000
            doOutput = true
            if (size > 0) {
                setFixedLengthStreamingMode(size)
            } else {
                setChunkedStreamingMode(1024 * 1024)
            }
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/octet-stream")
            setRequestProperty("X-Filename", filename)
            setRequestProperty("Connection", "close")
        }

        val startedAt = System.currentTimeMillis()
        startTransferUi(filename, direction = "sent", transportLabel = "Wi-Fi Direct")
        Log.d(TAG, "Uploading $filename ($size bytes) to $ip:$port")

        conn.outputStream.use { out ->
            val buf = ByteArray(1024 * 1024)
            var sent = 0L
            var lastSampleTime = System.currentTimeMillis()
            var lastSampleBytes = 0L
            var smoothedBps = 0L

            context.contentResolver.openInputStream(uri)?.use { input ->
                while (true) {
                    if (cancelTransferFlag.get()) {
                        conn.disconnect()
                        _transferUiState.value = TransferUiState()
                        error("Transfer cancelled")
                    }
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    sent += n
                    val now = System.currentTimeMillis()
                    val dtMs = now - lastSampleTime
                    if (dtMs >= 250) {
                        val delta = sent - lastSampleBytes
                        val totalDt = (now - startedAt).coerceAtLeast(1L)
                        val windowBps = (delta * 1000L) / dtMs
                        smoothedBps = if (windowBps > 0L) windowBps else ((sent * 1000L) / totalDt)
                        lastSampleTime = now
                        lastSampleBytes = sent
                        val pct = if (size > 0) ((sent * 100) / size).toInt().coerceIn(0, 100) else 50
                        _transferProgress.value = TransferProgress(true, pct, smoothedBps, "WLAN")
                        _transferUiState.value = TransferUiState(
                            isTransferring = true,
                            transferProgress = (pct / 100f).coerceIn(0f, 1f),
                            transferSpeedLabel = formatBps(smoothedBps),
                            transferDirection = "sent",
                            activeFileName = filename,
                            completedFlash = false,
                            transportLabel = "Wi-Fi Direct"
                        )
                    }
                }
            } ?: error("Cannot open selected file")
            out.flush()
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val finalSpeed = if (smoothedBps > 0L) smoothedBps else ((sent * 1000L) / elapsed)
            _transferProgress.value = TransferProgress(false, 100, finalSpeed, "WLAN")
            finishTransferUiWithMinAnim(filename, "sent", "Wi-Fi Direct", elapsed, finalSpeed)
        }

        val code = conn.responseCode
        Log.d(TAG, "Upload response HTTP $code for $filename")
        conn.disconnect()
        return code
    }

    private fun queryFileMeta(uri: Uri): Pair<String, Long> {
        var name = "shared-file.bin"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }

    @SuppressLint("MissingPermission")
    private fun findPairedBluetoothDevice(paired: PairedPc): BluetoothDevice? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) return null
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return null
        return bonded.firstOrNull {
            (!paired.btAddress.isNullOrBlank() && it.address.equals(paired.btAddress, ignoreCase = true)) ||
                it.name?.equals(paired.name, ignoreCase = true) == true
        }
    }

    @SuppressLint("MissingPermission")
    private fun findPairedBluetoothAddressByName(name: String): String? {
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return null
        return bonded.firstOrNull { it.name?.equals(name, ignoreCase = true) == true }?.address
    }

    @SuppressLint("MissingPermission")
    private fun sendTextOverBluetooth(
        device: BluetoothDevice,
        token: String,
        kind: String,
        text: String
    ): Result<Unit> = runCatching {
        device.createRfcommSocketToServiceRecord(SLYD_SPP_UUID).use { sock ->
            sock.connect()
            val header = JSONObject().apply {
                put("op", "text")
                put("token", token)
                put("kind", kind)
                put("text", text)
            }.toString() + "\n"
            sock.outputStream.write(header.toByteArray(Charsets.UTF_8))
            sock.outputStream.flush()
            val resp = BufferedReader(InputStreamReader(sock.inputStream)).readLine().orEmpty()
            if (!resp.contains("\"ok\":true")) error("Bluetooth transfer rejected")
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendFileOverBluetooth(
        device: BluetoothDevice,
        token: String,
        uri: Uri,
        filename: String,
        size: Long
    ): Result<Unit> = runCatching {
        val actualSize = if (size > 0) size else {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().size.toLong() } ?: 0L
        }
        device.createRfcommSocketToServiceRecord(SLYD_SPP_UUID).use { sock ->
            sock.connect()
            val header = JSONObject().apply {
                put("op", "file")
                put("token", token)
                put("filename", filename)
                put("size", actualSize)
            }.toString() + "\n"
            sock.outputStream.write(header.toByteArray(Charsets.UTF_8))
            val buf = ByteArray(16 * 1024)
            var sent = 0L
            var lastSampleTime = System.currentTimeMillis()
            var lastSampleBytes = 0L
            var smoothedBps = 0L

            context.contentResolver.openInputStream(uri)?.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    sock.outputStream.write(buf, 0, n)
                    sent += n
                    val now = System.currentTimeMillis()
                    val dtMs = now - lastSampleTime
                    if (dtMs >= 100) {
                        val instantBps = ((sent - lastSampleBytes) * 1000L) / dtMs
                        smoothedBps = if (smoothedBps == 0L) instantBps else (smoothedBps * 4 + instantBps * 6) / 10
                        lastSampleTime = now
                        lastSampleBytes = sent
                        val pct = if (actualSize > 0) ((sent * 100) / actualSize).toInt().coerceIn(0, 100) else 50
                        _transferProgress.value = TransferProgress(true, pct, smoothedBps, "Bluetooth")
                    }
                }
            } ?: error("Cannot open file")
            sock.outputStream.flush()
            _transferProgress.value = TransferProgress(false, 100, 0L, "Bluetooth")
            val resp = BufferedReader(InputStreamReader(sock.inputStream)).readLine().orEmpty()
            if (!resp.contains("\"ok\":true")) error("Bluetooth file transfer rejected")
        }
    }

    private fun addOutgoingExchange(
        id: String,
        targetName: String,
        kind: String,
        label: String,
        transport: String,
        sizeBytes: Long?,
        fileUri: Uri? = null
    ) {
        val item = ExchangeItem(
            id = id,
            direction = "To $targetName",
            kind = kind,
            label = label,
            transport = transport,
            status = "Queued…",
            sizeBytes = sizeBytes,
            fileUri = fileUri
        )
        _exchangeFeed.value = (listOf(item) + _exchangeFeed.value).take(40)
    }

    private fun markOutgoingDelivered(id: String, transport: String) {
        _exchangeFeed.value = _exchangeFeed.value.map {
            if (it.id == id) it.copy(status = "Delivered", transport = transport) else it
        }
    }

    private fun recordIncoming(evt: IncomingEvent) {
        val fromName = pairingStore.getPairedPc()?.name ?: "PC"
        val exchange = ExchangeItem(
            id = "rx-${System.currentTimeMillis()}-${evt.label.hashCode()}",
            direction = "From $fromName",
            kind = evt.kind,
            label = evt.label,
            transport = evt.transport,
            status = "Received",
            sizeBytes = evt.sizeBytes,
            fileUri = evt.fileUri,
            mimeType = evt.mimeType
        )
        _exchangeFeed.value = (listOf(exchange) + _exchangeFeed.value).take(40)
        _incomingHistory.value = (listOf(evt) + _incomingHistory.value).take(30)
        _incomingEvents.tryEmit(evt)
        if (!SlydApp.instance.isForegroundUiVisible) {
            SlydConnectionService.postTransferNotification(context, evt)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothServer() {
        scope.launch {
            val adapter: BluetoothAdapter =
                (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return@launch
            if (!adapter.isEnabled) return@launch
            runCatching {
                val srv = adapter.listenUsingRfcommWithServiceRecord("Slyd Transfer", SLYD_SPP_UUID)
                btServerSocket = srv
                while (isActive) {
                    val sock: BluetoothSocket = srv.accept()
                    scope.launch {
                        runCatching { handleIncomingBt(sock) }
                    }
                }
            }
        }
    }

    private fun handleIncomingBt(socket: BluetoothSocket) {
        socket.use { s ->
            val input = s.inputStream
            val lineBuf = StringBuilder()
            while (true) {
                val b = input.read()
                if (b == -1 || b == '\n'.code) break
                lineBuf.append(b.toChar())
            }
            val hdr = JSONObject(lineBuf.toString())
            val paired = pairingStore.getPairedPc()
            if (paired == null || hdr.optString("token") != paired.token) {
                s.outputStream.write("""{"ok":false}""".toByteArray() + '\n'.code.toByte())
                return
            }

            when (hdr.optString("op")) {
                "text" -> {
                    val text = hdr.optString("text")
                    val kind = hdr.optString("kind", "text")
                    DownloadSaver.copyTextToClipboard(context, text)
                    recordIncoming(IncomingEvent(kind, text, "Bluetooth"))
                    s.outputStream.write("""{"ok":true}""".toByteArray() + '\n'.code.toByte())
                }
                "file" -> {
                    val filename = hdr.optString("filename", "slyd-bt.bin")
                    val size = hdr.optLong("size", 0L)
                    val saved = DownloadSaver.saveIncomingFile(context, filename) { dest ->
                        DownloadSaver.copyLimited(input, dest, size)
                    }
                    recordIncoming(IncomingEvent("file", saved.displayPath, "Bluetooth", saved.contentUri, saved.mimeType))
                    s.outputStream.write("""{"ok":true}""".toByteArray() + '\n'.code.toByte())
                }
            }
            s.outputStream.flush()
        }
    }
}
