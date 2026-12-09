package com.follow.clash.x6d.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationCompat
import com.follow.clash.x6d.FlClashApp
import com.follow.clash.x6d.R
import com.follow.clash.x6d.core.ClashCoreManager
import com.follow.clash.x6d.model.AccessControlMode
import com.follow.clash.x6d.model.VpnRuntimeState
import com.follow.clash.x6d.ui.MainActivity
import com.follow.clash.x6d.util.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ClashVpnService : VpnService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var trafficJob: Job? = null
    private var startedAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannelIfNeeded()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnInternal()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startVpnInternal()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        ClashCoreManager.appendLocalLog("warning", "VPN permission revoked by system")
        stopVpnInternal()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpnInternal(fromDestroy = true)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        ClashCoreManager.forceGC()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            ClashCoreManager.forceGC()
        }
    }

    private fun startVpnInternal() {
        if (_state.value.running || _state.value.starting) return
        val app = FlClashApp.instance
        val prefs = app.prefs
        val profile = app.profileRepository.getProfile(prefs.activeProfileId)
        if (profile == null) {
            _state.value = VpnRuntimeState(lastError = "未找到可用订阅配置")
            stopSelf()
            return
        }
        prefs.activeProfileId = profile.id

        _state.value = _state.value.copy(
            starting = true,
            running = false,
            activeProfileName = profile.name,
            lastError = null,
        )
        startForegroundCompat(buildNotification(profile.name, "正在启动内核..."))

        serviceScope.launch {
            try {
                ClashCoreManager.setupProfile(profile, prefs)
                ClashCoreManager.startLogs()
                ClashCoreManager.startListener()

                val tunFd = establishTun(prefs)
                val tunAddress = if (prefs.ipv6Enabled) "$IPV4_ADDRESS,$IPV6_ADDRESS" else IPV4_ADDRESS
                val tunDns = when {
                    prefs.dnsHijacking -> "0.0.0.0"
                    prefs.ipv6Enabled -> "$DNS_IPV4,$DNS_IPV6"
                    else -> DNS_IPV4
                }
                val ok = ClashCoreManager.startTun(
                    fd = tunFd,
                    protectFn = ::protect,
                    stack = prefs.tunStack,
                    address = tunAddress,
                    dns = tunDns,
                    mtu = DEFAULT_MTU,
                )
                check(ok) { "Clash 核心拒绝接管 TUN 文件描述符" }

                startedAtMs = System.currentTimeMillis()
                val currentProxyLabel = resolveCurrentProxyLabel()
                _state.value = VpnRuntimeState(
                    running = true,
                    starting = false,
                    startedAtMs = startedAtMs,
                    activeProfileName = profile.name,
                    currentProxyLabel = currentProxyLabel,
                    lastError = null,
                )
                ClashCoreManager.appendLocalLog("info", "VPN TUN started (stack=${prefs.tunStack}, mtu=$DEFAULT_MTU)")
                startTrafficPolling(profile.name)
            } catch (t: Throwable) {
                ClashCoreManager.appendLocalLog("error", "VPN start failed: ${t.message}")
                ClashCoreManager.stopTun()
                ClashCoreManager.stopListener()
                _state.value = VpnRuntimeState(
                    running = false,
                    starting = false,
                    activeProfileName = profile.name,
                    lastError = t.message ?: "启动失败",
                )
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun establishTun(prefs: com.follow.clash.x6d.data.AppPrefs): Int {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(DEFAULT_MTU)
            .addAddress(IPV4_HOST, 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(DNS_IPV4)
            .setBlocking(false)

        if (prefs.ipv6Enabled) {
            runCatching {
                builder.addAddress(IPV6_HOST, 126)
                builder.addRoute("::", 0)
                builder.addDnsServer(DNS_IPV6)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Per-app proxy (supported since Android 5.0 / API 21)
        if (prefs.accessControlEnabled) {
            val selected = prefs.accessControlPackages
            when (prefs.accessControlMode) {
                AccessControlMode.ACCEPT_SELECTED -> {
                    (selected + packageName).forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
                AccessControlMode.REJECT_SELECTED -> {
                    (selected + packageName).forEach { pkg ->
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                }
            }
        } else {
            // Always bypass self so Go core outbound sockets never loop back into TUN
            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: PackageManager.NameNotFoundException) {
            }
        }

        val pfd = builder.establish() ?: error("系统拒绝建立 VPN 接口，请重新授权")
        return pfd.detachFd()
    }

    private fun startTrafficPolling(profileName: String) {
        trafficJob?.cancel()
        trafficJob = serviceScope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            while (isActive && _state.value.running) {
                val speed = ClashCoreManager.getTraffic(onlyProxy = false)
                val total = ClashCoreManager.getTotalTraffic(onlyProxy = false)
                val current = _state.value
                _state.value = current.copy(
                    speedUp = speed.up,
                    speedDown = speed.down,
                    totalUp = total.up,
                    totalDown = total.down,
                )
                val text = "↑ ${FormatUtils.formatSpeed(speed.up)}   ↓ ${FormatUtils.formatSpeed(speed.down)}"
                nm.notify(NOTIFICATION_ID, buildNotification(profileName, text))
                delay(1000L)
            }
        }
    }

    private suspend fun resolveCurrentProxyLabel(): String {
        return runCatching {
            val (groups, _) = ClashCoreManager.getProxies()
            val primary = groups.firstOrNull { !it.name.equals("GLOBAL", ignoreCase = true) }
                ?: groups.firstOrNull()
            primary?.let { "${it.name}: ${it.now.ifBlank { "-" }}" } ?: "DIRECT"
        }.getOrDefault("")
    }

    private fun stopVpnInternal(fromDestroy: Boolean = false) {
        trafficJob?.cancel()
        trafficJob = null
        ClashCoreManager.stopTun()
        ClashCoreManager.stopListener()
        ClashCoreManager.forceGC()
        _state.value = _state.value.copy(
            running = false,
            starting = false,
            startedAtMs = 0L,
            speedUp = 0L,
            speedDown = 0L,
        )
        if (!fromDestroy) {
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createNotificationChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FlClash X6D 代理服务",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "显示 VPN 连接状态与实时网速"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val stopIntent = Intent(this, ClashVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentTitle("FlClash X6D · $title")
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "断开", stopPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val ACTION_START = "com.follow.clash.x6d.ACTION_START"
        const val ACTION_STOP = "com.follow.clash.x6d.ACTION_STOP"
        private const val CHANNEL_ID = "flclash_x6d_vpn"
        private const val NOTIFICATION_ID = 1001
        private const val DEFAULT_MTU = 9000
        private const val IPV4_HOST = "172.19.0.1"
        private const val IPV4_ADDRESS = "172.19.0.1/30"
        private const val DNS_IPV4 = "172.19.0.2"
        private const val IPV6_HOST = "fdfe:dcba:9876::1"
        private const val IPV6_ADDRESS = "fdfe:dcba:9876::1/126"
        private const val DNS_IPV6 = "fdfe:dcba:9876::2"

        private val _state = MutableStateFlow(VpnRuntimeState())
        val state: StateFlow<VpnRuntimeState> = _state.asStateFlow()

        fun updateCurrentProxyLabel(label: String) {
            if (_state.value.running) {
                _state.value = _state.value.copy(currentProxyLabel = label)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, ClashVpnService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ClashVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
