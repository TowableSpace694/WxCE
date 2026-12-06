package com.hack.wxce.login

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Immutable
import com.hack.wxce.data.WxLocalCache
import com.hack.wxce.spoof.KernelSmoke
import com.tencent.wechat.alita.interfaces.LoginManager
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import com.tencent.wechat.alita.proto.entity.AlitaLoginEntity
import com.tencent.wechat.alita.proto.entity.AlitaUnifyErrorEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

object LoginFlow {

    private const val TAG = "LoginFlow"
    private const val MAX_AUTO_RETRY = 3
    private const val AUTO_RETRY_DELAY_MS = 3_000L
    private const val AUTO_LOGIN_TIMEOUT_MS = 12_000L
    private const val HANDSHAKE_TIMEOUT_MS = 20_000L
    private const val LOGOUT_TIMEOUT_MS = 5_000L
    private const val MAX_POLL_ERRORS = 4
    private const val ILINK_AUTH_FAIL = -2039
    private const val ILINK_AUTH_FAIL_ALT = -2040

    enum class Mode { WATCH_BIND, LOGIN_QR }

    enum class AuthPhase {
        CHECKING,
        LOGGED_IN,
        NEED_LOGIN,
        LOGGED_OUT,
        KICKED_OUT,
        ERROR,
    }

    @Immutable
    data class State(
        val running: Boolean = false,
        val text: String = "正在检查账号状态…",
        val qrText: String? = null,
        val qrUrl: String? = null,
        val qrImagePath: String? = null,
        val qrBitmap: android.graphics.Bitmap? = null,
        val username: String? = null,
        val nickname: String? = null,
        val avatarUrl: String? = null,
        val loginState: String = "-",
        val loggedIn: Boolean = false,
        val loggingOut: Boolean = false,
        val kickedOut: Boolean = false,
        val logoutNotice: String? = null,
        val phase: AuthPhase = AuthPhase.CHECKING,
        val errorCode: Int = 0,
        val errorMessage: String? = null,
        val isIlinkError: Boolean = false,
        val offlineDeferred: Boolean = false,
        val qrExpired: Boolean = false,
        val fromCache: Boolean = false,
    )

    private val _stateFlow = MutableStateFlow(State())
    val stateFlow: StateFlow<State> = _stateFlow.asStateFlow()

    @Volatile
    var state = State()
        private set(value) {
            field = value
            _stateFlow.value = value
        }

    var onLoggedIn: ((alita: com.tencent.wechat.alita.interfaces.Context) -> Unit)? = null
    var onLoggedOut: ((kicked: Boolean, reason: String) -> Unit)? = null

    @Volatile
    var cacheDir: File? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateLock = Any()

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var loginManager: LoginManager? = null

    @Volatile
    private var mode: Mode = Mode.WATCH_BIND

    @Volatile
    private var qrTaskId = 0L

    @Volatile
    private var pollTaskId = 0L

    @Volatile
    private var qrRequestInFlight = false

    @Volatile
    private var qrHandshakeInFlight = false

    @Volatile
    private var qrFallbackAutoLoginTried = false

    @Volatile
    private var lastQrRequestMs = 0L

    @Volatile
    private var lastPollMs = 0L

    @Volatile
    private var polling = false

    @Volatile
    private var pollErrorCount = 0
    private var pollRunnable: Runnable? = null

    @Volatile
    private var autoLoginInFlight = false

    @Volatile
    private var autoRetryCount = 0
    private var autoRetryRunnable: Runnable? = null
    private var autoLoginTimeoutRunnable: Runnable? = null

    @Volatile
    private var pendingAutoUser: String? = null

    private var handshakeTimeoutRunnable: Runnable? = null

    @Volatile
    private var handshakeGraceExtended = false
    private var logoutTimeoutRunnable: Runnable? = null
    private var manualLogoutResetRunnable: Runnable? = null

    @Volatile
    private var isManualLogout = false

    @Volatile
    private var manualLogoutPending = false

    @Volatile
    private var lastVerifyMs = 0L

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun updateState(transform: (State) -> State) {
        synchronized(stateLock) {
            state = transform(state)
        }
    }

    private fun clearManualLogoutFlagsLocked() {
        manualLogoutResetRunnable?.let { mainHandler.removeCallbacks(it) }
        manualLogoutResetRunnable = null
        isManualLogout = false
        manualLogoutPending = false
    }

    fun restoreCachedSession(snapshot: WxLocalCache.SessionSnapshot) {
        if (!snapshot.loggedIn || snapshot.username.isBlank()) return
        synchronized(stateLock) {
            if (state.loggedIn && !state.fromCache) return
            state = state.copy(
                phase = AuthPhase.LOGGED_IN,
                loggedIn = true,
                fromCache = true,
                running = false,
                username = snapshot.username,
                nickname = snapshot.nickname.ifBlank { snapshot.username },
                avatarUrl = snapshot.avatarUrl.ifBlank { null },
                text = "已恢复会话，正在同步…",
                errorMessage = null,
                errorCode = 0,
                isIlinkError = false,
            )
        }
    }

    fun ensureLoginManager(ctx: Context): LoginManager? {
        appCtx = ctx.applicationContext
        val alita = KernelSmoke.alitaContext ?: run {
            updateState {
                it.copy(
                    running = false,
                    phase = if (it.loggedIn) it.phase else AuthPhase.ERROR,
                    text = "内核未启动，请先检查环境",
                    errorMessage = "微信内核未就绪，请重试启动或检查 iLink 证书",
                )
            }
            return null
        }
        val lm = alita.loginManager ?: run {
            updateState {
                it.copy(
                    running = false,
                    phase = if (it.loggedIn) it.phase else AuthPhase.ERROR,
                    text = "登录模块初始化失败",
                    errorMessage = "LoginManager 为空，请重启应用",
                )
            }
            return null
        }
        if (loginManager !== lm) {
            lm.setCallback(callback)
            loginManager = lm
        }
        return lm
    }

