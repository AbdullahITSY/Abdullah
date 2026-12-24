package com.misterdownloadmanager.android.engine

import android.annotation.SuppressLint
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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

enum class CastConnectionMode {
    ROUTER_WIFI,
    DIRECT_HOTSPOT,
}

data class WifiStreamState(
    val isRunning: Boolean = false,
    val title: String = "",
    val hostIp: String? = null,
    val port: Int = WifiStreamServer.DEFAULT_PORT,
    val sessionToken: String = "",
    val streamUrl: String? = null,
    val connectedClientCount: Int = 0,
    val transferRateBytesPerSec: Long = 0L,
    val connectionMode: CastConnectionMode = CastConnectionMode.ROUTER_WIFI,
    val modeChangedNotice: Boolean = false,
    val wifiConnected: Boolean = true,
    val hotspotInterfaceActive: Boolean = false,
    val localHotspotActive: Boolean = false,
    val localHotspotSsid: String? = null,
    val localHotspotPassword: String? = null,
    val hotspotSsid: String = "",
    val hotspotPassword: String = "",
    val hotspotFromLocalOnly: Boolean = false,
    val localHotspotError: String? = null,
    val ipChangedNotice: Boolean = false,
    val oledPowerSaveActive: Boolean = false,
    val errorMessage: String? = null,
)

