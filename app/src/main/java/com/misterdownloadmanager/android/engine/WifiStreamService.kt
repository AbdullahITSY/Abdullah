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
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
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
    val streamUrl: String? = null,
    val mdnsUrl: String? = null,
    val mdnsActive: Boolean = false,
    val connectionMode: CastConnectionMode = CastConnectionMode.ROUTER_WIFI,
    val modeChangedNotice: Boolean = false,
    val wifiConnected: Boolean = true,
    val hotspotInterfaceActive: Boolean = false,
    val localHotspotActive: Boolean = false,
    val localHotspotSsid: String? = null,
    val localHotspotPassword: String? = null,
    val localHotspotError: String? = null,
    val ipChangedNotice: Boolean = false,
    val oledPowerSaveActive: Boolean = false,
    val errorMessage: String? = null,
)

class WifiStreamService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var idleWatchdogJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var nsdManager: NsdManager? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var nsdRegistered = false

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
        startOrUpdateServer(target)
        startIdleWatchdog()
        return START_NOT_STICKY
    }

    private fun startOrUpdateServer(target: WifiStreamTarget) {
        val core = DownloadManagerCore.getInstance(applicationContext)
        lastActivityRealtimeMs = SystemClock.elapsedRealtime()

        val existing = activeServer
        if (existing != null) {
            existing.updateTarget(target)
            val mode = _state.value.connectionMode
            val info = detectLanNetworkInfo(mode)
            val url = info?.ip?.let { existing.buildStreamUrl(it) }
            val mdnsUrl = existing.buildMdnsUrl()
            _state.update {
                it.copy(
                    isRunning = true,
                    title = target.title,
                    hostIp = info?.ip,
                    port = existing.boundPort,
                    streamUrl = url,
                    mdnsUrl = mdnsUrl,
                    mdnsActive = it.mdnsActive || activeMdnsResponder?.isRunning() == true,
                    wifiConnected = info != null,
                    hotspotInterfaceActive = info?.isHotspotInterface == true,
                    oledPowerSaveActive = false,
                    errorMessage = null,
                )
            }
            activeMdnsResponder?.announceNow()
            updateNotification(target.title, mdnsUrl)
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
        )
        activeServer = server

        val boundPort = runCatching { server.start(WifiStreamServer.DEFAULT_PORT) }.getOrElse { err ->
            VdmLogger.error(applicationContext, "STREAM", "HTTP stream server failed to bind", err)
            _state.update { it.copy(isRunning = false, errorMessage = err.localizedMessage) }
            stopSelf()
            return
        }

        registerNsdMdns(boundPort)

        val info = detectLanNetworkInfo(_state.value.connectionMode)
        val ip = info?.ip
        val url = ip?.let { server.buildStreamUrl(it) }
        val mdnsUrl = server.buildMdnsUrl()
        initialIp = ip

        _state.update {
            it.copy(
                isRunning = true,
                title = target.title,
                hostIp = ip,
                port = boundPort,
                streamUrl = url,
                mdnsUrl = mdnsUrl,
                mdnsActive = activeMdnsResponder?.isRunning() == true || nsdRegistered,
                wifiConnected = ip != null,
                hotspotInterfaceActive = info?.isHotspotInterface == true,
                ipChangedNotice = false,
                oledPowerSaveActive = false,
                errorMessage = null,
            )
        }
        updateNotification(target.title, mdnsUrl)
    }

    private fun registerNsdMdns(port: Int) {
        unregisterNsdMdns()
        val responder = MdnsResponder(applicationContext, hostName = "vdm.local").also {
            activeMdnsResponder = it
            it.start {
                _state.value.hostIp ?: detectLanNetworkInfo(_state.value.connectionMode)?.ip
            }
        }
        _state.update { it.copy(mdnsActive = responder.isRunning() || nsdRegistered) }

        val mgr = getSystemService(NsdManager::class.java) ?: return
        nsdManager = mgr
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = MDNS_SERVICE_NAME
            serviceType = MDNS_SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                nsdRegistered = true
                VdmLogger.info(applicationContext, "STREAM", "mDNS registered: ${info.serviceName}.local:$port")
                _state.update { it.copy(mdnsActive = true) }
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                nsdRegistered = false
                VdmLogger.warn(applicationContext, "STREAM", "NsdManager fallback failed (code $errorCode); direct UDP mDNS=${activeMdnsResponder?.isRunning() == true}")
                _state.update { it.copy(mdnsActive = activeMdnsResponder?.isRunning() == true) }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                nsdRegistered = false
                _state.update { it.copy(mdnsActive = activeMdnsResponder?.isRunning() == true) }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdRegistrationListener = listener
        runCatching {
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { err ->
            VdmLogger.warn(applicationContext, "STREAM", "NsdManager.registerService error: ${err.message}")
        }
    }

    private fun unregisterNsdMdns() {
        activeMdnsResponder?.stop()
        activeMdnsResponder = null
        nsdRegistered = false
        val mgr = nsdManager
        val listener = nsdRegistrationListener
        if (mgr != null && listener != null) {
            runCatching { mgr.unregisterService(listener) }
        }
        nsdRegistrationListener = null
        _state.update { it.copy(mdnsActive = false) }
    }

    private fun startIdleWatchdog() {
        idleWatchdogJob?.cancel()
        idleWatchdogJob = scope.launch {
            while (isActive) {
                delay(3_000L)
                refreshNetworkIp()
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
        val mode = _state.value.connectionMode
        val info = detectLanNetworkInfo(mode)
        val newIp = info?.ip
        val prevIp = _state.value.hostIp
        val ipChanged = initialIp != null && newIp != null && newIp != initialIp
        val url = newIp?.let { server.buildStreamUrl(it) }
        _state.update {
            it.copy(
                hostIp = newIp,
                streamUrl = url,
                mdnsUrl = server.buildMdnsUrl(),
                mdnsActive = activeMdnsResponder?.isRunning() == true || nsdRegistered,
                wifiConnected = newIp != null,
                hotspotInterfaceActive = info?.isHotspotInterface == true,
                ipChangedNotice = ipChanged,
            )
        }
        if (newIp != prevIp) {
            activeMdnsResponder?.announceNow()
            updateNotification(_state.value.title, server.buildMdnsUrl())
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
        val wm = applicationContext.getSystemService(WifiManager::class.java)
        if (wifiLock == null) {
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
        if (multicastLock == null) {
            multicastLock = runCatching {
                wm?.createMulticastLock("vdm:mdns")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        multicastLock = null
    }

    private fun stopStreamingAndSelf() {
        idleWatchdogJob?.cancel()
        unregisterNsdMdns()
        stopLocalHotspot()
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
        unregisterNsdMdns()
        stopLocalHotspot()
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

    data class LanNetworkInfo(
        val ip: String,
        val isHotspotInterface: Boolean,
    )

    companion object {
        private const val CHANNEL_ID = "wifi_stream"
        private const val NOTIF_ID = 4091
        private const val ACTION_STOP = "com.misterdownloadmanager.android.STOP_WIFI_STREAM"
        private const val IDLE_TIMEOUT_MS = 10 * 60_000L
        const val MDNS_SERVICE_NAME = "vdm"
        const val MDNS_SERVICE_TYPE = "_http._tcp."

        @Volatile
        private var pendingTarget: WifiStreamTarget? = null

        @Volatile
        private var activeServer: WifiStreamServer? = null

        @Volatile
        private var activeMdnsResponder: MdnsResponder? = null

        @Volatile
        private var localHotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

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
            stopLocalHotspot()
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
                stopLocalHotspot()
            } else if (mode == CastConnectionMode.DIRECT_HOTSPOT) {
                val info = detectLanNetworkInfo(CastConnectionMode.DIRECT_HOTSPOT)
                if (info?.isHotspotInterface != true && localHotspotReservation == null) {
                    // Caller / UI triggers startLocalHotspot after verifying permission
                    refreshIpSnapshot()
                    return
                }
            }
            refreshIpSnapshot()
            activeMdnsResponder?.announceNow()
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
                    streamUrl = url,
                    mdnsUrl = server.buildMdnsUrl(),
                    mdnsActive = activeMdnsResponder?.isRunning() == true || it.mdnsActive,
                    wifiConnected = newIp != null,
                    hotspotInterfaceActive = info?.isHotspotInterface == true,
                )
            }
            activeMdnsResponder?.announceNow()
        }

        @SuppressLint("MissingPermission")
        fun startLocalHotspot(context: Context) {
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
                            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                @Suppress("DEPRECATION")
                                reservation.softApConfiguration.ssid ?: reservation.wifiConfiguration?.SSID
                            } else {
                                @Suppress("DEPRECATION")
                                reservation.wifiConfiguration?.SSID
                            }
                            val pass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                @Suppress("DEPRECATION")
                                reservation.softApConfiguration.passphrase ?: reservation.wifiConfiguration?.preSharedKey
                            } else {
                                @Suppress("DEPRECATION")
                                reservation.wifiConfiguration?.preSharedKey
                            }
                            _state.update {
                                it.copy(
                                    connectionMode = CastConnectionMode.DIRECT_HOTSPOT,
                                    localHotspotActive = true,
                                    localHotspotSsid = ssid?.trim('"'),
                                    localHotspotPassword = pass?.trim('"'),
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
                            _state.update {
                                it.copy(
                                    localHotspotActive = false,
                                    localHotspotSsid = null,
                                    localHotspotPassword = null,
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

        fun stopLocalHotspot() {
            runCatching { localHotspotReservation?.close() }
            localHotspotReservation = null
            _state.update {
                it.copy(
                    localHotspotActive = false,
                    localHotspotSsid = null,
                    localHotspotPassword = null,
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
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.stream_to_laptop),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }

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
                    if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) continue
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
                                host.startsWith("172.20.10.")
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