    fun isNetworkOnline(ctx: Context? = appCtx): Boolean {
        val c = ctx ?: return true
        return runCatching {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                @Suppress("DEPRECATION")
                cm.activeNetworkInfo?.isConnected == true
            }
        }.getOrDefault(true)
    }

    fun start(ctx: Context, m: Mode) {
        appCtx = ctx.applicationContext
        val lm = ensureLoginManager(ctx) ?: return
        val reqTaskId: Long
        synchronized(stateLock) {
            clearManualLogoutFlagsLocked()
            val now = System.currentTimeMillis()
            if (qrRequestInFlight && now - lastQrRequestMs < 2000L) return
            mode = m
            cancelAutoRetryLocked()
            disarmAutoLoginTimeoutLocked()
            disarmHandshakeTimeoutLocked()
            stopPollingLocked()
            qrRequestInFlight = true
            qrHandshakeInFlight = false
            qrFallbackAutoLoginTried = false
            lastQrRequestMs = now
            reqTaskId = maxOf(now, qrTaskId + 1L)
            qrTaskId = reqTaskId
            state = state.copy(
                running = true,
                loggingOut = false,
                kickedOut = false,
                logoutNotice = null,
                phase = AuthPhase.NEED_LOGIN,
                text = "正在获取扫码二维码…",
                qrText = null,
                qrUrl = null,
                qrImagePath = null,
                qrExpired = false,
                errorCode = 0,
                errorMessage = null,
                isIlinkError = false,
            )
        }
        Thread({
            try {
                val curState = runCatching { lm.loginState }.getOrNull()
                if (curState != null &&
                    curState != AlitaDefineEntity.LoginState.kLoginStateIdle &&
                    curState != AlitaDefineEntity.LoginState.kLoginStateLoggedIn
                ) {
                    Log.i(TAG, "prepareNativeForQr: cancelLogin from $curState")
                    runCatching { lm.cancelLogin() }
                }
                val stillValid = synchronized(stateLock) {
                    reqTaskId == qrTaskId && qrRequestInFlight && !state.loggedIn
                }
                if (!stillValid) return@Thread
                when (m) {
                    Mode.WATCH_BIND -> lm.getBindQrCode(reqTaskId, "", "", 7)
                    Mode.LOGIN_QR -> lm.getLoginQrCode(reqTaskId)
                }
                Log.i(TAG, "request $m taskId=$reqTaskId")
            } catch (t: Throwable) {
                synchronized(stateLock) {
                    if (reqTaskId == qrTaskId && qrRequestInFlight) {
                        qrRequestInFlight = false
                        state = state.copy(
                            running = false,
                            phase = AuthPhase.ERROR,
                            text = "获取二维码失败",
                            errorMessage = t.message ?: "请求异常",
                        )
                    }
                }
            }
        }, "wxce-qr-req").start()
    }

    fun tryAutoLogin(ctx: Context, resetRetry: Boolean = true): Boolean {
        appCtx = ctx.applicationContext
        synchronized(stateLock) {
            clearManualLogoutFlagsLocked()
        }
        val alita = KernelSmoke.alitaContext ?: return false
        val lm = ensureLoginManager(ctx) ?: return false
        return try {
            val ls = lm.loginState
            val users = alita.userManager?.userList
            val online = isNetworkOnline(ctx)

            var notifyLoggedIn = false
            var notifyLoggedOut: Pair<Boolean, String>? = null
            var clearLocalCache = false
            var startQrLogin = false
            var autoUserToLogin: String? = null
            var returnVal = false

            synchronized(stateLock) {
                when {
                    ls == AlitaDefineEntity.LoginState.kLoginStateLoggedIn -> {
                        val u = if (users != null && users.userCount > 0) users.getUser(0) else null
                        autoLoginInFlight = false
                        cancelAutoRetryLocked()
                        disarmAutoLoginTimeoutLocked()
                        state = state.copy(
                            running = false,
                            phase = AuthPhase.LOGGED_IN,
                            loggedIn = true,
                            loggingOut = false,
                            kickedOut = false,
                            logoutNotice = null,
                            fromCache = false,
                            offlineDeferred = false,
                            errorCode = 0,
                            errorMessage = null,
                            isIlinkError = false,
                            text = "已登录",
                            username = u?.username?.takeIf { it.isNotBlank() } ?: state.username,
                            nickname = u?.nickname?.takeIf { it.isNotBlank() } ?: state.nickname,
                            avatarUrl = u?.avatarUrl?.takeIf { it.isNotBlank() } ?: state.avatarUrl,
                            loginState = ls.toString(),
                        )
                        notifyLoggedIn = true
                        returnVal = true
                    }
                    ls == AlitaDefineEntity.LoginState.kLoginStateKickedOut -> {
                        val res = invalidateStateLocked(
                            phase = AuthPhase.KICKED_OUT,
                            code = -100,
                            reason = "账号已在手机或其他设备退出登录",
                            kicked = true,
                        )
                        clearLocalCache = true
                        notifyLoggedOut = res
                        returnVal = false
                    }
                    ls == AlitaDefineEntity.LoginState.kLoginStateExpired -> {
                        if (!online) {
                            state = state.copy(
                                running = false,
                                offlineDeferred = true,
                                text = "当前网络未连接，恢复后自动重连",
                            )
                            returnVal = true
                        } else {
                            val res = invalidateStateLocked(
                                phase = AuthPhase.ERROR,
                                code = -101,
                                reason = "登录态已过期，请重新扫码登录",
                                kicked = false,
                            )
                            clearLocalCache = true
                            notifyLoggedOut = res
                            returnVal = false
                        }
                    }
                    ls == AlitaDefineEntity.LoginState.kLoginStateLoggedOut && state.loggedIn && !state.fromCache -> {
                        val res = invalidateStateLocked(
                            phase = AuthPhase.KICKED_OUT,
                            code = -100,
                            reason = "账号已在手机或其他设备退出登录",
                            kicked = true,
                        )
                        clearLocalCache = true
                        notifyLoggedOut = res
                        returnVal = false
                    }
                    users == null || users.userCount == 0 -> {
                        Log.i(TAG, "no local user, need qr login (wasLoggedIn=${state.loggedIn})")
                        autoLoginInFlight = false
                        disarmAutoLoginTimeoutLocked()
                        if (state.loggedIn) {
                            val res = invalidateStateLocked(
                                phase = AuthPhase.KICKED_OUT,
                                code = -100,
                                reason = "账号已在其他设备退出登录，请重新扫码",
                                kicked = true,
                            )
                            clearLocalCache = true
                            notifyLoggedOut = res
                        } else {
                            clearLocalCache = true
                            state = state.copy(
                                running = false,
                                loggedIn = false,
                                loggingOut = false,
                                fromCache = false,
                                phase = AuthPhase.NEED_LOGIN,
                                text = "请使用手机微信扫码登录",
                            )
                            startQrLogin = true
                        }
                        returnVal = false
                    }
                    !online -> {
                        val u = users.getUser(0)
                        Log.w(TAG, "offline during autoLogin, defer for ${u.username}")
                        pendingAutoUser = u.username
                        state = state.copy(
                            running = false,
                            offlineDeferred = true,
                            username = u.username,
                            nickname = u.nickname.ifBlank { state.nickname },
                            avatarUrl = u.avatarUrl?.takeIf { it.isNotBlank() } ?: state.avatarUrl,
                            text = "当前网络未连接，恢复后自动重连",
                        )
                        returnVal = true
                    }
                    else -> {
                        val u = users.getUser(0)
                        if (resetRetry) autoRetryCount = 0
                        pendingAutoUser = u.username
                        autoLoginInFlight = true
                        armAutoLoginTimeoutLocked(ctx)
                        state = state.copy(
                            running = true,
                            offlineDeferred = false,
                            errorCode = 0,
                            errorMessage = null,
                            isIlinkError = false,
                            phase = if (state.loggedIn) AuthPhase.LOGGED_IN else AuthPhase.CHECKING,
                            text = "自动登录中：${u.nickname.ifBlank { u.username }}",
                            username = u.username,
                            nickname = u.nickname,
                            avatarUrl = u.avatarUrl?.takeIf { it.isNotBlank() } ?: state.avatarUrl,
                        )
                        autoUserToLogin = u.username
                        returnVal = true
                    }
                }
            }

            if (clearLocalCache) {
                WxLocalCache.clearSessionAndConversations(ctx)
            }
            if (notifyLoggedIn) {
                onLoggedIn?.invoke(alita)
            }
            notifyLoggedOut?.let { (kicked, reason) ->
                onLoggedOut?.invoke(kicked, reason)
            }
            if (startQrLogin) {
                start(ctx, Mode.WATCH_BIND)
            }
            if (autoUserToLogin != null) {
                if (ls != AlitaDefineEntity.LoginState.kLoginStateIdle) {
                    Log.i(TAG, "tryAutoLogin: reset native loginState from $ls via cancelLogin")
                    runCatching { lm.cancelLogin() }
                }
                val stillInFlight = synchronized(stateLock) { autoLoginInFlight && !isManualLogout }
                if (stillInFlight) {
                    lm.autoLogin(System.currentTimeMillis(), autoUserToLogin)
                }
            }
            returnVal
        } catch (t: Throwable) {
            Log.w(TAG, "autoLogin throw: ${t.message}")
            synchronized(stateLock) {
                autoLoginInFlight = false
                disarmAutoLoginTimeoutLocked()
                state = state.copy(
                    running = false,
                    phase = if (state.loggedIn) state.phase else AuthPhase.ERROR,
                    errorMessage = "自动登录异常：${t.message}",
                    text = "自动登录异常",
                )
            }
            false
        }
    }

    fun verifySessionOnForeground(ctx: Context) = verifySession(ctx, force = true)

    fun verifySession(ctx: Context, force: Boolean = false) {
        appCtx = ctx.applicationContext
        val now = System.currentTimeMillis()
        synchronized(stateLock) {
            if (isManualLogout || state.loggingOut) return
            if (!force && now - lastVerifyMs < 2_500L) return
            lastVerifyMs = now
        }

        val alita = KernelSmoke.alitaContext ?: return
        val lm = ensureLoginManager(ctx) ?: return

        val ls = runCatching { lm.loginState }.getOrNull() ?: return
        val hasUser = runCatching { (alita.userManager?.userList?.userCount ?: 0) > 0 }.getOrDefault(false)
        val online = isNetworkOnline(ctx)
        Log.d(TAG, "verifySession loginState=$ls hasUser=$hasUser loggedIn=${state.loggedIn} cached=${state.fromCache} inFlight=$autoLoginInFlight")

        var callTryAutoLogin = false
        var invalidateArgs: Triple<AuthPhase, Int, String>? = null
        var invalidateKicked = false

        synchronized(stateLock) {
            if (isManualLogout || state.loggingOut) return
            when (ls) {
                AlitaDefineEntity.LoginState.kLoginStateLoggedIn -> {
                    if (!state.loggedIn || state.fromCache || state.offlineDeferred) {
                        callTryAutoLogin = true
                    }
                }
                AlitaDefineEntity.LoginState.kLoginStateLoggingOut -> {
                    if (state.loggedIn && !state.loggingOut) {
                        state = state.copy(loggingOut = true, text = "账号正在退出…")
                    }
                }
                AlitaDefineEntity.LoginState.kLoginStateKickedOut -> {
                    if (state.loggedIn || state.phase != AuthPhase.KICKED_OUT) {
                        invalidateArgs = Triple(AuthPhase.KICKED_OUT, -100, "账号已在手机或其他设备退出登录")
                        invalidateKicked = true
                    }
                }
                AlitaDefineEntity.LoginState.kLoginStateExpired -> {
                    if (online && (state.loggedIn || state.phase == AuthPhase.CHECKING)) {
                        invalidateArgs = Triple(AuthPhase.ERROR, -101, "登录态已过期，请重新扫码登录")
                        invalidateKicked = false
                    }
                }
                AlitaDefineEntity.LoginState.kLoginStateLoggedOut -> {
                    if ((state.loggedIn || state.offlineDeferred) && !autoLoginInFlight) {
                        when {
                            !hasUser -> {
                                invalidateArgs = Triple(AuthPhase.KICKED_OUT, -100, "账号已退出登录，请重新扫码")
                                invalidateKicked = true
                            }
                            !state.fromCache && online -> {
                                invalidateArgs = Triple(AuthPhase.KICKED_OUT, -100, "账号已在手机或其他设备退出登录")
                                invalidateKicked = true
                            }
                            state.fromCache && online -> {
                                callTryAutoLogin = true
                            }
                        }
                    }
                }
                AlitaDefineEntity.LoginState.kLoginStateIdle -> {
                    if ((state.loggedIn || state.offlineDeferred) && !autoLoginInFlight) {
                        if (!hasUser) {
                            invalidateArgs = Triple(AuthPhase.LOGGED_OUT, 0, "登录凭据已失效，请重新扫码")
                            invalidateKicked = !state.fromCache
                        } else if (online) {
                            callTryAutoLogin = true
                        }
                    }
                }
                else -> Unit
            }
        }

        if (callTryAutoLogin) {
            tryAutoLogin(ctx, resetRetry = true)
        } else {
            invalidateArgs?.let { (p, c, r) ->
                handleSessionInvalidated(phase = p, code = c, reason = r, kicked = invalidateKicked)
            }
        }
    }

    fun dismissKickedOut() {
        synchronized(stateLock) {
            if (state.kickedOut) {
                state = state.copy(kickedOut = false)
            }
        }
    }

    fun onNetworkRestored(ctx: Context) {
        appCtx = ctx.applicationContext
        val shouldRetry = synchronized(stateLock) {
            if (isManualLogout || state.loggingOut) return
            state.offlineDeferred || (state.fromCache && !autoLoginInFlight)
        }
        if (shouldRetry) {
            Log.i(TAG, "network restored, retry autoLogin")
            tryAutoLogin(ctx, resetRetry = true)
        } else {
            verifySession(ctx, force = true)
        }
    }

    fun retryLastAction(ctx: Context) {
        appCtx = ctx.applicationContext
        val alita = KernelSmoke.alitaContext
        val hasUser = runCatching { (alita?.userManager?.userList?.userCount ?: 0) > 0 }.getOrDefault(false)
        val curPhase = synchronized(stateLock) { state.phase }
        if (hasUser && curPhase != AuthPhase.KICKED_OUT && curPhase != AuthPhase.LOGGED_OUT) {
            tryAutoLogin(ctx, resetRetry = true)
        } else {
            refreshQr(ctx, Mode.WATCH_BIND)
        }
    }

    fun refreshQr(ctx: Context, m: Mode = Mode.WATCH_BIND) {
        appCtx = ctx.applicationContext
        synchronized(stateLock) {
            clearManualLogoutFlagsLocked()
            val now = System.currentTimeMillis()
            if (qrRequestInFlight && now - lastQrRequestMs < 1500L) return
            cancelAutoRetryLocked()
            disarmAutoLoginTimeoutLocked()
            disarmHandshakeTimeoutLocked()
            stopPollingLocked()
            qrRequestInFlight = false
            qrHandshakeInFlight = false
            qrFallbackAutoLoginTried = false
            state = state.copy(
                running = false,
                loggingOut = false,
                kickedOut = false,
                logoutNotice = null,
                qrBitmap = null,
                qrExpired = false,
                errorMessage = null,
                errorCode = 0,
                isIlinkError = false,
                text = "刷新二维码中…",
            )
        }
        runCatching { loginManager?.cancelLogin() }
        start(ctx, m)
    }

    fun logout(ctx: Context) {
        appCtx = ctx.applicationContext
        val lm = ensureLoginManager(ctx)
        synchronized(stateLock) {
            if (manualLogoutPending) return
            manualLogoutResetRunnable?.let { mainHandler.removeCallbacks(it) }
            manualLogoutResetRunnable = null
            isManualLogout = true
            manualLogoutPending = true
            cancelAutoRetryLocked()
            disarmAutoLoginTimeoutLocked()
            disarmHandshakeTimeoutLocked()
            stopPollingLocked()
            qrRequestInFlight = false
            qrHandshakeInFlight = false
            qrFallbackAutoLoginTried = false
            autoLoginInFlight = false
            state = state.copy(
                running = false,
                loggingOut = true,
                text = "正在退出登录…",
            )
            if (lm == null) {
            } else {
                armLogoutTimeoutLocked(ctx)
            }
        }
        if (lm == null) {
            finishManualLogout(ctx)
            return
        }
        val taskId = System.currentTimeMillis()
        Thread({
            try {
                lm.logout(taskId)
                Log.i(TAG, "manual logout requested taskId=$taskId")
            } catch (t: Throwable) {
                Log.w(TAG, "lm.logout threw: ${t.message}")
                finishManualLogout(ctx)
            }
        }, "wxce-logout").apply { isDaemon = true }.start()
    }

    private fun finishManualLogout(ctx: Context?) {
        val prevUsername: String?
        synchronized(stateLock) {
            if (!manualLogoutPending) return
            manualLogoutPending = false
            disarmLogoutTimeoutLocked()
            prevUsername = state.username
        }
        val alita = KernelSmoke.alitaContext
        val um = alita?.userManager
        if (um != null) {
            val targets = LinkedHashSet<String>()
            prevUsername?.takeIf { it.isNotBlank() }?.let { targets.add(it) }
            val userList = runCatching { um.userList }.getOrNull()
            if (userList != null) {
                for (i in 0 until userList.userCount) {
                    val uname = runCatching { userList.getUser(i)?.username }.getOrNull()
                    if (!uname.isNullOrBlank()) targets.add(uname)
                }
            }
            targets.forEach { uname ->
                runCatching { um.deleteUser(uname) }
            }
        }
        WxLocalCache.clearSessionAndConversations(ctx ?: appCtx)
        synchronized(stateLock) {
            state = State(
                phase = AuthPhase.LOGGED_OUT,
                loggedIn = false,
                loggingOut = false,
                kickedOut = false,
                text = "已退出登录",
                logoutNotice = "已安全退出当前微信账号，点击下方可重新扫码登录",
            )
            manualLogoutResetRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    synchronized(stateLock) {
                        if (manualLogoutResetRunnable === this) {
                            manualLogoutResetRunnable = null
                            isManualLogout = false
                        }
                    }
                }
            }
            manualLogoutResetRunnable = r
            mainHandler.postDelayed(r, 1500L)
        }
        onLoggedOut?.invoke(false, "已退出登录")
    }

    fun cancel() {
        synchronized(stateLock) {
            cancelAutoRetryLocked()
            disarmAutoLoginTimeoutLocked()
            disarmHandshakeTimeoutLocked()
            stopPollingLocked()
            qrRequestInFlight = false
            qrHandshakeInFlight = false
            qrFallbackAutoLoginTried = false
            state = state.copy(running = false, text = "已取消")
        }
        runCatching { loginManager?.cancelLogin() }
    }

    private fun invalidateStateLocked(
        phase: AuthPhase,
        code: Int,
        reason: String,
        kicked: Boolean,
    ): Pair<Boolean, String>? {
        if (isManualLogout) return null
        val wasLoggedIn = state.loggedIn
        val alreadySame = !state.loggedIn && state.phase == phase && state.errorMessage == reason
        cancelAutoRetryLocked()
        disarmAutoLoginTimeoutLocked()
        disarmHandshakeTimeoutLocked()
        disarmLogoutTimeoutLocked()
        stopPollingLocked()
        qrRequestInFlight = false
        qrHandshakeInFlight = false
        qrFallbackAutoLoginTried = false
        autoLoginInFlight = false
        val ilink = isIlinkRelatedError(code, reason)
        state = state.copy(
            running = false,
            loggedIn = false,
            loggingOut = false,
            kickedOut = kicked || state.kickedOut,
            logoutNotice = reason,
            fromCache = false,
            offlineDeferred = false,
            phase = phase,
            errorCode = code,
            errorMessage = reason,
            isIlinkError = ilink,
            text = reason,
        )
        return if (wasLoggedIn || !alreadySame) (kicked to reason) else null
    }

    private fun handleSessionInvalidated(
        phase: AuthPhase,
        code: Int,
        reason: String,
        kicked: Boolean = (phase == AuthPhase.KICKED_OUT),
    ) {
        val notify = synchronized(stateLock) {
            invalidateStateLocked(phase, code, reason, kicked)
        } ?: return
        WxLocalCache.clearSessionAndConversations(appCtx)
        onLoggedOut?.invoke(notify.first, notify.second)
    }

    private fun isIlinkRelatedError(code: Int, msg: String?): Boolean {
        val lower = msg?.lowercase().orEmpty()
        return lower.contains("ilink") || lower.contains("cert") || lower.contains("auth") ||
            code == ILINK_AUTH_FAIL || code == ILINK_AUTH_FAIL_ALT ||
            code == -3001 || code == -3002 || code == -10001
    }

    private fun formatUnifyError(action: String, e: AlitaUnifyErrorEntity.UnifyError?): Pair<Int, String> {
        val code = e?.errorCode ?: -1
        val raw = e?.content?.trim().orEmpty()
        val readable = when {
            code == ILINK_AUTH_FAIL || code == ILINK_AUTH_FAIL_ALT ->
                "设备 iLink 鉴权失败，请检查证书配置 ($code)"
            raw.isNotBlank() -> "$raw ($code)"
            code == -100 -> "账号已在其他设备退出或凭据失效，请重新扫码 (-100)"
            code == -2023 -> "账号已解绑或被踢下线，请重新扫码 (-2023)"
            code == 406 -> "登录状态未就绪，请重试 (406)"
            code == -1 -> "${action}失败，请检查网络"
            else -> "${action}失败 (错误码 $code)"
        }
        return code to readable
    }

    private fun cancelAutoRetryLocked() {
        autoRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        autoRetryRunnable = null
    }

    private fun armAutoLoginTimeoutLocked(ctx: Context) {
        disarmAutoLoginTimeoutLocked()
        val r = object : Runnable {
            override fun run() {
                val ls = runCatching { loginManager?.loginState }.getOrNull()
                val online = isNetworkOnline(ctx)
                var shouldTryAuto = false
                var invalidate = false
                synchronized(stateLock) {
                    if (autoLoginTimeoutRunnable !== this || !autoLoginInFlight) return
                    autoLoginTimeoutRunnable = null
                    autoLoginInFlight = false
                    Log.w(TAG, "autoLogin timeout after ${AUTO_LOGIN_TIMEOUT_MS}ms, current loginState=$ls")
                    when {
                        ls == AlitaDefineEntity.LoginState.kLoginStateLoggedIn -> {
                            shouldTryAuto = true
                        }
                        !online -> {
                            state = state.copy(
                                running = false,
                                offlineDeferred = true,
                                text = "当前网络未连接，恢复后自动重连",
                            )
                        }
                        else -> {
                            invalidate = true
                        }
                    }
                }
                if (shouldTryAuto) {
                    tryAutoLogin(ctx, resetRetry = true)
                } else if (invalidate) {
                    handleSessionInvalidated(
                        phase = AuthPhase.ERROR,
                        code = -408,
                        reason = "自动登录超时，请重试或重新扫码",
                        kicked = false,
                    )
                }
            }
        }
        autoLoginTimeoutRunnable = r
        mainHandler.postDelayed(r, AUTO_LOGIN_TIMEOUT_MS)
    }

    private fun disarmAutoLoginTimeoutLocked() {
        autoLoginTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        autoLoginTimeoutRunnable = null
    }

    private fun armLogoutTimeoutLocked(ctx: Context) {
        disarmLogoutTimeoutLocked()
        val r = object : Runnable {
            override fun run() {
                synchronized(stateLock) {
                    if (logoutTimeoutRunnable !== this) return
                    logoutTimeoutRunnable = null
                }
                Log.w(TAG, "manual logout callback timeout, fallback finishManualLogout")
                finishManualLogout(ctx)
            }
        }
        logoutTimeoutRunnable = r
        mainHandler.postDelayed(r, LOGOUT_TIMEOUT_MS)
    }

    private fun disarmLogoutTimeoutLocked() {
        logoutTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        logoutTimeoutRunnable = null
    }

    private fun isLoginInFlightLocked(): Boolean =
        autoLoginInFlight || qrRequestInFlight || qrHandshakeInFlight || state.loggedIn

    private fun armHandshakeTimeoutLocked(
        resetGrace: Boolean = true,
        delayMs: Long = HANDSHAKE_TIMEOUT_MS,
    ) {
        disarmHandshakeTimeoutLocked(resetGrace = resetGrace)
        val r = object : Runnable {
            override fun run() {
                val ctx = appCtx
                val ls = runCatching { loginManager?.loginState }.getOrNull()
                var shouldTryAuto = false
                var extendedGrace = false
                var timedOutInLoggingIn = false
                synchronized(stateLock) {
                    if (handshakeTimeoutRunnable !== this) return
                    if (state.loggedIn) {
                        disarmHandshakeTimeoutLocked()
                        return
                    }
                    if (ls == AlitaDefineEntity.LoginState.kLoginStateLoggedIn && ctx != null) {
                        disarmHandshakeTimeoutLocked()
                        qrHandshakeInFlight = false
                        shouldTryAuto = true
                    } else if (ls == AlitaDefineEntity.LoginState.kLoginStateLoggingIn) {
                        if (!handshakeGraceExtended) {
                            handshakeGraceExtended = true
                            state = state.copy(text = "正在同步账号数据，请稍候…")
                            armHandshakeTimeoutLocked(resetGrace = false, delayMs = HANDSHAKE_TIMEOUT_MS)
                            extendedGrace = true
                        } else {
                            disarmHandshakeTimeoutLocked()
                            qrRequestInFlight = false
                            qrHandshakeInFlight = false
                            state = state.copy(
                                running = false,
                                phase = AuthPhase.ERROR,
                                errorCode = -408,
                                errorMessage = "登录握手超时，请检查网络或重新扫码",
                                text = "登录握手超时",
                            )
                            timedOutInLoggingIn = true
                        }
                    }
                }
                if (extendedGrace) {
                    Log.i(TAG, "handshake timeout while native is LoggingIn, extend grace period once")
                    return
                }
                if (timedOutInLoggingIn) return
                if (shouldTryAuto && ctx != null) {
                    tryAutoLogin(ctx, resetRetry = true)
                    return
                }
                val hasUser = runCatching {
                    (KernelSmoke.alitaContext?.userManager?.userList?.userCount ?: 0) > 0
                }.getOrDefault(false)
                var fallbackTry = false
                synchronized(stateLock) {
                    if (state.loggedIn) {
                        disarmHandshakeTimeoutLocked()
                        return
                    }
                    if (hasUser && !qrFallbackAutoLoginTried && ctx != null) {
                        Log.i(TAG, "handshake timeout but local user exists, fallback tryAutoLogin")
                        disarmHandshakeTimeoutLocked()
                        qrHandshakeInFlight = false
                        qrFallbackAutoLoginTried = true
                        fallbackTry = true
                    } else {
                        disarmHandshakeTimeoutLocked()
                        qrRequestInFlight = false
                        qrHandshakeInFlight = false
                        state = state.copy(
                            running = false,
                            phase = AuthPhase.ERROR,
                            errorCode = -408,
                            errorMessage = "登录握手超时，请检查网络或重新扫码",
                            text = "登录握手超时",
                        )
                    }
                }
                if (fallbackTry && ctx != null) {
                    tryAutoLogin(ctx, resetRetry = true)
                }
            }
        }
        handshakeTimeoutRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun disarmHandshakeTimeoutLocked(resetGrace: Boolean = true) {
        handshakeTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        handshakeTimeoutRunnable = null
        if (resetGrace) {
            handshakeGraceExtended = false
        }
    }

    private fun startPolling() {
        val shouldDispatch = synchronized(stateLock) {
            stopPollingLocked()
            polling = true
            pollErrorCount = 0
            preparePollLocked()
        }
        if (shouldDispatch) {
            dispatchPoll()
        }
    }

    private fun pollOnce() {
        val shouldDispatch = synchronized(stateLock) {
            preparePollLocked()
        }
        if (shouldDispatch) {
            dispatchPoll()
        }
    }

    private fun preparePollLocked(): Boolean {
        if (!polling || !state.running || state.loggedIn || qrHandshakeInFlight) return false
        val now = System.currentTimeMillis()
        val elapsed = now - lastPollMs
        if (elapsed < 1000L) {
            pollRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { dispatchPoll() }
            pollRunnable = r
            mainHandler.postDelayed(r, 1000L - elapsed)
            return false
        }
        return true
    }

    private fun handlePollExceptionLocked(reason: String) {
        pollErrorCount++
        if (pollErrorCount >= MAX_POLL_ERRORS) {
            stopPollingLocked()
            state = state.copy(
                running = false,
                phase = AuthPhase.ERROR,
                errorCode = -1,
                errorMessage = "二维码状态检查失败：$reason",
                text = "二维码状态检查失败",
            )
        } else {
            val backoffMs = (1000L * pollErrorCount).coerceAtMost(5000L)
            pollRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { dispatchPoll() }
            pollRunnable = r
            mainHandler.postDelayed(r, backoffMs)
        }
    }

    private fun dispatchPoll() {
        val reqTaskId: Long
        val curMode: Mode
        val lm: LoginManager
        synchronized(stateLock) {
            if (!polling || !state.running || state.loggedIn || qrHandshakeInFlight) return
            val mgr = loginManager
            if (mgr == null) {
                handlePollExceptionLocked("登录管理器未就绪")
                return
            }
            val now = System.currentTimeMillis()
            lastPollMs = now
            reqTaskId = maxOf(now, pollTaskId + 1L)
            pollTaskId = reqTaskId
            curMode = mode
            lm = mgr
        }
        try {
            when (curMode) {
                Mode.WATCH_BIND -> lm.checkBindQrCodeState(reqTaskId)
                Mode.LOGIN_QR -> lm.checkLoginQrCodeState(reqTaskId)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "poll error: ${t.message}")
            synchronized(stateLock) {
                if (polling && state.running && !state.loggedIn && !qrHandshakeInFlight) {
                    handlePollExceptionLocked(t.message ?: "轮询异常")
                }
            }
        }
    }

    private fun stopPollingLocked() {
        polling = false
        pollRunnable?.let { mainHandler.removeCallbacks(it) }
        pollRunnable = null
    }

    private fun onQrReady(expectedTaskId: Long, path: String?, url: String?) {
        Thread({
            val stillValidBeforeDecode = synchronized(stateLock) {
                expectedTaskId == qrTaskId && qrRequestInFlight && !state.loggedIn
            }
            if (!stillValidBeforeDecode) return@Thread
            var bmp: android.graphics.Bitmap? = null
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.exists()) {
                    bmp = runCatching { android.graphics.BitmapFactory.decodeFile(path) }.getOrNull()
                }
            }
            if (bmp == null && !url.isNullOrBlank()) {
                bmp = encodeQr(url)
            }
            val qrContent = url ?: path ?: ""
            val dir = cacheDir
            if (dir != null && qrContent.isNotEmpty()) {
                val validForSave = synchronized(stateLock) {
                    expectedTaskId == qrTaskId && qrRequestInFlight && !state.loggedIn
                }
                if (validForSave) {
                    runCatching { QrBitmap.save(dir, "bind_qr.png", qrContent) }
                }
            }
            onMain {
                val shouldStartPoll = synchronized(stateLock) {
                    if (expectedTaskId != qrTaskId || !qrRequestInFlight || state.loggedIn) {
                        Log.i(TAG, "ignore stale onQrReady task=$expectedTaskId cur=$qrTaskId inFlight=$qrRequestInFlight loggedIn=${state.loggedIn}")
                        return@onMain
                    }
                    qrRequestInFlight = false
                    state = state.copy(
                        running = true,
                        phase = AuthPhase.NEED_LOGIN,
                        text = "请用手机微信扫码登录",
                        qrText = path,
                        qrUrl = url,
                        qrImagePath = null,
                        qrBitmap = bmp,
                        qrExpired = false,
                        errorMessage = null,
                        errorCode = 0,
                    )
                    true
                }
                if (shouldStartPoll) {
                    startPolling()
                }
            }
        }, "wxce-qr-decode").apply { isDaemon = true }.start()
    }

    private fun encodeQr(content: String): android.graphics.Bitmap? = runCatching {
        val size = 640
        val m = com.google.zxing.qrcode.QRCodeWriter()
            .encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
        android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565).also { b ->
            val pixels = IntArray(size * size)
            for (y in 0 until size) for (x in 0 until size) {
                pixels[y * size + x] = if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
            b.setPixels(pixels, 0, size, 0, 0, size, size)
        }
    }.getOrNull()

    private fun handleGetQrCodeResult(
        action: String,
        taskId: Long,
        code: Int,
        msg: String?,
        path: String?,
        url: String?,
    ) {
        onMain {
            val valid = synchronized(stateLock) {
                taskId == qrTaskId && qrRequestInFlight && !state.loggedIn
            }
            if (!valid) {
                Log.i(TAG, "ignore stale qr callback task=$taskId cur=$qrTaskId inFlight=$qrRequestInFlight loggedIn=${state.loggedIn}")
                return@onMain
            }
            if (code == 0) {
                onQrReady(taskId, path, url)
            } else {
                synchronized(stateLock) {
                    if (taskId != qrTaskId || !qrRequestInFlight || state.loggedIn) return@onMain
                    qrRequestInFlight = false
                    val reason = msg?.ifBlank { null } ?: "${action}失败 ($code)"
                    state = state.copy(
                        running = false,
                        phase = AuthPhase.ERROR,
                        errorCode = code,
                        errorMessage = reason,
                        isIlinkError = isIlinkRelatedError(code, msg),
                        text = reason,
                    )
                }
            }
        }
    }

    private val callback = object : LoginManager.Callback {

        override fun onGetBindQrCodeComplete(taskId: Long, code: Int, msg: String?, path: String?, url: String?) {
            Log.i(TAG, "onGetBindQrCodeComplete task=$taskId code=$code msg=$msg")
            handleGetQrCodeResult("获取绑定二维码", taskId, code, msg, path, url)
        }

        override fun onGetLoginQrCodeComplete(taskId: Long, code: Int, msg: String?, path: String?, url: String?) {
            Log.i(TAG, "onGetLoginQrCodeComplete task=$taskId code=$code msg=$msg")
            handleGetQrCodeResult("获取登录二维码", taskId, code, msg, path, url)
        }

        override fun onCheckBindQrCodeStateComplete(
            taskId: Long, code: Int, msg: String?,
            status: AlitaDefineEntity.LoginQrCodeNotifyStatus?,
            nickname: String?, avatar: String?, avatarUrl: String?, username: String?,
        ) = onMain {
            if (pollTaskId != 0L && taskId != 0L && taskId != pollTaskId) return@onMain
            onQrState("bind", code, msg, status, nickname, username, avatarUrl, fromPush = false)
        }

        override fun onCheckLoginQrCodeStateComplete(
            taskId: Long, code: Int, msg: String?,
            status: AlitaDefineEntity.LoginQrCodeNotifyStatus?,
            nickname: String?, avatar: String?, avatarUrl: String?, username: String?,
        ) = onMain {
            if (pollTaskId != 0L && taskId != 0L && taskId != pollTaskId) return@onMain
            onQrState("login", code, msg, status, nickname, username, avatarUrl, fromPush = false)
        }

        private fun onQrState(
            tag: String,
            code: Int,
            msg: String?,
            status: AlitaDefineEntity.LoginQrCodeNotifyStatus?,
            nickname: String?,
            username: String? = null,
            avatarUrl: String? = null,
            fromPush: Boolean = false,
        ) {
            val cleanUser = username?.takeIf { it.isNotBlank() }
            val cleanNick = nickname?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            val cleanAvatar = avatarUrl?.takeIf { it.startsWith("http") }

            var shouldPoll = false
            var doConfirmedHandshake = false
            var curMode = Mode.WATCH_BIND

            synchronized(stateLock) {
                if (state.loggedIn || qrHandshakeInFlight) {
                    Log.i(TAG, "ignore qr state[$tag] during handshake/loggedIn: status=$status code=$code")
                    return
                }
                if (!polling && status != AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusConfirmed) {
                    return
                }
                Log.i(TAG, "qr state[$tag] code=$code status=$status nickname=$nickname username=$username")
                when (status) {
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusWait -> {
                        pollErrorCount = 0
                        shouldPoll = !fromPush
                    }
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusScaned -> {
                        pollErrorCount = 0
                        val who = cleanNick ?: "手机微信"
                        state = state.copy(
                            text = "$who 已扫码，请在手机确认",
                            username = cleanUser ?: state.username,
                            nickname = cleanNick ?: state.nickname,
                            avatarUrl = cleanAvatar ?: state.avatarUrl,
                        )
                        shouldPoll = !fromPush
                    }
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusConfirmed -> {
                        stopPollingLocked()
                        qrHandshakeInFlight = true
                        state = state.copy(
                            running = true,
                            text = "手机已确认，正在登录…",
                            username = cleanUser ?: state.username,
                            nickname = cleanNick ?: state.nickname,
                            avatarUrl = cleanAvatar ?: state.avatarUrl,
                        )
                        armHandshakeTimeoutLocked(resetGrace = true)
                        curMode = mode
                        doConfirmedHandshake = true
                    }
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusExpired -> {
                        stopPollingLocked()
                        state = state.copy(
                            running = false,
                            qrExpired = true,
                            text = "二维码已过期，请点击刷新",
                        )
                    }
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusCancel -> {
                        stopPollingLocked()
                        state = state.copy(
                            running = false,
                            qrExpired = true,
                            text = "手机端已取消登录，请刷新二维码",
                        )
                    }
                    AlitaDefineEntity.LoginQrCodeNotifyStatus.kLoginQrCodeNotifyStatusError -> {
                        if (code == 404 || code == 0) {
                            shouldPoll = !fromPush
                        } else {
                            pollErrorCount++
                            if (pollErrorCount >= MAX_POLL_ERRORS) {
                                stopPollingLocked()
                                val reason = msg?.ifBlank { null } ?: "二维码状态检查失败 ($code)"
                                state = state.copy(
                                    running = false,
                                    phase = AuthPhase.ERROR,
                                    errorCode = code,
                                    errorMessage = reason,
                                    isIlinkError = isIlinkRelatedError(code, msg),
                                    text = reason,
                                )
                            } else {
                                shouldPoll = !fromPush
                            }
                        }
                    }
                    else -> Unit
                }
            }

            if (shouldPoll) {
                pollOnce()
            }
            if (doConfirmedHandshake) {
                val curLs = runCatching { loginManager?.loginState }.getOrNull()
                if (curLs == AlitaDefineEntity.LoginState.kLoginStateLoggedIn) {
                    Log.i(TAG, "qr confirmed and native already LoggedIn, finalize directly")
                    synchronized(stateLock) {
                        disarmHandshakeTimeoutLocked()
                        qrHandshakeInFlight = false
                    }
                    appCtx?.let { tryAutoLogin(it, resetRetry = true) }
                    return
                }
                a5.a.f = if (curMode == Mode.WATCH_BIND) 2 else 1
                runCatching {
                    if (curMode == Mode.WATCH_BIND) loginManager?.loginByBindQrCode(0L)
                    else loginManager?.loginByLoginQrCode(0L)
                }.onFailure { t ->
                    synchronized(stateLock) {
                        disarmHandshakeTimeoutLocked()
                        qrHandshakeInFlight = false
                        state = state.copy(
                            running = false,
                            phase = AuthPhase.ERROR,
                            errorMessage = "发起登录握手失败：${t.message}",
                            text = "登录握手失败",
                        )
                    }
                }
            }
        }

        override fun onLoginStateChangeEvent(
            s: AlitaDefineEntity.LoginState?, nickname: String?, avatarUrl: String?,
            err: AlitaUnifyErrorEntity.UnifyError?,
        ) {
            onMain {
                Log.i(TAG, "loginState=$s nickname=$nickname err=$err loggedIn=${state.loggedIn} manualLogout=$isManualLogout")
                if (s == null) return@onMain
                val cleanNick = nickname?.takeIf { it.isNotBlank() && !it.startsWith("http") }
                val cleanAvatar = avatarUrl?.takeIf { it.startsWith("http") }

                when (s) {
                    AlitaDefineEntity.LoginState.kLoginStateIdle -> {
                        val shouldVerify = synchronized(stateLock) {
                            state.loggedIn && !state.fromCache && !autoLoginInFlight && !isManualLogout
                        }
                        if (shouldVerify) {
                            appCtx?.let { verifySession(it, force = true) }
                        }
                    }
                    AlitaDefineEntity.LoginState.kLoginStateLoggingIn -> {
                        synchronized(stateLock) {
                            clearManualLogoutFlagsLocked()
                            state = state.copy(
                                running = true,
                                loggingOut = false,
                                loginState = s.toString(),
                                text = "正在登录…",
                                nickname = cleanNick ?: state.nickname,
                                avatarUrl = cleanAvatar ?: state.avatarUrl,
                            )
                        }
                    }
                    AlitaDefineEntity.LoginState.kLoginStateLoggingOut -> {
                        synchronized(stateLock) {
                            if (!isManualLogout && state.loggedIn) {
                                state = state.copy(
                                    loggingOut = true,
                                    loginState = s.toString(),
                                    text = "账号正在退出…",
                                )
                            }
                        }
                    }
                    AlitaDefineEntity.LoginState.kLoginStateLoggedIn -> {
                        val alita = KernelSmoke.alitaContext
                        val users = runCatching { alita?.userManager?.userList }.getOrNull()
                        val u = if (users != null && users.userCount > 0) users.getUser(0) else null
                        val userUsername = u?.username?.takeIf { it.isNotBlank() }
                        val userNick = u?.nickname?.takeIf { it.isNotBlank() && !it.startsWith("http") }
                        val userAvatar = u?.avatarUrl?.takeIf { it.startsWith("http") }

                        synchronized(stateLock) {
                            clearManualLogoutFlagsLocked()
                            cancelAutoRetryLocked()
                            disarmAutoLoginTimeoutLocked()
                            disarmHandshakeTimeoutLocked()
                            stopPollingLocked()
                            qrRequestInFlight = false
                            qrHandshakeInFlight = false
                            qrFallbackAutoLoginTried = false
                            autoLoginInFlight = false
                            state = state.copy(
                                running = false,
                                phase = AuthPhase.LOGGED_IN,
                                loggedIn = true,
                                loggingOut = false,
                                kickedOut = false,
                                logoutNotice = null,
                                fromCache = false,
                                offlineDeferred = false,
                                errorCode = 0,
                                errorMessage = null,
                                isIlinkError = false,
                                loginState = s.toString(),
                                text = "已登录",
                                username = userUsername ?: state.username,
                                nickname = cleanNick ?: userNick ?: state.nickname,
                                avatarUrl = cleanAvatar ?: userAvatar ?: state.avatarUrl,
                            )
                        }
                        alita?.let { onLoggedIn?.invoke(it) }
                    }
                    AlitaDefineEntity.LoginState.kLoginStateKickedOut -> {
                        val (code, reason) = if (err != null && err.errorCode != 0) {
                            formatUnifyError("账号下线", err)
                        } else {
                            -100 to "账号已在手机或其他设备退出登录"
                        }
                        handleSessionInvalidated(AuthPhase.KICKED_OUT, code, reason, kicked = true)
                    }
                    AlitaDefineEntity.LoginState.kLoginStateExpired -> {
                        if (!isNetworkOnline()) {
                            synchronized(stateLock) {
                                state = state.copy(
                                    running = false,
                                    offlineDeferred = true,
                                    text = "网络波动，恢复后将自动重连",
                                )
                            }
                            return@onMain
                        }
                        val (code, reason) = if (err != null && err.errorCode != 0) {
                            formatUnifyError("登录态过期", err)
                        } else {
                            -101 to "登录态已过期，请重新扫码登录"
                        }
                        handleSessionInvalidated(
                            AuthPhase.ERROR,
                            code,
                            reason,
                            kicked = (code == -100 || code == -2023),
                        )
                    }
                    AlitaDefineEntity.LoginState.kLoginStateLoggedOut -> {
                        val online = isNetworkOnline()
                        var finishManual = false
                        var invalidateArgs: Triple<AuthPhase, Int, String>? = null
                        var invalidateKicked = false

                        synchronized(stateLock) {
                            if (isManualLogout) {
                                finishManual = manualLogoutPending
                            } else {
                                val wasLoggedIn = state.loggedIn
                                if (!wasLoggedIn && isLoginInFlightLocked() && (err == null || err.errorCode == 0)) {
                                    return@onMain
                                }
                                if (wasLoggedIn && !online) {
                                    state = state.copy(running = false, offlineDeferred = true)
                                    return@onMain
                                }
                                val (code, reason) = if (err != null && err.errorCode != 0) {
                                    formatUnifyError("账号退出", err)
                                } else if (wasLoggedIn) {
                                    -100 to "账号已在手机或其他设备退出登录"
                                } else {
                                    0 to "账号已退出登录"
                                }
                                val targetPhase = if (wasLoggedIn) AuthPhase.KICKED_OUT else AuthPhase.LOGGED_OUT
                                invalidateArgs = Triple(targetPhase, code, reason)
                                invalidateKicked = wasLoggedIn
                            }
                        }

                        if (finishManual) {
                            finishManualLogout(appCtx)
                            return@onMain
                        }
                        invalidateArgs?.let { (p, c, r) ->
                            handleSessionInvalidated(p, c, r, kicked = invalidateKicked)
                        }
                    }
                }
            }
        }

        override fun onAutoLoginComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) {
            onMain {
                val online = isNetworkOnline()
                var shouldInvalidate = false
                var invalidatePhase = AuthPhase.ERROR
                var invalidateCode = 0
                var invalidateReason = ""

                synchronized(stateLock) {
                    autoLoginInFlight = false
                    disarmAutoLoginTimeoutLocked()
                    if (e == null || e.errorCode == 0) return@onMain
                    val (code, reason) = formatUnifyError("自动登录", e)
                    Log.w(TAG, "onAutoLoginComplete failed code=$code reason=$reason retry=$autoRetryCount")

                    if (!online) {
                        state = state.copy(
                            running = false,
                            offlineDeferred = true,
                            text = "当前离线，待网络恢复自动重连",
                        )
                        return@onMain
                    }

                    val isHardAuthReject = code == -100 || code == -101 || code == -106 ||
                        code == -2023 || isIlinkRelatedError(code, e.content)
                    if (!isHardAuthReject && autoRetryCount < MAX_AUTO_RETRY && !pendingAutoUser.isNullOrBlank()) {
                        autoRetryCount++
                        state = state.copy(
                            running = true,
                            text = "自动登录重试中 ($autoRetryCount/$MAX_AUTO_RETRY)…",
                        )
                        cancelAutoRetryLocked()
                        val r = Runnable {
                            appCtx?.let { tryAutoLogin(it, resetRetry = false) }
                        }
                        autoRetryRunnable = r
                        mainHandler.postDelayed(r, AUTO_RETRY_DELAY_MS)
                        return@onMain
                    }

                    val isHardKicked = code == -100 || code == -2023
                    invalidatePhase = if (isHardKicked) AuthPhase.KICKED_OUT else AuthPhase.ERROR
                    invalidateCode = code
                    invalidateReason = reason
                    shouldInvalidate = true
                }

                if (shouldInvalidate) {
                    handleSessionInvalidated(
                        phase = invalidatePhase,
                        code = invalidateCode,
                        reason = invalidateReason,
                        kicked = (invalidatePhase == AuthPhase.KICKED_OUT || invalidateCode == -100 || invalidateCode == -2023),
                    )
                }
            }
        }

        override fun onLoginByBindQrCodeComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) =
            onMain { handleQrHandshakeResult("绑定登录", e) }

        override fun onLoginByLoginQrCodeComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) =
            onMain { handleQrHandshakeResult("扫码登录", e) }

        override fun onLoginByIlinkComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) =
            onMain { handleQrHandshakeResult("iLink 登录", e) }

        override fun onLoginByPasswordComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) =
            onMain { handleQrHandshakeResult("密码登录", e) }

        override fun onLoginBySmsCodeComplete(t: Long, e: AlitaUnifyErrorEntity.UnifyError?) =
            onMain { handleQrHandshakeResult("验证码登录", e) }

        override fun onPushLoginComplete(
            t: Long, ext: AlitaLoginEntity.PushLoginExtInfo?, e: AlitaUnifyErrorEntity.UnifyError?,
        ) = onMain { handleQrHandshakeResult("推送登录", e) }

        private fun handleQrHandshakeResult(name: String, e: AlitaUnifyErrorEntity.UnifyError?) {
            val ctx = appCtx
            val curLs = runCatching { loginManager?.loginState }.getOrNull()
            val alreadyLoggedIn = synchronized(stateLock) {
                state.loggedIn || curLs == AlitaDefineEntity.LoginState.kLoginStateLoggedIn
            }
            if (alreadyLoggedIn) {
                Log.i(TAG, "$name result ignored/finalized: already loggedIn (curLs=$curLs, err=${e?.errorCode})")
                val needFinalize = synchronized(stateLock) {
                    disarmHandshakeTimeoutLocked()
                    qrRequestInFlight = false
                    qrHandshakeInFlight = false
                    !state.loggedIn
                }
                if (needFinalize && ctx != null) {
                    tryAutoLogin(ctx, resetRetry = true)
                }
                return
            }
            if (e == null || e.errorCode == 0) {
                Log.i(TAG, "$name complete ok, awaiting LoggedIn event (curLs=$curLs)")
                mainHandler.postDelayed({
                    if (!state.loggedIn) {
                        appCtx?.let { verifySession(it, force = true) }
                    }
                }, 600L)
                return
            }
            if (curLs == AlitaDefineEntity.LoginState.kLoginStateLoggingIn) {
                Log.i(TAG, "$name got code=${e.errorCode} while native is LoggingIn, keep waiting")
                mainHandler.postDelayed({
                    if (!state.loggedIn) {
                        appCtx?.let { verifySession(it, force = true) }
                    }
                }, 800L)
                return
            }
            val (code, reason) = formatUnifyError(name, e)
            val ilinkErr = isIlinkRelatedError(code, e.content)
            Log.w(TAG, "$name failed: $reason (curLs=$curLs)")
            val hasUser = runCatching {
                (KernelSmoke.alitaContext?.userManager?.userList?.userCount ?: 0) > 0
            }.getOrDefault(false)
            var fallbackTry = false
            synchronized(stateLock) {
                disarmHandshakeTimeoutLocked()
                qrRequestInFlight = false
                qrHandshakeInFlight = false
                if (!ilinkErr && hasUser && !qrFallbackAutoLoginTried && ctx != null) {
                    Log.i(TAG, "$name failed with local user present, auto-fallback tryAutoLogin once")
                    qrFallbackAutoLoginTried = true
                    state = state.copy(
                        running = true,
                        phase = AuthPhase.CHECKING,
                        errorCode = 0,
                        errorMessage = null,
                        text = "正在完成登录…",
                    )
                    fallbackTry = true
                } else {
                    state = state.copy(
                        running = false,
                        phase = AuthPhase.ERROR,
                        errorCode = code,
                        errorMessage = reason,
                        isIlinkError = ilinkErr,
                        text = reason,
                    )
                }
            }
            if (fallbackTry && ctx != null) {
                mainHandler.postDelayed({
                    tryAutoLogin(ctx, resetRetry = true)
                }, 400L)
            }
        }

        override fun onGetLoginSmsCodeComplete(t: Long, c: Int, m: String?) = Unit
        override fun onLoginAttrChangeEvent(a: AlitaLoginEntity.LoginAttr?) = Unit
        override fun onLoginQrCodeStateChangeEvent(
            s: AlitaDefineEntity.LoginQrCodeNotifyStatus?,
            nickname: String?,
            avatar: String?,
            avatarUrl: String?,
            username: String?,
        ) = onMain {
            if (s != null) {
                onQrState("push", 0, null, s, nickname, username, avatarUrl, fromPush = true)
            }
        }
        override fun onLogoutComplete(t: Long, c: Int, m: String?) {
            onMain {
                Log.i(TAG, "onLogoutComplete task=$t code=$c msg=$m manualPending=$manualLogoutPending")
                val (pending, loggedIn) = synchronized(stateLock) {
                    manualLogoutPending to state.loggedIn
                }
                if (pending) {
                    finishManualLogout(appCtx)
                } else if (c == 0 && loggedIn) {
                    handleSessionInvalidated(
                        phase = AuthPhase.KICKED_OUT,
                        code = -100,
                        reason = "账号已退出登录",
                        kicked = true,
                    )
                }
            }
        }
        override fun onSetPushAutoLoginStateComplete(t: Long, c: Int, m: String?) = Unit
    }
}
