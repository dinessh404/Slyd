package com.slyd.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SlydConnectionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)

        val notif = buildForegroundNotification("SLYD · Connecting…")
        startForegroundSafely(notif)

        val transport = SlydApp.instance.transport
        transport.start()

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val initialWifi = findActiveWifiNetwork(cm)
        transport.setWifiNetwork(initialWifi)
        transport.onNetworkChanged(initialWifi)

        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                transport.setWifiNetwork(network)
                transport.onNetworkChanged(network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                transport.setWifiNetwork(network)
                transport.onNetworkChanged(network)
            }

            override fun onLost(network: Network) {
                transport.setWifiNetwork(findActiveWifiNetwork(cm))
                transport.onNetworkLost()
            }
        }
        networkCallback = cb
        runCatching { cm?.registerNetworkCallback(req, cb) }

        stateJob = scope.launch {
            transport.connectionState.collect { state ->
                val text = when (state) {
                    is ConnectionState.ConnectedWlan -> "SLYD · Connected to ${state.pcName}"
                    is ConnectionState.ConnectedBluetooth -> "SLYD · Connected to ${state.pcName} (BT)"
                    is ConnectionState.Scanning -> "SLYD · Finding PC…"
                    is ConnectionState.Disconnected -> "SLYD · Offline"
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(FG_NOTIFICATION_ID, buildForegroundNotification(text))
            }
        }
    }

    private fun startForegroundSafely(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                startForeground(
                    FG_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } catch (_: SecurityException) {
                startForeground(
                    FG_NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FG_NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(FG_NOTIFICATION_ID, notif)
        }
    }

    private fun findActiveWifiNetwork(cm: ConnectivityManager?): Network? {
        if (cm == null) return null
        val active = cm.activeNetwork
        if (active != null) {
            val caps = cm.getNetworkCapabilities(active)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                return active
            }
        }
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        }
        stateJob?.cancel()
        scope.cancel()
        SlydApp.instance.transport.stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildForegroundNotification(statusTitle: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_transfer_nodes)
            .setContentTitle(statusTitle)
            .setContentText("Local Wi-Fi link active")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_SYNC = "slyd_sync_fg"
        private const val CHANNEL_TRANSFERS = "slyd_transfers"
        private const val FG_NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, SlydConnectionService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val syncChannel = NotificationChannel(
                CHANNEL_SYNC,
                "SLYD Background Link",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            val transferChannel = NotificationChannel(
                CHANNEL_TRANSFERS,
                "SLYD Transfers",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(syncChannel)
            nm.createNotificationChannel(transferChannel)
        }

        fun postTransferNotification(context: Context, evt: IncomingEvent) {
            ensureChannels(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notifId = (System.currentTimeMillis() % 100_000).toInt() + 2000

            val builder = NotificationCompat.Builder(context, CHANNEL_TRANSFERS)
                .setSmallIcon(R.drawable.ic_transfer_nodes)
                .setContentTitle(if (evt.kind == "file") "File received from PC" else "Received from PC")
                .setContentText(evt.label)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

            val copyIntent = Intent(context, SlydActionReceiver::class.java).apply {
                action = SlydActionReceiver.ACTION_COPY
                putExtra(SlydActionReceiver.EXTRA_TEXT, evt.label)
            }
            val copyPi = PendingIntent.getBroadcast(
                context,
                notifId,
                copyIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, "Copy", copyPi)

            if (evt.kind == "file" && evt.fileUri != null) {
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(evt.fileUri, evt.mimeType ?: "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val openPi = PendingIntent.getActivity(
                    context,
                    notifId + 1,
                    Intent.createChooser(viewIntent, "Open file"),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(0, "Open", openPi)
                builder.setContentIntent(openPi)
            } else {
                val appPi = PendingIntent.getActivity(
                    context,
                    notifId + 1,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.setContentIntent(appPi)
            }

            nm.notify(notifId, builder.build())
        }
    }
}