class WifiStreamService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var idleWatchdogJob: Job? = null
    private var networkDebounceJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        loadStoredHotspotCredentialsIfIdle(applicationContext)
        registerNetworkMonitor()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !AppOperatingModeManager.isCastAllowed()) {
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
        startOrUpdateServer(target)
        startIdleWatchdog()
        return START_NOT_STICKY
    }

    private fun startOrUpdateServer(target: WifiStreamTarget) {
        val core = DownloadManagerCore.getInstance(applicationContext)
        lastActivityRealtimeMs = SystemClock.elapsedRealtime()
        loadStoredHotspotCredentialsIfIdle(applicationContext)

        val existing = activeServer
        if (existing != null) {
            existing.updateTarget(target)
            val mode = _state.value.connectionMode
            val info = detectLanNetworkInfo(mode)
            val url = info?.ip?.let { existing.buildStreamUrl(it) }
            _state.update {
                it.copy(
                    isRunning = true,
                    title = target.title,
                    hostIp = info?.ip,
                    port = existing.boundPort,
                    sessionToken = existing.sessionToken,
                    streamUrl = url,
                    wifiConnected = info != null,
                    hotspotInterfaceActive = info?.isHotspotInterface == true,
                    connectedClientCount = existing.connectedClientCount(),
                    transferRateBytesPerSec = existing.currentRateBytesPerSec(),
                    oledPowerSaveActive = false,
                    errorMessage = null,
                )
            }
            updateNotification(target.title, url)
            return
        }

        val server = WifiStreamServer(
            context = applicationContext,
            initialTarget = target,
            downloadLookup = { id -> core.repository.dao.getById(id) },
            onProgressUpdate = { dlId, posMs ->
                runCatching { core.repository.dao.updatePlaybackPosition(dlId, posMs) }
            },
            onFirstVideoByteServed = {
                _state.update { it.copy(oledPowerSaveActive = true) }
            },
            onActivity = {
                lastActivityRealtimeMs = SystemClock.elapsedRealtime()
            },
            connectionModeProvider = {
                val snap = _state.value
                if (snap.connectionMode == CastConnectionMode.DIRECT_HOTSPOT || snap.hotspotInterfaceActive) {
                    CastConnectionMode.DIRECT_HOTSPOT
                } else {
                    CastConnectionMode.ROUTER_WIFI
                }
            },
        )
        activeServer = server

        NativeStreamEngine.configureRingBuffer(VdmMemoryBudget.ringBufferBytes(applicationContext))
        val boundPort = runCatching { server.start(WifiStreamServer.DEFAULT_PORT) }.getOrElse { err ->
            VdmLogger.error(applicationContext, "STREAM", "HTTP stream server failed to bind", err)
            _state.update { it.copy(isRunning = false, errorMessage = err.localizedMessage) }
            stopSelf()
            return
        }

        val info = detectLanNetworkInfo(_state.value.connectionMode)
        val ip = info?.ip
        val url = ip?.let { server.buildStreamUrl(it) }
        initialIp = ip

        _state.update {
            it.copy(
                isRunning = true,
                title = target.title,
                hostIp = ip,
                port = boundPort,
                sessionToken = server.sessionToken,
                streamUrl = url,
                wifiConnected = ip != null,
                hotspotInterfaceActive = info?.isHotspotInterface == true,
                connectedClientCount = 0,
                transferRateBytesPerSec = 0L,
                ipChangedNotice = false,
                oledPowerSaveActive = false,
                errorMessage = null,
            )
        }
        updateNotification(target.title, url)
    }

    private fun startIdleWatchdog() {
        idleWatchdogJob?.cancel()
        idleWatchdogJob = scope.launch {
            while (isActive) {
                val activeClients = activeServer?.connectedClientCount() ?: 0
                val intervalMs = if (activeClients > 0) TELEMETRY_ACTIVE_MS else TELEMETRY_IDLE_MS
                delay(intervalMs)
                renewWakeLockIfHeld()
                refreshNetworkIpAndTelemetry()
            }
        }
    }

    private fun scheduleDebouncedNetworkRefresh() {
        networkDebounceJob?.cancel()
        networkDebounceJob = scope.launch {
            delay(NETWORK_CALLBACK_DEBOUNCE_MS)
            refreshNetworkIpAndTelemetry()
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = scheduleDebouncedNetworkRefresh()
            override fun onLost(network: Network) = scheduleDebouncedNetworkRefresh()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                scheduleDebouncedNetworkRefresh()
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun refreshNetworkIpAndTelemetry() {
        val server = activeServer ?: return
        val current = _state.value
        val mode = current.connectionMode
        val info = detectLanNetworkInfo(mode)
        val newIp = info?.ip
        val prevIp = current.hostIp
        val ipChanged = initialIp != null && newIp != null && newIp != initialIp
        if (ipChanged) {
            initialIp = newIp
        } else if (initialIp == null && newIp != null) {
            initialIp = newIp
        }
        val url = newIp?.let { server.buildStreamUrl(it) }
        val clients = server.connectedClientCount()
        val rate = server.currentRateBytesPerSec()
        val hotspotActive = info?.isHotspotInterface == true
        val wifiConn = newIp != null
        val notice = current.ipChangedNotice || ipChanged

        val changed = current.hostIp != newIp ||
            current.port != server.boundPort ||
            current.sessionToken != server.sessionToken ||
            current.streamUrl != url ||
            current.wifiConnected != wifiConn ||
            current.hotspotInterfaceActive != hotspotActive ||
            current.connectedClientCount != clients ||
            current.transferRateBytesPerSec != rate ||
            current.ipChangedNotice != notice

        if (changed) {
            _state.update {
                it.copy(
                    hostIp = newIp,
                    port = server.boundPort,
                    sessionToken = server.sessionToken,
                    streamUrl = url,
                    wifiConnected = wifiConn,
                    hotspotInterfaceActive = hotspotActive,
                    connectedClientCount = clients,
                    transferRateBytesPerSec = rate,
                    ipChangedNotice = notice,
                )
            }
        }
        if (newIp != prevIp) {
            VdmLogger.info(applicationContext, "STREAM", "Stream network IP updated -> ${url ?: "offline"}")
            updateNotification(_state.value.title, url)
        }
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vdm:wifi_stream")?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        if (wifiLock == null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "vdm:wifi_stream")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun renewWakeLockIfHeld() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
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
        networkDebounceJob?.cancel()
        stopLocalHotspot(applicationContext)
        activeServer?.stop()
        activeServer = null
        pendingTarget = null
        initialIp = null
        releaseLocks()
        val saved = HotspotCredentialStore.load(applicationContext)
        _state.value = WifiStreamState(
            isRunning = false,
            hotspotSsid = saved.ssid,
            hotspotPassword = saved.password,
        )
        stopSelf()
    }

    override fun onDestroy() {
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        idleWatchdogJob?.cancel()
        networkDebounceJob?.cancel()
        stopLocalHotspot(applicationContext)
        activeServer?.stop()
        activeServer = null
        releaseLocks()
        val saved = HotspotCredentialStore.load(applicationContext)
        _state.value = WifiStreamState(
            isRunning = false,
            hotspotSsid = saved.ssid,
            hotspotPassword = saved.password,
        )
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

    data class LanNetworkInfo(
        val ip: String,
        val isHotspotInterface: Boolean,
    )

    companion object {
        private const val CHANNEL_ID = "wifi_stream"
        private const val NOTIF_ID = 4091
        private const val ACTION_STOP = "idm.internet.download.manager.STOP_WIFI_STREAM"
        private const val TELEMETRY_ACTIVE_MS = 3_000L
        private const val TELEMETRY_IDLE_MS = 6_000L
        private const val NETWORK_CALLBACK_DEBOUNCE_MS = 1_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L

        @Volatile
        private var channelCreated = false

        @Volatile
        private var pendingTarget: WifiStreamTarget? = null

        @Volatile
        private var activeServer: WifiStreamServer? = null

        @Volatile
        private var localHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

        @Volatile
        private var initialIp: String? = null

        @Volatile
        private var lastActivityRealtimeMs: Long = 0L

        private val _state = MutableStateFlow(WifiStreamState())
        val stateFlow: StateFlow<WifiStreamState> = _state.asStateFlow()

        fun loadStoredHotspotCredentialsIfIdle(context: Context) {
            if (localHotspotReservation != null) return
            val stored = HotspotCredentialStore.load(context)
            _state.update { current ->
                if (current.hotspotFromLocalOnly && current.localHotspotActive) {
                    current
                } else {
                    current.copy(
                        hotspotSsid = current.hotspotSsid.ifBlank { stored.ssid },
                        hotspotPassword = current.hotspotPassword.ifBlank { stored.password },
                        hotspotFromLocalOnly = false,
                    )
                }
            }
        }

        fun updateManualHotspotCredentials(context: Context, ssid: String, password: String) {
            HotspotCredentialStore.save(context, ssid, password)
            _state.update {
                it.copy(
                    hotspotSsid = ssid,
                    hotspotPassword = password,
                    hotspotFromLocalOnly = false,
                )
            }
        }

        fun startStreaming(context: Context, target: WifiStreamTarget) {
            if (!AppOperatingModeManager.isCastAllowed()) {
                VdmLogger.info(context, "STREAM", "Blocked Wi-Fi Cast start while MOVIE_FOCUS_MODE is active")
                return
            }
            pendingTarget = target
            loadStoredHotspotCredentialsIfIdle(context)
            ensureChannel(context)
            val intent = Intent(context, WifiStreamService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopStreaming(context: Context) {
            stopLocalHotspot(context)
            val stopIntent = Intent(context, WifiStreamService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(stopIntent) }
                .onFailure { context.stopService(Intent(context, WifiStreamService::class.java)) }
        }

        fun setConnectionMode(context: Context, mode: CastConnectionMode) {
            val prevMode = _state.value.connectionMode
            _state.update {
                it.copy(
                    connectionMode = mode,
                    modeChangedNotice = prevMode != mode,
                    localHotspotError = null,
                )
            }
            if (mode == CastConnectionMode.ROUTER_WIFI && localHotspotReservation != null) {
                stopLocalHotspot(context)
            } else if (mode == CastConnectionMode.DIRECT_HOTSPOT) {
                val info = detectLanNetworkInfo(CastConnectionMode.DIRECT_HOTSPOT)
                if (info?.isHotspotInterface != true && localHotspotReservation == null) {
                    refreshIpSnapshot()
                    return
                }
            }
            refreshIpSnapshot()
        }

        fun refreshIpSnapshot() {
            val server = activeServer ?: return
            val mode = _state.value.connectionMode
            val info = detectLanNetworkInfo(mode)
            val newIp = info?.ip
            val url = newIp?.let { server.buildStreamUrl(it) }
            _state.update {
                it.copy(
                    hostIp = newIp,
                    port = server.boundPort,
                    sessionToken = server.sessionToken,
                    streamUrl = url,
                    wifiConnected = newIp != null,
                    hotspotInterfaceActive = info?.isHotspotInterface == true,
                    connectedClientCount = server.connectedClientCount(),
                    transferRateBytesPerSec = server.currentRateBytesPerSec(),
                )
            }
        }

        @SuppressLint("MissingPermission")
        fun startLocalHotspot(context: Context) {
            if (!AppOperatingModeManager.isCastAllowed()) {
                VdmLogger.info(context, "STREAM", "Blocked local hotspot start while MOVIE_FOCUS_MODE is active")
                return
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                _state.update { it.copy(localHotspotError = "Local hotspot requires Android 8.0+") }
                return
            }
            if (localHotspotReservation != null) {
                refreshIpSnapshot()
                return
            }
            val wm = context.applicationContext.getSystemService(WifiManager::class.java) ?: return
            _state.update {
                it.copy(
                    localHotspotError = null,
                    connectionMode = CastConnectionMode.DIRECT_HOTSPOT,
                )
            }
            try {
                wm.startLocalOnlyHotspot(
                    object : WifiManager.LocalOnlyHotspotCallback() {
                        override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                            localHotspotReservation = reservation
                            val rawSsid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                @Suppress("DEPRECATION")
                                reservation.softApConfiguration.ssid ?: reservation.wifiConfiguration?.SSID
                            } else {
                                @Suppress("DEPRECATION")
                                reservation.wifiConfiguration?.SSID
                            }
                            val rawPass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                @Suppress("DEPRECATION")
                                reservation.softApConfiguration.passphrase ?: reservation.wifiConfiguration?.preSharedKey
                            } else {
                                @Suppress("DEPRECATION")
                                reservation.wifiConfiguration?.preSharedKey
                            }
                            val cleanSsid = rawSsid?.trim('"').orEmpty()
                            val cleanPass = rawPass?.trim('"').orEmpty()
                            _state.update {
                                it.copy(
                                    connectionMode = CastConnectionMode.DIRECT_HOTSPOT,
                                    localHotspotActive = true,
                                    localHotspotSsid = cleanSsid,
                                    localHotspotPassword = cleanPass,
                                    hotspotSsid = cleanSsid.ifBlank { it.hotspotSsid },
                                    hotspotPassword = cleanPass.ifBlank { it.hotspotPassword },
                                    hotspotFromLocalOnly = cleanSsid.isNotBlank(),
                                    localHotspotError = null,
                                    modeChangedNotice = true,
                                )
                            }
                            val mainHandler = Handler(Looper.getMainLooper())
                            listOf(0L, 400L, 1200L, 2500L).forEach { delayMs ->
                                mainHandler.postDelayed({ refreshIpSnapshot() }, delayMs)
                            }
                        }

                        override fun onStopped() {
                            localHotspotReservation = null
                            val saved = HotspotCredentialStore.load(context.applicationContext)
                            _state.update {
                                it.copy(
                                    localHotspotActive = false,
                                    localHotspotSsid = null,
                                    localHotspotPassword = null,
                                    hotspotSsid = saved.ssid,
                                    hotspotPassword = saved.password,
                                    hotspotFromLocalOnly = false,
                                )
                            }
                            refreshIpSnapshot()
                        }

                        override fun onFailed(reason: Int) {
                            localHotspotReservation = null
                            val msg = when (reason) {
                                ERROR_INCOMPATIBLE_MODE -> context.getString(R.string.hotspot_err_incompatible)
                                ERROR_TETHERING_DISALLOWED -> context.getString(R.string.hotspot_err_disallowed)
                                else -> context.getString(R.string.hotspot_err_generic, reason)
                            }
                            _state.update {
                                it.copy(
                                    localHotspotActive = false,
                                    localHotspotError = msg,
                                )
                            }
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
            } catch (e: SecurityException) {
                _state.update { it.copy(localHotspotError = e.localizedMessage ?: "Permission required") }
            } catch (e: Throwable) {
                _state.update { it.copy(localHotspotError = e.localizedMessage ?: "Unable to start hotspot") }
            }
        }

        fun stopLocalHotspot(context: Context? = null) {
            runCatching { localHotspotReservation?.close() }
            localHotspotReservation = null
            val saved = context?.let { HotspotCredentialStore.load(it.applicationContext) }
            _state.update {
                it.copy(
                    localHotspotActive = false,
                    localHotspotSsid = null,
                    localHotspotPassword = null,
                    hotspotSsid = saved?.ssid ?: it.hotspotSsid,
                    hotspotPassword = saved?.password ?: it.hotspotPassword,
                    hotspotFromLocalOnly = false,
                )
            }
            refreshIpSnapshot()
        }

        fun dismissOledOverlay() {
            _state.update { it.copy(oledPowerSaveActive = false) }
        }

        fun enableOledOverlay() {
            _state.update { it.copy(oledPowerSaveActive = true) }
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            if (channelCreated) return
            synchronized(this) {
                if (channelCreated) return
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.stream_to_laptop),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
                channelCreated = true
            }
        }

        private val HOTSPOT_GATEWAY_REGEX = Regex("""^192\.168\.\d+\.1$""")

        fun detectLanNetworkInfo(
            preferredMode: CastConnectionMode = CastConnectionMode.ROUTER_WIFI,
        ): LanNetworkInfo? {
            return runCatching {
                val candidates = mutableListOf<Pair<Int, LanNetworkInfo>>()
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
                while (interfaces.hasMoreElements()) {
                    val iface = interfaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val name = iface.name.lowercase()
                    if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet") || name.startsWith("v4-")) {
                        continue
                    }
                    val isHotspotName = name.startsWith("swlan") ||
                        name.startsWith("ap") ||
                        name.startsWith("softap") ||
                        name.startsWith("wlan1") ||
                        name.startsWith("wlan2")
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val host = addr.hostAddress ?: continue
                            val isHotspotSubnet = host.startsWith("192.168.43.") ||
                                host.startsWith("192.168.49.") ||
                                host.startsWith("192.168.137.") ||
                                host.startsWith("172.20.10.") ||
                                HOTSPOT_GATEWAY_REGEX.matches(host)
                            val isHotspot = isHotspotName || isHotspotSubnet
                            val priority = when {
                                preferredMode == CastConnectionMode.DIRECT_HOTSPOT -> when {
                                    isHotspot -> 0
                                    name.startsWith("wlan") -> 1
                                    else -> 2
                                }
                                else -> when {
                                    name.startsWith("wlan") && !isHotspot -> 0
                                    isHotspot -> 1
                                    name.startsWith("eth") || name.startsWith("rndis") || name.startsWith("usb") -> 2
                                    else -> 3
                                }
                            }
                            if (addr.isSiteLocalAddress || priority <= 1) {
                                candidates += priority to LanNetworkInfo(host, isHotspot)
                            }
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second
            }.getOrNull()
        }

        fun detectLanIpv4(): String? = detectLanNetworkInfo()?.ip
    }
}
