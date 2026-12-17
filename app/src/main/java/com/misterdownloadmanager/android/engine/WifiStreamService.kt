package com.misterdownloadmanager.android.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.misterdownloadmanager.android.MainActivity
import com.misterdownloadmanager.android.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

data class WifiStreamState(
    val isRunning: Boolean = false,
    val title: String = "",
    val hostIp: String? = null,
    val port: Int = 8080,
    val streamUrl: String? = null,
    val wifiConnected: Boolean = true,
    val ipChangedNotice: Boolean = false,
    val oledPowerSaveActive: Boolean = false,
    val errorMessage: String? = null,
)

class WifiStreamService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var idleWatchdogJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        registerNetworkMonitor()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopStreamingAndSelf()
            return START_NOT_STICKY
        }

        val target = pendingTarget
        if (target == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel(this)
        val notification = buildNotification(target.title, _state.value.streamUrl)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                },
            )
        } catch (e: Throwable) {
            VdmLogger.error(applicationContext, "STREAM", "Unable to start foreground Wi-Fi stream service", e)
            _state.update { it.copy(isRunning = false, errorMessage = e.localizedMessage) }
            stopSelf()
            return START_NOT_STICKY
        }

        acquireLocks()
        startOrRestartServer(target)
        startIdleWatchdog()
        return START_NOT_STICKY
    }

    private fun startOrRestartServer(target: WifiStreamTarget) {
        activeServer?.stop()
        val core = DownloadManagerCore.getInstance(applicationContext)
        lastActivityRealtimeMs = SystemClock.elapsedRealtime()

        val server = WifiStreamServer(
            context = applicationContext,
            target = target,
            downloadLookup = { id -> core.repository.dao.getById(id) },
            onFirstVideoByteServed = {
                _state.update { it.copy(oledPowerSaveActive = true) }
            },
            onActivity = {
                lastActivityRealtimeMs = SystemClock.elapsedRealtime()
            },
        )
        activeServer = server

        val boundPort = runCatching { server.start(8080) }.getOrElse { err ->
            VdmLogger.error(applicationContext, "STREAM", "HTTP stream server failed to bind", err)
            _state.update { it.copy(isRunning = false, errorMessage = err.localizedMessage) }
            stopSelf()
            return
        }

        val ip = detectLanIpv4()
        val url = ip?.let { server.buildStreamUrl(it) }
        initialIp = ip

        _state.value = WifiStreamState(
            isRunning = true,
            title = target.title,
            hostIp = ip,
            port = boundPort,
            streamUrl = url,
            wifiConnected = ip != null,
            ipChangedNotice = false,
            oledPowerSaveActive = false,
            errorMessage = null,
        )
        updateNotification(target.title, url)
    }

    private fun startIdleWatchdog() {
        idleWatchdogJob?.cancel()
        idleWatchdogJob = scope.launch {
            while (isActive) {
                delay(15_000L)
                val idleMs = SystemClock.elapsedRealtime() - lastActivityRealtimeMs
                if (idleMs >= IDLE_TIMEOUT_MS) {
                    VdmLogger.info(applicationContext, "STREAM", "Stopping Wi-Fi stream server after 10m idle timeout")
                    stopStreamingAndSelf()
                    break
                }
            }
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refreshNetworkIp()
            override fun onLost(network: Network) = refreshNetworkIp()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                refreshNetworkIp()
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun refreshNetworkIp() {
        val server = activeServer ?: return
        val newIp = detectLanIpv4()
        val prevIp = _state.value.hostIp
        val ipChanged = initialIp != null && newIp != null && newIp != initialIp
        val url = newIp?.let { server.buildStreamUrl(it) }
        _state.update {
            it.copy(
                hostIp = newIp,
                streamUrl = url,
                wifiConnected = newIp != null,
                ipChangedNotice = ipChanged,
            )
        }
        if (newIp != prevIp) {
            updateNotification(_state.value.title, url)
        }
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vdm:wifi_stream")?.apply {
                setReferenceCounted(false)
                acquire(2 * 60 * 60_000L)
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            @Suppress("DEPRECATION")
            wifiLock = wm?.createWifiLock(mode, "vdm:wifi_stream")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
    }

    private fun stopStreamingAndSelf() {
        idleWatchdogJob?.cancel()
        activeServer?.stop()
        activeServer = null
        pendingTarget = null
        initialIp = null
        releaseLocks()
        _state.value = WifiStreamState(isRunning = false)
        stopSelf()
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        idleWatchdogJob?.cancel()
        activeServer?.stop()
        activeServer = null
        releaseLocks()
        _state.value = WifiStreamState(isRunning = false)
        scope.cancel()
        super.onDestroy()
    }

    private fun updateNotification(title: String, url: String?) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIF_ID, buildNotification(title, url)) }
    }

    private fun buildNotification(title: String, url: String?): Notification {
        val stopIntent = Intent(this, WifiStreamService::class.java).setAction(ACTION_STOP)
        val stopPending = PendingIntent.getService(
            this,
            88,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openPending = PendingIntent.getActivity(
            this,
            89,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val body = url ?: getString(R.string.stream_notif_starting)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(getString(R.string.stream_notif_title, title))
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.stream_stop), stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "wifi_stream"
        private const val NOTIF_ID = 4091
        private const val ACTION_STOP = "com.misterdownloadmanager.android.STOP_WIFI_STREAM"
        private const val IDLE_TIMEOUT_MS = 10 * 60_000L

        @Volatile
        private var pendingTarget: WifiStreamTarget? = null

        @Volatile
        private var activeServer: WifiStreamServer? = null

        @Volatile
        private var initialIp: String? = null

        @Volatile
        private var lastActivityRealtimeMs: Long = 0L

        private val _state = MutableStateFlow(WifiStreamState())
        val stateFlow: StateFlow<WifiStreamState> = _state.asStateFlow()

        fun startStreaming(context: Context, target: WifiStreamTarget) {
            pendingTarget = target
            ensureChannel(context)
            val intent = Intent(context, WifiStreamService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopStreaming(context: Context) {
            val stopIntent = Intent(context, WifiStreamService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(stopIntent) }
                .onFailure { context.stopService(Intent(context, WifiStreamService::class.java)) }
        }

        fun dismissOledOverlay() {
            _state.update { it.copy(oledPowerSaveActive = false) }
        }

        fun enableOledOverlay() {
            _state.update { it.copy(oledPowerSaveActive = true) }
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.stream_to_laptop),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }

        fun detectLanIpv4(): String? {
            return runCatching {
                val candidates = mutableListOf<Pair<Int, String>>()
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    val priority = when {
                        name.startsWith("wlan") || name.startsWith("ap") -> 0
                        name.startsWith("eth") -> 1
                        else -> 2
                    }
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val host = addr.hostAddress ?: continue
                            if (addr.isSiteLocalAddress || priority == 0) {
                                candidates += priority to host
                            }
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second
            }.getOrNull()
        }
    }
}
