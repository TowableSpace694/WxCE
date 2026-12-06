package com.hack.wxce.keepalive

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.hack.wxce.R
import com.hack.wxce.data.NetworkStatus
import com.hack.wxce.data.WxRepo
import com.hack.wxce.login.LoginFlow
import com.hack.wxce.spoof.BuildSpoofer
import com.hack.wxce.spoof.KernelSmoke
import com.hack.wxce.ui.WxceActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class WxceKeepAliveService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val pulseDispatcher = Dispatchers.IO.limitedParallelism(1)

    private var foregroundFailed: Boolean = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var lastTransportTag: String = ""
    private var lastNetworkPulseMs: Long = 0L
    private var networkPulseRunnable: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        if (!startForegroundSafe(WxRepo.networkStatus.value)) {
            foregroundFailed = true
            cancelAllAlarms()
            _running.value = false
            stopSelf()
            return
        }
        foregroundFailed = false
        _running.value = true
        ensureKernelAlive()
        registerNetworkWatcher()
        registerScreenWatcher()
        observeNetworkStatusForNotification()
        scheduleNextHeartbeatAlarm()
        Log.i(TAG, "WxceKeepAliveService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (foregroundFailed) {
            cancelAllAlarms()
            _running.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                cancelAllAlarms()
                _running.value = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_HEARTBEAT -> {
                ensureKernelAlive()
                launchPulseKernel("alarm_heartbeat")
                scheduleNextHeartbeatAlarm()
            }
            else -> {
                ensureKernelAlive()
                scheduleNextHeartbeatAlarm()
            }
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "WxceKeepAliveService onTimeout(startId=$startId, fgsType=$fgsType), stopping safely")
        cancelAllAlarms()
        _running.value = false
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (foregroundFailed || !KeepAliveManager.isEnabled(this)) return
        runCatching {
            val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val restartIntent = Intent(applicationContext, WxceKeepAliveService::class.java).apply {
                action = ACTION_HEARTBEAT
            }
            val pi = servicePendingIntent(REQ_RESTART, restartIntent)
            val triggerAt = SystemClock.elapsedRealtime() + 1_500L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
            Log.i(TAG, "onTaskRemoved -> scheduled keepalive revive in 1.5s")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cancelAllAlarms()
        mainHandler.removeCallbacksAndMessages(null)
        networkPulseRunnable = null
        unregisterNetworkWatcher()
        unregisterScreenWatcher()
        serviceScope.cancel()
        _running.value = false
        Log.i(TAG, "WxceKeepAliveService destroyed")
        super.onDestroy()
    }

    private fun ensureKernelAlive() {
        if (KernelSmoke.alitaContext != null) return
        val app = applicationContext
        WxRepo.ensureSettingsLoaded(app)
        if (WxRepo.checkIlinkFast(app)) {
            WxRepo.hydrateFromCache(app)
            WxRepo.bootstrap(app)
            Log.i(TAG, "ensureKernelAlive: triggered WxRepo.bootstrap")
        }
    }

    private fun launchPulseKernel(reason: String) {
        serviceScope.launch(pulseDispatcher) {
            pulseKernel(reason)
        }
    }

    private fun pulseKernel(reason: String) {
        val alita = KernelSmoke.alitaContext ?: run {
            ensureKernelAlive()
            return
        }
        var wakeLock: PowerManager.WakeLock? = null
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wxce:keepalive")?.apply {
                setReferenceCounted(false)
                acquire(3_500L)
            }
            LoginFlow.verifySession(applicationContext, force = (reason == "network" || reason == "screen_on"))
            val auth = LoginFlow.state
            if (!auth.loggedIn && !auth.offlineDeferred) {
                mainHandler.post { updateNotification(WxRepo.networkStatus.value, auth) }
                Log.i(TAG, "keepalive pulse skipped sync: not logged in (${auth.phase})")
                return
            }
            alita.application?.setForeground(true)
            val disconnected = WxRepo.networkStatus.value != NetworkStatus.CONNECTED
            if (reason == "network" || reason == "screen_on" || disconnected) {
                alita.application?.networkChange()
                alita.application?.triggerSync(7)
            }
            alita.application?.triggerHeartbeat()
            if (reason == "network" || reason == "screen_on") {
                LoginFlow.onNetworkRestored(applicationContext)
            }
            _lastHeartbeatMs.value = System.currentTimeMillis()
            Log.i(TAG, "keepalive pulse ok ($reason, disconnected=$disconnected)")
        } catch (t: Throwable) {
            Log.w(TAG, "keepalive pulse failed ($reason): ${t.message}")
        } finally {
            runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
        }
    }

    private fun scheduleNextHeartbeatAlarm() {
        val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = servicePendingIntent(
            REQ_HEARTBEAT,
            Intent(applicationContext, WxceKeepAliveService::class.java).apply { action = ACTION_HEARTBEAT },
        )
        val triggerAt = SystemClock.elapsedRealtime() + HEARTBEAT_INTERVAL_MS
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }.onFailure { Log.w(TAG, "scheduleNextHeartbeatAlarm failed: ${it.message}") }
    }

    private fun cancelAllAlarms() {
        val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        for (reqCode in intArrayOf(REQ_HEARTBEAT, REQ_RESTART)) {
            val pi = servicePendingIntent(
                reqCode,
                Intent(applicationContext, WxceKeepAliveService::class.java).apply { action = ACTION_HEARTBEAT },
            )
            runCatching { am.cancel(pi) }
        }
    }

    private fun servicePendingIntent(reqCode: Int, intent: Intent): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(applicationContext, reqCode, intent, flags)
        } else {
            PendingIntent.getService(applicationContext, reqCode, intent, flags)
        }
    }

    private fun scheduleNetworkPulse(delayMs: Long = 800L) {
        mainHandler.post {
            if (!_running.value) return@post
            val now = System.currentTimeMillis()
            if (now - lastNetworkPulseMs < 1_500L) return@post
            networkPulseRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                lastNetworkPulseMs = System.currentTimeMillis()
                launchPulseKernel("network")
            }
            networkPulseRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun registerNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleNetworkPulse(800L)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val tag = buildString {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) append("W")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) append("C")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) append("V")
                }
                mainHandler.post {
                    if (tag != lastTransportTag && tag.isNotEmpty()) {
                        lastTransportTag = tag
                        scheduleNetworkPulse(1_000L)
                    }
                }
            }

            override fun onLost(network: Network) {
                mainHandler.post {
                    lastTransportTag = ""
                    updateNotification(NetworkStatus.DISCONNECTED)
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        }.onFailure { Log.w(TAG, "registerDefaultNetworkCallback failed: ${it.message}") }
    }

    private fun unregisterNetworkWatcher() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun registerScreenWatcher() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val act = intent?.action ?: return
                if (act == Intent.ACTION_SCREEN_ON || act == Intent.ACTION_USER_PRESENT) {
                    mainHandler.postDelayed({ launchPulseKernel("screen_on") }, 400L)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33 || BuildSpoofer.realSdkInt >= 33) {
                @Suppress("NewApi")
                registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(r, filter)
            }
            screenReceiver = r
        }
    }

    private fun unregisterScreenWatcher() {
        val r = screenReceiver ?: return
        screenReceiver = null
        runCatching { unregisterReceiver(r) }
    }

    private fun observeNetworkStatusForNotification() {
        serviceScope.launch {
            combine(WxRepo.networkStatus, LoginFlow.stateFlow) { net, auth ->
                net to auth
            }.collect { (status, auth) ->
                updateNotification(status, auth)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持 WXCE 后台长连接运行以实时接收新消息"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(status: NetworkStatus, auth: LoginFlow.State = LoginFlow.state) = run {
        val intent = Intent(this, WxceActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, piFlags)

        val statusText = when {
            auth.phase == LoginFlow.AuthPhase.KICKED_OUT -> "账号已下线 · 点击重新扫码登录"
            auth.phase == LoginFlow.AuthPhase.LOGGED_OUT -> "已退出登录 · 点击重新扫码"
            !auth.loggedIn && !auth.offlineDeferred -> "未登录 · 点击扫码登录"
            status == NetworkStatus.CONNECTED -> "长连接在线 · 实时接收新消息"
            status == NetworkStatus.CONNECTING -> "正在连接微信服务器…"
            else -> "网络已断开 · 恢复后自动重连"
        }

        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_wxce)
            .setContentTitle("WXCE")
            .setContentText(statusText)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(status: NetworkStatus, auth: LoginFlow.State = LoginFlow.state) {
        if (!_running.value) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(status, auth)) }
    }

    private fun startForegroundSafe(status: NetworkStatus): Boolean {
        val notification = buildNotification(status)
        return try {
            if (Build.VERSION.SDK_INT >= 34 || BuildSpoofer.realSdkInt >= 34) {
                @Suppress("NewApi")
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed: ${t.message}")
            false
        }
    }

    companion object {
        private const val TAG = "WxceKeepAliveService"
        private const val HEARTBEAT_INTERVAL_MS = 4L * 60L * 1000L
        private const val REQ_HEARTBEAT = 1001
        private const val REQ_RESTART = 1002
        const val CHANNEL_ID = "wxce_keepalive_channel"
        const val CHANNEL_NAME = "后台保活服务"
        const val NOTIFICATION_ID = 10001
        const val ACTION_STOP = "com.hack.wxce.ACTION_STOP_KEEPALIVE"
        const val ACTION_HEARTBEAT = "com.hack.wxce.ACTION_KEEPALIVE_HEARTBEAT"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _lastHeartbeatMs = MutableStateFlow(0L)
        val lastHeartbeatMs: StateFlow<Long> = _lastHeartbeatMs.asStateFlow()

        fun start(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, WxceKeepAliveService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            }.onFailure { Log.w(TAG, "start service failed: ${it.message}") }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(Intent(context.applicationContext, WxceKeepAliveService::class.java))
            }
        }
    }
}
