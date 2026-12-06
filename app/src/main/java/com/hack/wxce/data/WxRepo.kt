package com.hack.wxce.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import com.hack.wxce.audio.VoiceEngine
import com.hack.wxce.keepalive.AppForegroundTracker
import com.hack.wxce.keepalive.KeepAliveManager
import com.hack.wxce.keepalive.MessageNotifier
import com.hack.wxce.login.LoginFlow
import com.hack.wxce.media.AvatarLoader
import com.hack.wxce.media.MediaBitmapLoader
import com.hack.wxce.media.OutgoingImagePrep
import com.hack.wxce.media.StickerLoader
import com.hack.wxce.msg.WxMessageApi
import com.hack.wxce.msg.stripGroupSenderPrefix
import com.hack.wxce.spoof.BuildSpoofer
import com.hack.wxce.spoof.IlinkStore
import com.hack.wxce.spoof.KernelEnv
import com.hack.wxce.spoof.KernelSmoke
import com.hack.wxce.spoof.StableDeviceId
import com.tencent.wechat.alita.interfaces.Application
import com.tencent.wechat.alita.interfaces.AvatarManager
import com.tencent.wechat.alita.interfaces.ConversationManager
import com.tencent.wechat.alita.interfaces.EmojiManager
import com.tencent.wechat.alita.proto.entity.AlitaApplicationEntity
import com.tencent.wechat.alita.proto.entity.AlitaConfigEntity
import com.tencent.wechat.alita.proto.entity.AlitaConversationEntity
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import com.tencent.wechat.alita.proto.entity.AlitaEmojiEntity
import com.tencent.wechat.alita.proto.entity.AlitaMessageEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object WxRepo {

    private const val TAG = "WxRepo"
    private const val PREFS_NAME = "wxce_ui_prefs"
    private const val KEY_NOTIFY = "notify_enabled"
    private const val KEY_NOTIFY_SOUND = "notify_sound"
    private const val KEY_VIBRATE = "vibrate_new_msg"
    private const val KEY_DND = "do_not_disturb"
    private const val KEY_SQUARE_SCREEN = "square_screen_mode"

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var mediaWorkerThread: Thread? = null

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-repo").apply {
            isDaemon = true
            workerThread = this
        }
    }
    private val mediaWorker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wxce-repo-media").apply {
            isDaemon = true
            mediaWorkerThread = this
        }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bootstrapped = AtomicBoolean(false)
    private val listenersAttached = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val fallbackTaskSeq = AtomicLong(0L)

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var activeConversationId: String? = null

    @Volatile
    private var lastSentConvId: String? = null

    private val nameCache = ConcurrentHashMap<String, String>()
    private val nameNegativeUntil = ConcurrentHashMap<String, Long>()
    private val convMap = ConcurrentHashMap<String, UiConversation>()
    private val msgMap = ConcurrentHashMap<String, MutableList<UiMessage>>()
    private val rawMsgCache = ConcurrentHashMap<String, AlitaMessageEntity.Message>()
    private data class PendingOutgoing(
        val taskId: Long,
        val convId: String,
        val optimisticKey: String,
        val msgType: Int,
        val text: String = "",
        val emojiMd5: String = "",
        var currentKey: String = optimisticKey,
        var msgId: Long = 0L,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    private val loadedHistory = ConcurrentHashMap.newKeySet<String>()
    private val pendingSendConv = ConcurrentHashMap<Long, String>()
    private val pendingOutgoing = ConcurrentHashMap<Long, PendingOutgoing>()

    private val avatarPathCache = ConcurrentHashMap<String, String>()
    private val avatarNegativeUntil = ConcurrentHashMap<String, Long>()
    private val inFlightAvatarDownloads = ConcurrentHashMap.newKeySet<String>()
    private val mediaDownloadRequestedAt = ConcurrentHashMap<String, Long>()
    private val imageDownloadInFlight = ConcurrentHashMap<Long, Boolean>()
    private val downloadedMediaPathMap = ConcurrentHashMap<Long, String>()
    private val pendingVoiceDownloads = ConcurrentHashMap<Long, MutableList<(String?) -> Unit>>()
    private val voiceDownloadTimeouts = ConcurrentHashMap<Long, Runnable>()
    private val inFlightEmojiInits = ConcurrentHashMap.newKeySet<String>()
    private val dynamicEmojiPathMap = ConcurrentHashMap<String, String>()
    private val customEmojiPathCache = ConcurrentHashMap<String, String>()

    private var postLoginRefreshRunnable: Runnable? = null
    private var conversationsReloadRunnable: Runnable? = null
    private var publishConversationsRunnable: Runnable? = null
    private var emojiRefreshRunnable: Runnable? = null

    private val _customEmojis = MutableStateFlow<List<CustomEmojiItem>>(emptyList())
    val customEmojis: StateFlow<List<CustomEmojiItem>> = _customEmojis.asStateFlow()

    fun messagesFlowFor(convId: String): Flow<List<UiMessage>> =
        messagesByConv.map { it[convId].orEmpty() }.distinctUntilChanged()

    val loginState: StateFlow<LoginFlow.State> = LoginFlow.stateFlow

    private val _bootMessage = MutableStateFlow("正在启动内核…")
    val bootMessage: StateFlow<String> = _bootMessage.asStateFlow()

    private val _selfUsername = MutableStateFlow("")
    val selfUsername: StateFlow<String> = _selfUsername.asStateFlow()

    private val _selfNickname = MutableStateFlow("")
    val selfNickname: StateFlow<String> = _selfNickname.asStateFlow()

    private val _networkStatus = MutableStateFlow(NetworkStatus.CONNECTING)
    val networkStatus: StateFlow<NetworkStatus> = _networkStatus.asStateFlow()

    private val _conversations = MutableStateFlow<List<UiConversation>>(emptyList())
    val conversations: StateFlow<List<UiConversation>> = _conversations.asStateFlow()

    private val _messagesByConv = MutableStateFlow<Map<String, List<UiMessage>>>(emptyMap())
    val messagesByConv: StateFlow<Map<String, List<UiMessage>>> = _messagesByConv.asStateFlow()

    private val _settings = MutableStateFlow(UiSettings())
    val settings: StateFlow<UiSettings> = _settings.asStateFlow()

    private val _ilinkCredential = MutableStateFlow<IlinkStore.Credential?>(null)
    val ilinkCredential: StateFlow<IlinkStore.Credential?> = _ilinkCredential.asStateFlow()

    private val _ilinkSource = MutableStateFlow(IlinkStore.Source.NONE)
    val ilinkSource: StateFlow<IlinkStore.Source> = _ilinkSource.asStateFlow()

    fun checkIlinkFast(context: Context): Boolean {
        val existing = IlinkStore.credential
        if (existing != null) {
            _ilinkCredential.value = existing
            _ilinkSource.value = IlinkStore.source
            return true
        }
        return checkIlink(context)
    }

    fun checkIlink(context: Context): Boolean {
        val ctx = context.applicationContext
        val cred = IlinkStore.load(ctx)
        _ilinkCredential.value = cred
        _ilinkSource.value = IlinkStore.source
        if (cred != null) {
            KernelEnv.bindIlink(cred)
            StableDeviceId.ensure(ctx, allowFallback = false)
        } else {
            KernelEnv.bindIlink(null)
        }
        return cred != null
    }

    fun detectEnvironmentIlink(context: Context): IlinkStore.Credential? =
        IlinkStore.detectFromEnvironment(context.applicationContext)

    fun saveIlink(context: Context, cred: IlinkStore.Credential, overrideEnv: Boolean = false) {
        val ctx = context.applicationContext
        IlinkStore.save(ctx, cred, overrideEnv)
        _ilinkCredential.value = IlinkStore.credential
        _ilinkSource.value = IlinkStore.source
        KernelEnv.bindIlink(cred)
        StableDeviceId.ensure(ctx, allowFallback = false)

        val alita = KernelSmoke.alitaContext
        if (alita != null) {
            runCatching {
                val cfg = AlitaConfigEntity.StartConfig.newBuilder()
                    .setIlinkConfig(
                        AlitaConfigEntity.ILinkConfig.newBuilder()
                            .setIlinkProductId(cred.productId)
                            .setDeviceSn(cred.deviceSn)
                            .setDeviceSignature(com.google.protobuf.p.j(cred.signature))
                            .setPublicKeyVersion(cred.keyVersion)
                            .build(),
                    )
                    .build()
                alita.updateConfig(cfg)
            }.onFailure { Log.w(TAG, "updateConfig ilink failed: ${it.message}") }
        }
    }

    fun clearSavedIlink(context: Context): Boolean {
        val ctx = context.applicationContext
        val remaining = IlinkStore.clearSaved(ctx)
        _ilinkCredential.value = remaining
        _ilinkSource.value = IlinkStore.source
        KernelEnv.bindIlink(remaining)
        return remaining != null
    }

    fun bootstrap(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        loadSettings(ctx)
        LoginFlow.cacheDir = ctx.cacheDir

        if (!checkIlink(ctx)) {
            _bootMessage.value = "请先配置 iLink 证书"
            return
        }

        if (!bootstrapped.compareAndSet(false, true)) {
            val alita = KernelSmoke.alitaContext
            if (alita != null && LoginFlow.state.loggedIn) {
                attachPostLogin(alita)
            }
            return
        }

        LoginFlow.onLoggedIn = { alita ->
            worker.execute { attachPostLogin(alita) }
        }
        LoginFlow.onLoggedOut = { kicked, reason ->
            sessionGeneration.incrementAndGet()
            listenersAttached.set(false)
            cancelScheduledRunnablesOnMain()
            WxLocalCache.clearSessionAndConversations(appCtx)
            if (kicked && !AppForegroundTracker.inForeground.value) {
                appCtx?.let { MessageNotifier.notifyLoggedOut(it, reason) }
            }
            worker.execute { clearSessionState() }
        }

        worker.execute {
            try {
                _bootMessage.value = "正在初始化内核…"
                if (KernelSmoke.alitaContext == null) {
                    KernelSmoke.run(ctx)
                }
                val alita = KernelSmoke.alitaContext
                if (alita == null) {
                    _bootMessage.value = "内核初始化失败：${KernelSmoke.result}"
                    bootstrapped.set(false)
                    return@execute
                }
                LoginFlow.ensureLoginManager(ctx)
                attachNetworkCallback(alita)
                _bootMessage.value = "正在检查登录态…"
                LoginFlow.tryAutoLogin(ctx)
            } catch (t: Throwable) {
                Log.e(TAG, "bootstrap failed: ${t.message}", t)
                _bootMessage.value = "启动异常：${t.message}"
                bootstrapped.set(false)
            }
        }
    }

    fun refreshQr(context: Context) {
        val ctx = context.applicationContext
        worker.execute {
            if (KernelSmoke.alitaContext == null) KernelSmoke.run(ctx)
            LoginFlow.refreshQr(ctx, LoginFlow.Mode.WATCH_BIND)
        }
    }

    fun logout(context: Context) {
        val ctx = context.applicationContext
        WxLocalCache.clearSessionAndConversations(ctx)
        LoginFlow.logout(ctx)
    }

    fun setNotifyEnabled(enabled: Boolean) {
        _settings.value = _settings.value.copy(notifyEnabled = enabled)
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_NOTIFY, enabled)?.apply()
    }

    fun setNotifySound(enabled: Boolean) {
        _settings.value = _settings.value.copy(notifySound = enabled)
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_NOTIFY_SOUND, enabled)?.apply()
    }

    fun setVibrate(enabled: Boolean) {
        _settings.value = _settings.value.copy(vibrateOnNewMsg = enabled)
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_VIBRATE, enabled)?.apply()
    }

    fun setDoNotDisturb(enabled: Boolean) {
        _settings.value = _settings.value.copy(doNotDisturb = enabled)
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_DND, enabled)?.apply()
    }

    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        _settings.value = _settings.value.copy(keepAliveEnabled = enabled)
        KeepAliveManager.setEnabled(context, enabled)
    }

    fun setSquareScreenMode(enabled: Boolean) {
        _settings.value = _settings.value.copy(squareScreenMode = enabled)
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_SQUARE_SCREEN, enabled)?.apply()
    }

    fun ensureSettingsLoaded(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx == null) appCtx = app
        WxLocalCache.init(app)
        loadSettings(app)
    }

    fun hydrateFromCache(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (appCtx == null) appCtx = app
        WxLocalCache.init(app)
        val snap = WxLocalCache.readSession(app)
        if (!snap.loggedIn || snap.username.isBlank()) return false
        if (_selfUsername.value.isBlank()) _selfUsername.value = snap.username
        if (_selfNickname.value.isBlank()) _selfNickname.value = snap.nickname.ifBlank { snap.username }
        LoginFlow.restoreCachedSession(snap)
        if (convMap.isEmpty()) {
            val cachedConvs = WxLocalCache.readConversations(app)
            if (cachedConvs.isNotEmpty()) {
                cachedConvs.forEach { c ->
                    convMap[c.id] = c
                    if (c.name != c.id) nameCache[c.id] = c.name
                    if (c.avatarUrl.isNotBlank()) AvatarLoader.contactAvatarUrlMap[c.id] = c.avatarUrl
                }
                _conversations.value = cachedConvs.sortedWith(
                    compareByDescending<UiConversation> { it.isTop }.thenByDescending { it.lastTimeSec },
                )
                val prefetchTargets = _conversations.value.take(12).map { it.id to it.avatarUrl }
                AvatarLoader.prefetchAvatars(app, prefetchTargets)
            }
        }
        WxProfileOps.hydrateContactsFromCache(app)
        if (_customEmojis.value.isEmpty()) {
            mediaWorker.execute {
                val cachedEmojis = WxLocalCache.readCustomEmojis(app)
                if (cachedEmojis.isNotEmpty() && _customEmojis.value.isEmpty()) {
                    cachedEmojis.forEach { e ->
                        val p = firstValidPath(e.path, e.thumbPath)
                        if (p.isNotBlank()) customEmojiPathCache[e.md5] = p
                    }
                    _customEmojis.value = cachedEmojis
                }
            }
        }
        return true
    }

    fun syncAllAndReconnect() {
        val alita = KernelSmoke.alitaContext ?: return
        appCtx?.let { LoginFlow.verifySession(it, force = true) }
        if (!LoginFlow.state.loggedIn && !LoginFlow.state.offlineDeferred) return
        worker.execute {
            runCatching {
                val taskId = allocateTaskId(alita)
                alita.application?.setForeground(true)
                alita.application?.networkChange()
                alita.application?.triggerHeartbeat()
                alita.application?.triggerSync(7)
                alita.contactManager?.initContacts(taskId)
                alita.conversationManager?.syncConversationSequence(taskId + 1)
                loadContactsIntoCache(alita)
                loadConversationsFromKernel(alita)
                alita.application?.networkState?.let {
                    _networkStatus.value = mapNetworkState(it)
                }
            }.onFailure { Log.w(TAG, "syncAllAndReconnect failed: ${it.message}") }
            WxProfileOps.refreshContacts()
            WxProfileOps.refreshFriendRequests()
        }
    }

    private fun loadSettings(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _settings.value = UiSettings(
            notifyEnabled = sp.getBoolean(KEY_NOTIFY, true),
            notifySound = sp.getBoolean(KEY_NOTIFY_SOUND, true),
            vibrateOnNewMsg = sp.getBoolean(KEY_VIBRATE, true),
            doNotDisturb = sp.getBoolean(KEY_DND, false),
            keepAliveEnabled = KeepAliveManager.isEnabled(ctx),
            squareScreenMode = sp.getBoolean(KEY_SQUARE_SCREEN, false),
        )
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun cancelScheduledRunnablesOnMain() {
        runOnMain {
            postLoginRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            postLoginRefreshRunnable = null
            conversationsReloadRunnable?.let { mainHandler.removeCallbacks(it) }
            conversationsReloadRunnable = null
            publishConversationsRunnable?.let { mainHandler.removeCallbacks(it) }
            publishConversationsRunnable = null
            emojiRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            emojiRefreshRunnable = null
        }
    }

    private fun clearSessionState() {
        activeConversationId = null
        AppForegroundTracker.setCurrentConversation(null)
        runCatching { com.hack.wxce.audio.VoiceEngine.stopPlaying() }
        appCtx?.let { MessageNotifier.cancelAll(it) }
        WxProfileOps.clearState()
        cancelScheduledRunnablesOnMain()
        voiceDownloadTimeouts.values.forEach { mainHandler.removeCallbacks(it) }
        voiceDownloadTimeouts.clear()
        pendingVoiceDownloads.values.forEach { waiters ->
            waiters.forEach { cb -> mainHandler.post { cb(null) } }
        }
        pendingVoiceDownloads.clear()
        nameCache.clear()
        nameNegativeUntil.clear()
        convMap.clear()
        msgMap.clear()
        rawMsgCache.clear()
        loadedHistory.clear()
        pendingSendConv.clear()
        pendingOutgoing.clear()
        avatarPathCache.clear()
        avatarNegativeUntil.clear()
        inFlightAvatarDownloads.clear()
        mediaDownloadRequestedAt.clear()
        imageDownloadInFlight.clear()
        downloadedMediaPathMap.clear()
        inFlightEmojiInits.clear()
        dynamicEmojiPathMap.clear()
        customEmojiPathCache.clear()
        appCtx?.let { ctx ->
            runCatching { File(ctx.filesDir, "custom_emojis").deleteRecursively() }
        }
        StickerLoader.clear()
        AvatarLoader.clearMemoryCache()
        _customEmojis.value = emptyList()
        _conversations.value = emptyList()
        _messagesByConv.value = emptyMap()
        _selfUsername.value = ""
        _selfNickname.value = ""
    }

    private fun attachNetworkCallback(alita: com.tencent.wechat.alita.interfaces.Context) {
        val app = alita.application ?: return
        runCatching {
            _networkStatus.value = mapNetworkState(app.networkState)
            app.setCallback(object : Application.Callback {
                override fun onNetworkStateChangeEvent(state: AlitaDefineEntity.NetworkState?) {
                    Log.i(TAG, "networkState=$state")
                    _networkStatus.value = mapNetworkState(state)
                    appCtx?.let { ctx ->
                        if (state == AlitaDefineEntity.NetworkState.kNetworkStateConnected) {
                            LoginFlow.onNetworkRestored(ctx)
                        } else {
                            LoginFlow.verifySession(ctx)
                        }
                    }
                }

                override fun onCleanCacheComplete(t: Long, c: Int, m: String?, s: Long) = Unit
                override fun onDynamicConfigUpdateEvent(l: AlitaApplicationEntity.DynamicConfigList?) = Unit
                override fun onForegroundChangeEvent(fg: Boolean) = Unit
                override fun onGetCacheSizeComplete(t: Long, c: Int, m: String?, s: Long) = Unit
                override fun onGetExtSpamInfoEvent(type: Int): ByteArray = ByteArray(0)
                override fun onUploadLogComplete(t: Long, c: Int, m: String?) = Unit
                override fun onUploadLogProgress(t: Long, a: Long, b: Long) = Unit
            })
        }.onFailure { Log.w(TAG, "attachNetworkCallback failed: ${it.message}") }
    }

    private fun mapNetworkState(state: AlitaDefineEntity.NetworkState?): NetworkStatus = when (state) {
        AlitaDefineEntity.NetworkState.kNetworkStateConnected -> NetworkStatus.CONNECTED
        AlitaDefineEntity.NetworkState.kNetworkStateConnecting -> NetworkStatus.CONNECTING
        else -> NetworkStatus.DISCONNECTED
    }

    private fun attachPostLogin(alita: com.tencent.wechat.alita.interfaces.Context) {
        val gen = sessionGeneration.get()
        if (!LoginFlow.state.loggedIn) return
        refreshSelfProfile(alita)
        attachNetworkCallback(alita)

        if (listenersAttached.compareAndSet(false, true)) {
            alita.messageManager?.let { mm ->
                WxMessageApi.mmRef = mm
                WxMessageApi.onMessage = { msg, quote ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleIncomingMessage(alita, msg, quote)
                        }
                    }
                }
                WxMessageApi.onMessageDelete = { msg ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleMessageDeleted(alita, msg)
                        }
                    }
                }
                WxMessageApi.onMessageNotify = { notify ->
                    val cfg = _settings.value
                    val ctx = appCtx
                    if (ctx != null && cfg.notifyEnabled && !cfg.doNotDisturb && LoginFlow.state.loggedIn) {
                        val from = notify.fromUsername.orEmpty()
                        val title = notify.nickname.orEmpty().ifBlank { conversationName(from) }
                        val (_, cleanBody) = extractGroupSenderAndBody(from, notify.content, from)
                        val body = summarizeBody(notify.msgType, cleanBody)
                        MessageNotifier.notifyMessage(
                            context = ctx,
                            conversationId = from,
                            title = title,
                            body = body,
                            playSound = cfg.notifySound,
                            vibrate = cfg.vibrateOnNewMsg,
                        )
                    }
                }
                WxMessageApi.onSendTextDone = { taskId, code, errMsg, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleSendComplete(alita, "text", taskId, code, errMsg, msgId)
                        }
                    }
                }
                WxMessageApi.onSendAppDone = { taskId, code, errMsg, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleSendComplete(alita, "quote", taskId, code, errMsg, msgId)
                        }
                    }
                }
                WxMessageApi.onSendEmojiDone = { taskId, code, errMsg, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleSendComplete(alita, "emoji", taskId, code, errMsg, msgId)
                        }
                    }
                }
                WxMessageApi.onSendImageDone = { taskId, code, errMsg, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleSendComplete(alita, "image", taskId, code, errMsg, msgId)
                        }
                    }
                }
                WxMessageApi.onSendVoiceDone = { taskId, code, errMsg, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen == sessionGeneration.get()) {
                            handleSendComplete(alita, "voice", taskId, code, errMsg, msgId)
                        }
                    }
                }
                WxMessageApi.onMessageProgress = { progressType, msgId, current, total ->
                    if (progressType == AlitaDefineEntity.ProgressType.kProgressTypeUpload && total > 0L) {
                        val frac = (current.toFloat() / total.toFloat()).coerceIn(0.02f, 0.99f)
                        val eventGen = sessionGeneration.get()
                        worker.execute {
                            if (eventGen == sessionGeneration.get()) {
                                updateUploadProgress(msgId, frac)
                            }
                        }
                    }
                }
                WxMessageApi.onRecallDone = { code, svrId ->
                    Log.i(TAG, "recallDone code=$code svrId=$svrId")
                    if (code == 0 && svrId != 0L) {
                        val eventGen = sessionGeneration.get()
                        worker.execute {
                            if (eventGen == sessionGeneration.get()) {
                                markMessageRecalled(svrId)
                            }
                        }
                    }
                }
                WxMessageApi.onDownloadMessageDone = { code, path, msgId ->
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        imageDownloadInFlight.remove(msgId)
                        cancelVoiceDownloadTimeout(msgId)
                        val voiceWaiters = if (msgId > 0L) pendingVoiceDownloads.remove(msgId) else null
                        if (eventGen != sessionGeneration.get()) {
                            voiceWaiters?.forEach { cb -> mainHandler.post { cb(null) } }
                            return@execute
                        }
                        if (code != 0) {
                            if (msgId > 0L) {
                                clearMediaDownloadRequest(msgId, "image_thumb")
                                clearMediaDownloadRequest(msgId, "image_full")
                                clearMediaDownloadRequest(msgId, "voice")
                            }
                            voiceWaiters?.forEach { cb -> mainHandler.post { cb(null) } }
                        } else if (msgId > 0L) {
                            if (!path.isNullOrBlank() && isValidFile(path)) {
                                downloadedMediaPathMap[msgId] = path
                                MediaBitmapLoader.notifyPathReady(path)
                            }
                            val updated = runCatching { mm.getMessage(msgId) }.getOrNull()
                            val resolvedVoicePath = firstValidPath(
                                path,
                                updated?.mediaPath,
                                updated?.thumbPath,
                                downloadedMediaPathMap[msgId],
                            )
                            if (updated != null) {
                                handleIncomingMessage(alita, updated, quote = null)
                            } else if (!path.isNullOrBlank() && isValidFile(path)) {
                                patchMessageImagePathByMsgId(msgId, path)
                            }
                            val finalPath = resolvedVoicePath.ifBlank { null }
                            voiceWaiters?.forEach { cb ->
                                mainHandler.post { cb(finalPath) }
                            }
                        }
                    }
                }
                mm.setCallback(WxMessageApi.callback())
            }

            alita.avatarManager?.setCallback(object : AvatarManager.Callback {
                override fun onAvatarUpdateEvent(username: String?) {
                    if (username.isNullOrBlank()) return
                    inFlightAvatarDownloads.remove(username)
                    avatarNegativeUntil.remove(username)
                    avatarPathCache.remove(username)
                    AvatarLoader.notifyAvatarReady(username, evictOld = true)
                }

                override fun onDownloadAvatarComplete(
                    taskId: Long,
                    errCode: Int,
                    errMsg: String?,
                    username: String?,
                    path: String?,
                    type: AlitaDefineEntity.AvatarImageType?,
                ) {
                    if (username.isNullOrBlank()) return
                    inFlightAvatarDownloads.remove(username)
                    avatarNegativeUntil.remove(username)
                    if (!path.isNullOrBlank() && isValidFile(path)) {
                        cacheAvatarPath(username, path)
                    } else {
                        avatarPathCache.remove(username)
                    }
                    AvatarLoader.notifyAvatarReady(username, evictOld = true)
                }

                override fun onDownloadAvatarProgress(
                    t: Long, a: Long, b: Long, s: String?, type: AlitaDefineEntity.AvatarImageType?,
                ) = Unit
            })

            alita.emojiManager?.setCallback(object : EmojiManager.Callback {
                override fun onInitEmojiComplete(
                    taskId: Long,
                    errCode: Int,
                    emojiMd5: String?,
                    thumbPath: String?,
                    path: String?,
                    str4: String?,
                ) {
                    if (!emojiMd5.isNullOrBlank()) {
                        inFlightEmojiInits.remove(emojiMd5)
                        val valid = firstValidPath(path, thumbPath)
                        if (valid.isNotBlank()) {
                            dynamicEmojiPathMap[emojiMd5] = valid
                            customEmojiPathCache[emojiMd5] = valid
                            val eventGen = sessionGeneration.get()
                            worker.execute {
                                if (eventGen == sessionGeneration.get()) {
                                    patchEmojiPathInActiveChat(emojiMd5, valid)
                                }
                            }
                        }
                    }
                    scheduleEmojiRefresh(alita, 600L)
                }

                override fun onInitEmojiProgress(t: Long, cur: Long, total: Long, md5: String?) = Unit
                override fun onEmojiOperationComplete(t: Long, errCode: Int, errMsg: String?) = Unit
                override fun onEmojiUpdateEvent(
                    op: AlitaDefineEntity.CommonOperation?,
                    type: AlitaDefineEntity.EmojiPanelType?,
                ) {
                    scheduleEmojiRefresh(alita, 600L)
                }
            })

            alita.conversationManager?.setCallback(object : ConversationManager.Callback {
                override fun onConversationUpdateEvent(
                    op: AlitaDefineEntity.CommonOperation?,
                    convName: String?,
                    conv: AlitaConversationEntity.Conversation?,
                ) {
                    val eventGen = sessionGeneration.get()
                    worker.execute {
                        if (eventGen != sessionGeneration.get()) return@execute
                        if (op == AlitaDefineEntity.CommonOperation.kCommonOperationDelete && !convName.isNullOrBlank()) {
                            convMap.remove(convName)
                            schedulePublishConversations(120L)
                        } else if (conv != null) {
                            upsertConversationFromProto(alita, conv)
                            schedulePublishConversations(150L)
                        }
                    }
                }

                override fun onConversationListSyncUpdateEvent(action: AlitaDefineEntity.ConversationSyncAction?) {
                    scheduleConversationsReload(alita, 300L)
                }

                override fun onConversationSeqUpdateEvent(
                    type: AlitaConversationEntity.ConversationSeqUpdateEventType?,
                ) {
                    scheduleConversationsReload(alita, 300L)
                }

                override fun onEnterConversationEvent(convName: String?) = Unit
                override fun onSyncConversationSequenceComplete(t: Long, code: Int, msg: String?) {
                    Log.i(TAG, "syncConversationSequenceComplete code=$code msg=$msg")
                    scheduleConversationsReload(alita, 150L)
                }
            })
        }

        WxProfileOps.attachCallbacks(alita)
        WxVoiceOps.attachCallback(alita)
        WxChatDetailOps.attachCallback(alita)
        if (_selfUsername.value.isNotBlank()) {
            WxLocalCache.saveSession(
                appCtx,
                WxLocalCache.SessionSnapshot(
                    loggedIn = true,
                    username = _selfUsername.value,
                    nickname = _selfNickname.value,
                    avatarUrl = LoginFlow.state.avatarUrl.orEmpty(),
                ),
            )
        }
        appCtx?.let { KeepAliveManager.applyIfEnabled(it) }
        loadContactsIntoCache(alita)
        loadConversationsFromKernel(alita)
        mediaWorker.execute {
            if (gen == sessionGeneration.get()) {
                refreshCustomEmojisFromKernel(alita, triggerDownloads = false)
            }
        }

        runCatching {
            val taskId = allocateTaskId(alita)
            alita.application?.setForeground(true)
            alita.contactManager?.initContacts(taskId)
            alita.conversationManager?.syncConversationSequence(taskId + 1)
            alita.application?.triggerSync(7)
            alita.application?.triggerHeartbeat()
            Log.i(TAG, "full sync triggered after login")
        }.onFailure { Log.w(TAG, "full sync failed: ${it.message}") }

        runOnMain {
            if (gen != sessionGeneration.get() || !LoginFlow.state.loggedIn) return@runOnMain
            postLoginRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    if (postLoginRefreshRunnable === this) postLoginRefreshRunnable = null
                    if (gen != sessionGeneration.get() || !LoginFlow.state.loggedIn) return
                    worker.execute {
                        if (gen != sessionGeneration.get() || !LoginFlow.state.loggedIn) return@execute
                        refreshSelfProfile(alita)
                        if (_selfUsername.value.isNotBlank()) {
                            WxLocalCache.saveSession(
                                appCtx,
                                WxLocalCache.SessionSnapshot(
                                    loggedIn = true,
                                    username = _selfUsername.value,
                                    nickname = _selfNickname.value,
                                    avatarUrl = LoginFlow.state.avatarUrl.orEmpty(),
                                ),
                            )
                        }
                        loadContactsIntoCache(alita)
                        loadConversationsFromKernel(alita)
                        alita.application?.networkState?.let {
                            _networkStatus.value = mapNetworkState(it)
                        }
                    }
                    mediaWorker.execute {
                        if (gen != sessionGeneration.get() || !LoginFlow.state.loggedIn) return@execute
                        refreshCustomEmojisFromKernel(alita, triggerDownloads = false)
                    }
                }
            }
            postLoginRefreshRunnable = r
            mainHandler.postDelayed(r, 2000L)
        }
    }

    private fun scheduleConversationsReload(alita: com.tencent.wechat.alita.interfaces.Context, delayMs: Long = 300L) {
        val gen = sessionGeneration.get()
        runOnMain {
            if (gen != sessionGeneration.get()) return@runOnMain
            conversationsReloadRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    if (conversationsReloadRunnable === this) conversationsReloadRunnable = null
                    if (gen != sessionGeneration.get()) return
                    worker.execute {
                        if (gen == sessionGeneration.get()) {
                            loadConversationsFromKernel(alita)
                        }
                    }
                }
            }
            conversationsReloadRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun scheduleEmojiRefresh(alita: com.tencent.wechat.alita.interfaces.Context, delayMs: Long = 600L) {
        val gen = sessionGeneration.get()
        runOnMain {
            if (gen != sessionGeneration.get()) return@runOnMain
            emojiRefreshRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    if (emojiRefreshRunnable === this) emojiRefreshRunnable = null
                    if (gen != sessionGeneration.get()) return
                    mediaWorker.execute {
                        if (gen == sessionGeneration.get()) {
                            refreshCustomEmojisFromKernel(alita, triggerDownloads = false)
                        }
                    }
                }
            }
            emojiRefreshRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun schedulePublishConversations(delayMs: Long = 150L) {
        val gen = sessionGeneration.get()
        runOnMain {
            if (gen != sessionGeneration.get()) return@runOnMain
            publishConversationsRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = object : Runnable {
                override fun run() {
                    if (publishConversationsRunnable === this) publishConversationsRunnable = null
                    if (gen != sessionGeneration.get()) return
                    worker.execute {
                        if (gen == sessionGeneration.get()) {
                            publishConversations()
                        }
                    }
                }
            }
            publishConversationsRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun refreshSelfProfile(alita: com.tencent.wechat.alita.interfaces.Context) {
        val users = runCatching { alita.userManager?.userList }.getOrNull()
        val firstUser = if (users != null && users.userCount > 0) users.getUser(0) else null
        val username = firstUser?.username?.takeIf { it.isNotBlank() }
            ?: LoginFlow.state.username?.takeIf { it.isNotBlank() }
            ?: ""
        val nickname = firstUser?.nickname?.takeIf { it.isNotBlank() }
            ?: LoginFlow.state.nickname?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            ?: username
        val avatarUrl = firstUser?.avatarUrl?.takeIf { it.startsWith("http") }
            ?: LoginFlow.state.avatarUrl?.takeIf { it.startsWith("http") }
            ?: ""
        if (username.isNotBlank()) {
            _selfUsername.value = username
            if (avatarUrl.isNotBlank()) {
                AvatarLoader.contactAvatarUrlMap[username] = avatarUrl
            }
        }
        if (nickname.isNotBlank()) _selfNickname.value = nickname
    }

    private fun loadContactsIntoCache(alita: com.tencent.wechat.alita.interfaces.Context) {
        val list = runCatching { alita.contactManager?.contactList }.getOrNull() ?: return
        for (i in 0 until list.contactCount) {
            val c = runCatching { list.getContact(i) }.getOrNull() ?: continue
            val uName = c.username.orEmpty()
            if (uName.isBlank()) continue
            val display = c.remark.orEmpty().ifBlank {
                c.nickname.orEmpty().ifBlank { c.defaultName.orEmpty() }
            }
            if (display.isNotBlank()) nameCache[uName] = display
            val url = c.avatarUrl.orEmpty()
            if (url.isNotBlank()) {
                AvatarLoader.contactAvatarUrlMap[uName] = url
            }
        }
    }

    fun loadConversations() {
        val alita = KernelSmoke.alitaContext ?: return
        worker.execute { loadConversationsFromKernel(alita) }
    }

    private fun loadConversationsFromKernel(alita: com.tencent.wechat.alita.interfaces.Context) {
        val list = runCatching { alita.conversationManager?.conversationList }.getOrNull() ?: return
        for (i in 0 until list.conversationCount) {
            val c = runCatching { list.getConversation(i) }.getOrNull() ?: continue
            upsertConversationFromProto(alita, c)
        }
        publishConversations()
    }

    private fun upsertConversationFromProto(
        alita: com.tencent.wechat.alita.interfaces.Context,
        c: AlitaConversationEntity.Conversation,
    ) {
        val id = c.conversationName.orEmpty()
        if (id.isBlank()) return
        val displayName = c.remark.orEmpty().ifBlank {
            c.nickname.orEmpty().ifBlank {
                c.defaultname.orEmpty().ifBlank { resolveName(alita, id) }
            }
        }
        if (displayName != id) nameCache[id] = displayName

        val rawDigest = c.msgDigest.orEmpty().ifBlank { c.content.orEmpty() }
        val (_, body) = extractGroupSenderAndBody(id, rawDigest, "")
        val hasProtoMsg = c.msgType != 0 || rawDigest.isNotBlank()
        val lastText = if (hasProtoMsg) summarizeBody(c.msgType, body) else ""
        val timeSec = when {
            c.conversationTime > 0L -> c.conversationTime
            hasProtoMsg && c.changeTime > 0L -> c.changeTime
            else -> 0L
        }
        val unread = if (id == activeConversationId) 0 else c.unreadCount

        val prev = convMap[id]
        val prevCleanText = prev?.lastText?.takeIf { it.isNotBlank() && it != "[消息]" }.orEmpty()
        val finalTime = maxOf(timeSec, prev?.lastTimeSec ?: 0L)
        val finalText = when {
            timeSec >= (prev?.lastTimeSec ?: 0L) && lastText.isNotBlank() -> lastText
            prevCleanText.isNotBlank() -> prevCleanText
            else -> lastText
        }
        val flagTop = (c.flag and AlitaDefineEntity.ContactFlag.kContactFlagTop_VALUE) != 0
        val flagMute = (c.flag and AlitaDefineEntity.ContactFlag.kContactFlagMute_VALUE) != 0
        val isTop = WxLocalCache.getTopOverride(id) ?: flagTop
        val isMute = WxLocalCache.getMuteOverride(id) ?: flagMute

        convMap[id] = UiConversation(
            id = id,
            name = displayName,
            lastText = finalText,
            lastTimeSec = finalTime,
            unread = unread,
            avatarUrl = AvatarLoader.contactAvatarUrlMap[id].orEmpty(),
            isTop = isTop,
            isMute = isMute,
        )
    }

    private fun publishConversations() {
        val next = convMap.values.sortedWith(
            compareByDescending<UiConversation> { it.isTop }.thenByDescending { it.lastTimeSec },
        )
        if (_conversations.value != next) {
            _conversations.value = next
            WxLocalCache.saveConversations(appCtx, next)
        }
    }

    fun openConversation(convId: String) {
        activeConversationId = convId
        AppForegroundTracker.setCurrentConversation(convId)
        appCtx?.let { MessageNotifier.cancelConversation(it, convId) }
        worker.execute {
            if (msgMap[convId].isNullOrEmpty()) {
                val cached = WxLocalCache.readMessages(appCtx, convId)
                if (cached.isNotEmpty()) {
                    val bucket = msgMap.getOrPut(convId) { mutableListOf() }
                    if (bucket.isEmpty()) {
                        bucket.addAll(cached)
                        publishMessages(convId, bucket, persist = false)
                    }
                }
            }
            val alita = KernelSmoke.alitaContext ?: return@execute
            convMap[convId]?.let { cur ->
                if (cur.unread != 0) {
                    convMap[convId] = cur.copy(unread = 0)
                    publishConversations()
                }
            }
            runCatching { alita.conversationManager?.markConversationRead(convId, true) }
            loadMessagesForConversation(alita, convId, force = false)
        }
    }

    fun closeConversation(convId: String) {
        if (activeConversationId == convId) {
            activeConversationId = null
            AppForegroundTracker.setCurrentConversation(null)
        }
    }

    private fun loadMessagesForConversation(
        alita: com.tencent.wechat.alita.interfaces.Context,
        convId: String,
        force: Boolean,
    ) {
        if (!force && !loadedHistory.add(convId)) return
        val mm = alita.messageManager ?: return
        val list = runCatching {
            mm.getMessageList(
                convId,
                Long.MAX_VALUE,
                -40,
                Long.MAX_VALUE,
                AlitaDefineEntity.OrderType.kOrderTypeAsc,
            )
        }.getOrNull() ?: return

        val bucket = msgMap.getOrPut(convId) { mutableListOf() }
        for (i in 0 until list.msgCount) {
            val raw = runCatching { list.getMsg(i) }.getOrNull() ?: continue
            val uiMsg = toUiMessage(alita, raw, quoteOverride = null, convIdOverride = convId)
            mergeMessage(bucket, uiMsg)
        }
        bucket.sortWith(compareBy<UiMessage> { it.createTimeSec }.thenBy { it.localId }.thenBy { it.svrId })
        trimBucket(bucket)
        publishMessages(convId, bucket)

        bucket.lastOrNull()?.let { latest ->
            val cur = convMap[convId]
            if (cur != null && latest.createTimeSec >= cur.lastTimeSec) {
                convMap[convId] = cur.copy(
                    lastText = formatConvPreview(convId, latest),
                    lastTimeSec = latest.createTimeSec,
                )
                publishConversations()
            }
        }
    }

    private fun resolveSelfUsername(alita: com.tencent.wechat.alita.interfaces.Context): String {
        val cur = _selfUsername.value
        if (cur.isNotBlank()) return cur
        val fromKernel = runCatching {
            val users = alita.userManager?.userList
            if (users != null && users.userCount > 0) users.getUser(0)?.username.orEmpty() else ""
        }.getOrDefault("")
        if (fromKernel.isNotBlank()) {
            _selfUsername.value = fromKernel
            return fromKernel
        }
        return LoginFlow.state.username.orEmpty()
    }

    private fun resolveConvId(
        alita: com.tencent.wechat.alita.interfaces.Context,
        raw: AlitaMessageEntity.Message,
    ): String {
        val explicit = raw.conversationName.orEmpty()
        if (explicit.isNotBlank()) return explicit
        val self = resolveSelfUsername(alita)
        val from = raw.fromUsername.orEmpty()
        val to = raw.toUsername.orEmpty()
        return when {
            self.isNotBlank() && from == self -> to.ifBlank { from }
            from.isNotBlank() -> from
            else -> to
        }
    }

    private fun handleMessageDeleted(
        alita: com.tencent.wechat.alita.interfaces.Context,
        raw: AlitaMessageEntity.Message,
    ) {
        val svrId = raw.msgSvrid
        val localId = raw.id
        val msgId = if (raw.msgid > 0L) raw.msgid else raw.id
        if (svrId == 0L && localId == 0L && msgId == 0L) return

        val matches: (UiMessage) -> Boolean = { m ->
            (svrId != 0L && m.svrId == svrId) ||
                (localId != 0L && m.localId == localId) ||
                (msgId != 0L && m.msgId == msgId)
        }

        val hintConvId = resolveConvId(alita, raw)
        val targetConvIds = if (hintConvId.isNotBlank() && msgMap.containsKey(hintConvId)) {
            listOf(hintConvId)
        } else {
            msgMap.keys.toList()
        }

        for (cid in targetConvIds) {
            val bucket = msgMap[cid] ?: continue
            val toRemove = bucket.filter(matches)
            if (toRemove.isEmpty()) continue
            bucket.removeAll(toRemove)
            toRemove.forEach { rawMsgCache.remove(it.key) }
            publishMessages(cid, bucket)
            val latest = bucket.lastOrNull()
            convMap[cid]?.let { cur ->
                convMap[cid] = if (latest != null) {
                    cur.copy(
                        lastText = formatConvPreview(cid, latest),
                        lastTimeSec = latest.createTimeSec,
                    )
                } else {
                    cur.copy(lastText = "", lastTimeSec = 0L)
                }
                publishConversations()
            }
        }
    }

    private fun handleIncomingMessage(
        alita: com.tencent.wechat.alita.interfaces.Context,
        raw: AlitaMessageEntity.Message,
        quote: WxMessageApi.QuoteInfo?,
    ) {
        val convId = resolveConvId(alita, raw)
        if (convId.isBlank()) return

        val uiMsg = toUiMessage(alita, raw, quoteOverride = quote, convIdOverride = convId)
        val bucket = msgMap.getOrPut(convId) { mutableListOf() }
        val prevLastTime = bucket.lastOrNull()?.createTimeSec ?: Long.MIN_VALUE
        val isNew = mergeMessage(bucket, uiMsg)
        if (!(isNew && uiMsg.createTimeSec >= prevLastTime)) {
            bucket.sortWith(compareBy<UiMessage> { it.createTimeSec }.thenBy { it.localId }.thenBy { it.svrId })
        }
        trimBucket(bucket)
        publishMessages(convId, bucket)

        val prev = convMap[convId]
        val convName = prev?.name ?: resolveName(alita, convId)
        val isActive = convId == activeConversationId
        val nextUnread = when {
            isActive -> 0
            !uiMsg.mine && isNew -> (prev?.unread ?: 0) + 1
            else -> prev?.unread ?: 0
        }
        convMap[convId] = UiConversation(
            id = convId,
            name = convName,
            lastText = formatConvPreview(convId, uiMsg),
            lastTimeSec = maxOf(uiMsg.createTimeSec, prev?.lastTimeSec ?: 0L),
            unread = nextUnread,
            avatarUrl = AvatarLoader.contactAvatarUrlMap[convId].orEmpty(),
            isTop = prev?.isTop ?: false,
            isMute = prev?.isMute ?: false,
        )
        publishConversations()

        if (isActive && !uiMsg.mine) {
            runCatching { alita.conversationManager?.markConversationRead(convId, true) }
        }
        val convMuted = prev?.isMute == true || WxLocalCache.getMuteOverride(convId) == true
        if (isNew && !uiMsg.mine && !convMuted) {
            maybeVibrate()
            val cfg = _settings.value
            val ctx = appCtx
            if (ctx != null && cfg.notifyEnabled && !cfg.doNotDisturb) {
                MessageNotifier.notifyMessage(
                    context = ctx,
                    conversationId = convId,
                    title = convName,
                    body = formatConvPreview(convId, uiMsg),
                    playSound = cfg.notifySound,
                    vibrate = cfg.vibrateOnNewMsg,
                )
            }
        }
    }

    private fun formatConvPreview(convId: String, msg: UiMessage): String {
        val base = if (msg.isRecalled) "已撤回一条消息" else msg.text
        return if (convId.endsWith("@chatroom") && !msg.mine && msg.senderName.isNotBlank()) {
            "${msg.senderName}：$base"
        } else {
            base
        }
    }

    private fun isCompatibleMsgType(optType: Int, incomingType: Int): Boolean {
        if (optType == incomingType) return true
        val optBase = if (optType > 0xFFFF) (optType and 0xFFFF) else optType
        val incBase = if (incomingType > 0xFFFF) (incomingType and 0xFFFF) else incomingType
        return optBase == 49 && incBase == 49
    }

    private fun mergeMessage(bucket: MutableList<UiMessage>, incoming: UiMessage): Boolean {
        var idx = bucket.indexOfFirst { old ->
            (incoming.svrId != 0L && old.svrId == incoming.svrId) ||
                (incoming.localId != 0L && old.localId == incoming.localId) ||
                (incoming.msgId != 0L && old.msgId == incoming.msgId) ||
                old.key == incoming.key
        }
        if (idx < 0 && incoming.mine && !incoming.key.startsWith("opt_")) {
            idx = bucket.indexOfFirst { old ->
                old.key.startsWith("opt_") &&
                    isCompatibleMsgType(old.msgType, incoming.msgType) &&
                    kotlin.math.abs(old.createTimeSec - incoming.createTimeSec) <= 30L &&
                    when {
                        old.msgType == 1 -> old.text == incoming.text
                        old.msgType == 47 && old.emojiMd5.isNotBlank() && incoming.emojiMd5.isNotBlank() ->
                            old.emojiMd5 == incoming.emojiMd5
                        old.msgType == 49 && old.text.isNotBlank() && incoming.text.isNotBlank() &&
                            incoming.text != "[引用]" && incoming.text != "[链接/应用消息]" ->
                            old.text == incoming.text
                        else -> true
                    }
            }
        }
        return if (idx >= 0) {
            val old = bucket[idx]
            val mergedSvrId = if (incoming.svrId != 0L) incoming.svrId else old.svrId
            val mergedMsgId = if (incoming.msgId != 0L) incoming.msgId else old.msgId
            val mergedImg = incoming.imagePath.ifBlank { old.imagePath }
            val mergedMd5 = incoming.emojiMd5.ifBlank { old.emojiMd5 }
            val mergedAvatar = incoming.avatarUrl.ifBlank { old.avatarUrl }
            val mergedVoicePath = incoming.voicePath.ifBlank { old.voicePath }
            val mergedVoiceDur = if (incoming.voiceDurationSec > 0) incoming.voiceDurationSec else old.voiceDurationSec
            val mergedVoiceTrans = incoming.voiceTransText.ifBlank { old.voiceTransText }
            val mergedQuotePreview = if (incoming.isRecalled) null else (incoming.quotePreview ?: old.quotePreview)
            val mergedSendState = if (old.sendState == SendState.SENT && incoming.sendState == SendState.SENDING) {
                SendState.SENT
            } else {
                incoming.sendState
            }
            val mergedProgress = if (mergedSendState == SendState.SENDING) {
                maxOf(incoming.uploadProgress, old.uploadProgress)
            } else {
                -1f
            }
            if (old.key != incoming.key) {
                if (incoming.svrId == 0L && old.svrId != 0L) {
                    rawMsgCache[incoming.key]?.let { r ->
                        rawMsgCache[incoming.key] = r.toBuilder().setMsgSvrid(old.svrId).build()
                    }
                }
                rawMsgCache.remove(old.key)
                WxLocalCache.migrateVoiceTrans(appCtx, old.key, incoming.key)
            }
            if (mergedVoiceTrans.isNotBlank() && WxLocalCache.getVoiceTrans(incoming.key).isBlank()) {
                WxLocalCache.putVoiceTrans(appCtx, incoming.key, mergedVoiceTrans)
            }
            pendingOutgoing.values.forEach { p ->
                if (p.optimisticKey == old.key || p.currentKey == old.key ||
                    (mergedMsgId != 0L && p.msgId == mergedMsgId)
                ) {
                    p.currentKey = incoming.key
                    if (mergedMsgId != 0L) p.msgId = mergedMsgId
                }
            }
            bucket[idx] = incoming.copy(
                msgId = mergedMsgId,
                svrId = mergedSvrId,
                quotePreview = mergedQuotePreview,
                imagePath = mergedImg,
                emojiMd5 = mergedMd5,
                avatarUrl = mergedAvatar,
                voicePath = mergedVoicePath,
                voiceDurationSec = mergedVoiceDur,
                voiceTransText = mergedVoiceTrans,
                sendState = mergedSendState,
                uploadProgress = mergedProgress,
            )
            false
        } else {
            bucket.add(incoming)
            true
        }
    }

    private fun publishMessages(convId: String, bucket: List<UiMessage>, persist: Boolean = true) {
        val snapshot = bucket.toList()
        _messagesByConv.value = _messagesByConv.value.toMutableMap().apply {
            put(convId, snapshot)
        }
        if (convId == activeConversationId) {
            val recentImages = snapshot.takeLast(12).mapNotNull {
                if (it.msgType == 3 && it.imagePath.isNotBlank()) it.imagePath else null
            }.takeLast(6)
            if (recentImages.isNotEmpty()) {
                MediaBitmapLoader.prefetch(recentImages, 360, 360)
            }
            val recentStickers = snapshot.takeLast(12).mapNotNull {
                if (it.msgType == 47 && it.imagePath.isNotBlank()) it.imagePath else null
            }.takeLast(6)
            if (recentStickers.isNotEmpty()) {
                StickerLoader.prefetch(recentStickers, 140)
            }
        }
        if (persist) {
            WxLocalCache.saveMessages(appCtx, convId, snapshot)
        }
    }

    private fun toUiMessage(
        alita: com.tencent.wechat.alita.interfaces.Context,
        raw: AlitaMessageEntity.Message,
        quoteOverride: WxMessageApi.QuoteInfo?,
        convIdOverride: String? = null,
    ): UiMessage {
        val self = resolveSelfUsername(alita)
        val convId = convIdOverride?.takeIf { it.isNotBlank() } ?: resolveConvId(alita, raw)
        val rawFrom = raw.fromUsername.orEmpty()
        val mine = (self.isNotBlank() && rawFrom == self) ||
            (raw.toUsername.orEmpty().isNotBlank() && raw.toUsername != self && rawFrom != convId && !convId.endsWith("@chatroom"))

        val memberFrom = raw.chatroomMemberUsername.orEmpty().ifBlank { rawFrom }
        val (senderId, body) = extractGroupSenderAndBody(convId, raw.content, memberFrom)
        val senderName = if (mine) "我" else resolveName(alita, senderId.ifBlank { convId })

        val quote = quoteOverride ?: WxMessageApi.parseQuote(raw)
        val placeholder = quote == null && isPlaceholderContent(body, raw.msgType)
        val recalled = raw.msgType == 10000 && body.contains("撤回")

        val text = when {
            placeholder -> "[无法显示此消息]"
            quote != null && quote.text.isNotBlank() -> quote.text
            else -> summarizeBody(raw.msgType, body, quote)
        }
        val quotePreview = quote?.let { q ->
            val qName = q.quotedDisplayName.ifBlank { resolveName(alita, q.quotedFrom) }
            val qBody = q.quotedSummary.ifBlank { q.quotedContent }
            if (qName.isNotBlank()) "$qName：$qBody" else qBody
        }

        val key = when {
            raw.msgSvrid != 0L -> "s_${raw.msgSvrid}"
            raw.id != 0L -> "l_${raw.id}"
            raw.msgid != 0L -> "m_${raw.msgid}"
            else -> "t_${raw.createTime}_${text.hashCode()}"
        }
        rawMsgCache[key] = raw

        val msgId = if (raw.msgid > 0L) raw.msgid else raw.id
        val fromUser = if (mine) self else senderId
        val senderAvatarUrl = AvatarLoader.contactAvatarUrlMap[fromUser].orEmpty()

        var localImgPath = ""
        var resolvedEmojiMd5 = ""
        var resolvedVoicePath = ""
        var resolvedVoiceDur = 0
        var resolvedVoiceTrans = ""
        if (raw.msgType == 3) {
            localImgPath = firstValidPath(
                raw.mediaPath,
                raw.thumbPath,
                downloadedMediaPathMap[msgId],
            )
            if (localImgPath.isBlank() && msgId > 0L && shouldRequestMediaDownload(msgId, "image_thumb")) {
                downloadImageInternal(alita, msgId, fullSize = false)
            }
        } else if (raw.msgType == 47) {
            val (emojiPath, md5) = resolveEmojiPathForMessage(alita, msgId, raw.content, raw.mediaPath, raw.thumbPath)
            localImgPath = emojiPath
            resolvedEmojiMd5 = md5
        } else if (raw.msgType == 34) {
            resolvedVoicePath = firstValidPath(
                raw.mediaPath,
                raw.thumbPath,
                downloadedMediaPathMap[msgId],
            )
            resolvedVoiceDur = VoiceEngine.resolveDurationSec(raw.mediaLen, resolvedVoicePath, raw.content.orEmpty())
            resolvedVoiceTrans = WxLocalCache.getVoiceTrans(key)
        }

        val sendState = when (raw.status) {
            AlitaDefineEntity.MessageStatus.kMessageStatusProcessing_VALUE -> SendState.SENDING
            AlitaDefineEntity.MessageStatus.kMessageStatusFail_VALUE -> SendState.FAILED
            else -> SendState.SENT
        }

        return UiMessage(
            key = key,
            msgId = msgId,
            svrId = raw.msgSvrid,
            localId = raw.id,
            conversationId = convId,
            fromUsername = fromUser,
            senderName = senderName,
            mine = mine,
            text = text,
            quotePreview = quotePreview,
            isPlaceholder = placeholder,
            isRecalled = recalled,
            msgType = raw.msgType,
            createTimeSec = raw.createTime,
            imagePath = localImgPath,
            emojiMd5 = resolvedEmojiMd5,
            avatarUrl = senderAvatarUrl,
            voicePath = resolvedVoicePath,
            voiceDurationSec = resolvedVoiceDur,
            voiceTransText = resolvedVoiceTrans,
            sendState = sendState,
        )
    }

    private fun nextFallbackTaskId(): Long {
        val now = System.currentTimeMillis()
        while (true) {
            val prev = fallbackTaskSeq.get()
            val next = if (now > prev) now else prev + 1L
            if (fallbackTaskSeq.compareAndSet(prev, next)) return next
        }
    }

    private fun allocateTaskId(alita: com.tencent.wechat.alita.interfaces.Context): Long =
        runCatching { alita.taskManager?.createTask() }.getOrNull()?.takeIf { it > 0L }
            ?: nextFallbackTaskId()

    private fun appendOptimisticMessage(
        taskId: Long,
        convId: String,
        msgType: Int,
        text: String,
        quotePreview: String? = null,
        imagePath: String = "",
        emojiMd5: String = "",
        voicePath: String = "",
        voiceDurationSec: Int = 0,
        initialProgress: Float = -1f,
    ): String {
        val optKey = "opt_$taskId"
        val nowSec = System.currentTimeMillis() / 1000L
        val opt = UiMessage(
            key = optKey,
            msgId = 0L,
            svrId = 0L,
            localId = -taskId,
            conversationId = convId,
            fromUsername = _selfUsername.value,
            senderName = "我",
            mine = true,
            text = text,
            quotePreview = quotePreview,
            msgType = msgType,
            createTimeSec = nowSec,
            imagePath = imagePath,
            emojiMd5 = emojiMd5,
            voicePath = voicePath,
            voiceDurationSec = voiceDurationSec,
            sendState = SendState.SENDING,
            uploadProgress = initialProgress,
        )
        pendingOutgoing[taskId] = PendingOutgoing(
            taskId = taskId,
            convId = convId,
            optimisticKey = optKey,
            msgType = msgType,
            text = text,
            emojiMd5 = emojiMd5,
        )
        pendingSendConv[taskId] = convId
        val bucket = msgMap.getOrPut(convId) { mutableListOf() }
        bucket.add(opt)
        trimBucket(bucket)
        publishMessages(convId, bucket, persist = false)
        return optKey
    }

    private fun markOptimisticFailed(taskId: Long, convId: String, optKey: String, callbackMsgId: Long = 0L) {
        val pending = pendingOutgoing.remove(taskId)
        pendingSendConv.remove(taskId)
        val targetConvId = pending?.convId ?: convId
        val bucket = msgMap[targetConvId] ?: return
        val effectiveOptKey = pending?.optimisticKey ?: optKey
        val effectiveCurKey = pending?.currentKey ?: effectiveOptKey
        val effectiveMsgId = if (callbackMsgId > 0L) callbackMsgId else (pending?.msgId ?: 0L)
        val idx = bucket.indexOfFirst {
            (effectiveOptKey.isNotBlank() && it.key == effectiveOptKey) ||
                (effectiveCurKey.isNotBlank() && it.key == effectiveCurKey) ||
                (effectiveMsgId != 0L && it.msgId == effectiveMsgId)
        }
        if (idx >= 0) {
            bucket[idx] = bucket[idx].copy(sendState = SendState.FAILED, uploadProgress = -1f)
            publishMessages(targetConvId, bucket, persist = false)
        }
    }

    private fun updateUploadProgress(msgId: Long, fraction: Float) {
        if (msgId > 0L) {
            for ((convId, bucket) in msgMap) {
                val idx = bucket.indexOfFirst { it.msgId == msgId && it.sendState == SendState.SENDING }
                if (idx >= 0) {
                    bucket[idx] = bucket[idx].copy(uploadProgress = fraction)
                    publishMessages(convId, bucket, persist = false)
                    return
                }
            }
        }
        val target = pendingOutgoing.values
            .filter { it.msgType == 3 || it.msgType == 34 }
            .maxByOrNull { it.createdAtMs }
            ?: pendingOutgoing.values.maxByOrNull { it.createdAtMs }
            ?: return
        val bucket = msgMap[target.convId] ?: return
        val idx = bucket.indexOfFirst {
            it.key == target.currentKey ||
                it.key == target.optimisticKey ||
                (target.msgId != 0L && it.msgId == target.msgId)
        }
        if (idx >= 0) {
            bucket[idx] = bucket[idx].copy(uploadProgress = fraction)
            publishMessages(target.convId, bucket, persist = false)
        }
    }

    private fun handleSendComplete(
        alita: com.tencent.wechat.alita.interfaces.Context,
        kind: String,
        taskId: Long,
        code: Int,
        errMsg: String?,
        msgId: Long,
    ) {
        val convId = pendingOutgoing[taskId]?.convId
            ?: pendingSendConv[taskId]
            ?: lastSentConvId
            ?: activeConversationId
        Log.i(TAG, "sendComplete[$kind] task=$taskId code=$code msgId=$msgId conv=$convId err=$errMsg")
        if (convId.isNullOrBlank()) {
            pendingOutgoing.remove(taskId)
            pendingSendConv.remove(taskId)
            return
        }

        if (code != 0) {
            markOptimisticFailed(taskId, convId, "", msgId)
            appCtx?.let { LoginFlow.verifySession(it, force = true) }
            return
        }

        val pending = pendingOutgoing.remove(taskId)
        pendingSendConv.remove(taskId)

        val bucket = msgMap.getOrPut(convId) { mutableListOf() }
        val mm = alita.messageManager
        val realRaw = if (msgId > 0L && mm != null) {
            runCatching { mm.getMessage(msgId) }.getOrNull()
        } else {
            null
        }
        if (realRaw != null) {
            handleIncomingMessage(alita, realRaw, quote = null)
        }

        val matchIdx = bucket.indexOfFirst { m ->
            (msgId > 0L && m.msgId == msgId) ||
                (realRaw != null && realRaw.msgSvrid != 0L && m.svrId == realRaw.msgSvrid) ||
                (realRaw != null && realRaw.id != 0L && m.localId == realRaw.id) ||
                (pending != null && (m.key == pending.currentKey || m.key == pending.optimisticKey || (pending.msgId > 0L && m.msgId == pending.msgId)))
        }
        if (matchIdx >= 0) {
            val cur = bucket[matchIdx]
            val fixedMsgId = if (cur.msgId == 0L && msgId > 0L) msgId else cur.msgId
            if (cur.sendState != SendState.SENT || cur.uploadProgress >= 0f || cur.msgId != fixedMsgId) {
                bucket[matchIdx] = cur.copy(
                    msgId = fixedMsgId,
                    sendState = SendState.SENT,
                    uploadProgress = -1f,
                )
                publishMessages(convId, bucket)
            }
        } else if (realRaw == null) {
            publishMessages(convId, bucket)
        }

        loadMessagesForConversation(alita, convId, force = true)
        scheduleConversationsReload(alita, 250L)
    }

    fun sendVoice(convId: String, filePath: String, durationMs: Int, onDone: ((Boolean, String) -> Unit)? = null) {
        lastSentConvId = convId
        worker.execute {
            val alita = KernelSmoke.alitaContext
            if (alita == null) {
                mainHandler.post { onDone?.invoke(false, "内核未连接") }
                return@execute
            }
            val taskId = allocateTaskId(alita)
            val durSec = ((durationMs + 500) / 1000).coerceIn(1, 60)
            val optKey = appendOptimisticMessage(
                taskId = taskId,
                convId = convId,
                msgType = 34,
                text = "[语音]",
                voicePath = filePath,
                voiceDurationSec = durSec,
                initialProgress = 0.05f,
            )
            WxVoiceOps.sendVoice(convId, filePath, durationMs, taskIdOverride = taskId) { ok, info ->
                if (!ok) {
                    worker.execute { markOptimisticFailed(taskId, convId, optKey) }
                }
                onDone?.invoke(ok, info)
            }
        }
    }

    fun sendImageFromUri(context: Context, convId: String, uri: Uri, onDone: (Boolean, String) -> Unit) {
        val ctx = context.applicationContext
        lastSentConvId = convId
        mediaWorker.execute {
            val alita = KernelSmoke.alitaContext
            val mm = alita?.messageManager
            if (mm == null) {
                mainHandler.post { onDone(false, "内核未连接") }
                return@execute
            }
            val prepared = runCatching { OutgoingImagePrep.prepare(ctx, uri) }.getOrElse { t ->
                Log.e(TAG, "prepareOutgoingImage failed: ${t.message}", t)
                mainHandler.post { onDone(false, t.message ?: "读取图片失败") }
                return@execute
            }
            val taskId = allocateTaskId(alita)
            val optKey = worker.submit<String> {
                appendOptimisticMessage(
                    taskId = taskId,
                    convId = convId,
                    msgType = 3,
                    text = "[图片]",
                    imagePath = prepared.mediaPath,
                    initialProgress = 0.05f,
                )
            }.get()
            runCatching {
                mm.sendImageMessage(taskId, convId, prepared.thumbPath, prepared.mediaPath, false)
            }.onSuccess {
                mainHandler.post { onDone(true, "正在发送图片…") }
            }.onFailure { t ->
                worker.execute { markOptimisticFailed(taskId, convId, optKey) }
                mainHandler.post { onDone(false, "发送失败：${t.message}") }
            }
        }
    }

    private fun armVoiceDownloadTimeout(msgId: Long) {
        cancelVoiceDownloadTimeout(msgId)
        val r = object : Runnable {
            override fun run() {
                val self = this
                worker.execute {
                    if (!voiceDownloadTimeouts.remove(msgId, self)) return@execute
                    val removed = pendingVoiceDownloads.remove(msgId)
                    clearMediaDownloadRequest(msgId, "voice")
                    if (!removed.isNullOrEmpty()) {
                        Log.w(TAG, "voice download timeout after 18s msgId=$msgId waiters=${removed.size}")
                        removed.forEach { cb -> mainHandler.post { cb(null) } }
                    }
                }
            }
        }
        voiceDownloadTimeouts[msgId] = r
        mainHandler.postDelayed(r, 18_000L)
    }

    private fun cancelVoiceDownloadTimeout(msgId: Long) {
        voiceDownloadTimeouts.remove(msgId)?.let { mainHandler.removeCallbacks(it) }
    }

    fun ensureVoiceDownloaded(convId: String, msg: UiMessage, onReady: (String?) -> Unit) {
        val existing = firstValidPath(msg.voicePath, downloadedMediaPathMap[msg.msgId])
        if (existing.isNotBlank()) {
            mainHandler.post { onReady(existing) }
            return
        }
        val msgId = msg.msgId
        if (msgId <= 0L) {
            mainHandler.post { onReady(null) }
            return
        }
        val gen = sessionGeneration.get()
        worker.execute {
            if (gen != sessionGeneration.get()) {
                mainHandler.post { onReady(null) }
                return@execute
            }
            val again = firstValidPath(msg.voicePath, downloadedMediaPathMap[msgId])
            if (again.isNotBlank()) {
                mainHandler.post { onReady(again) }
                return@execute
            }
            val alita = KernelSmoke.alitaContext
            val mm = alita?.messageManager
            if (mm == null) {
                mainHandler.post { onReady(null) }
                return@execute
            }
            val fresh = runCatching { mm.getMessage(msgId) }.getOrNull()
            val freshPath = firstValidPath(fresh?.mediaPath, fresh?.thumbPath)
            if (freshPath.isNotBlank()) {
                downloadedMediaPathMap[msgId] = freshPath
                mainHandler.post { onReady(freshPath) }
                return@execute
            }
            val list = pendingVoiceDownloads.getOrPut(msgId) { mutableListOf() }
            val shouldStart = list.isEmpty()
            list.add(onReady)
            if (shouldStart) {
                armVoiceDownloadTimeout(msgId)
                val taskId = allocateTaskId(alita)
                runCatching {
                    mm.downloadMessageContent(
                        taskId,
                        msgId,
                        AlitaDefineEntity.MessageDownloadType.kMessageDownloadTypeVoiceMessageVoice,
                    )
                }.onFailure {
                    cancelVoiceDownloadTimeout(msgId)
                    pendingVoiceDownloads.remove(msgId)?.forEach { cb -> mainHandler.post { cb(null) } }
                }
            }
        }
    }

    fun updateVoiceTransText(convId: String, msgKey: String, transText: String) {
        if (transText.isBlank()) return
        worker.execute {
            val bucket = msgMap[convId] ?: return@execute
            val idx = bucket.indexOfFirst { it.key == msgKey }
            if (idx >= 0) {
                bucket[idx] = bucket[idx].copy(voiceTransText = transText)
                publishMessages(convId, bucket)
            }
        }
    }

    fun updateConversationFlags(convId: String, isTop: Boolean? = null, isMute: Boolean? = null) {
        worker.execute {
            val cur = convMap[convId] ?: return@execute
            convMap[convId] = cur.copy(
                isTop = isTop ?: cur.isTop,
                isMute = isMute ?: cur.isMute,
            )
            publishConversations()
        }
    }

    fun updateDisplayNameCache(username: String, remarkOrName: String) {
        worker.execute {
            if (remarkOrName.isNotBlank()) {
                nameCache[username] = remarkOrName
                convMap[username]?.let { cur ->
                    convMap[username] = cur.copy(name = remarkOrName)
                    publishConversations()
                }
            }
        }
    }

    fun clearConversationMessages(ctx: Context, convId: String) {
        WxLocalCache.clearMessages(ctx, convId)
        worker.execute {
            msgMap.remove(convId)
            loadedHistory.remove(convId)
            _messagesByConv.value = _messagesByConv.value.toMutableMap().apply { remove(convId) }
            convMap[convId]?.let { cur ->
                convMap[convId] = cur.copy(lastText = "", lastTimeSec = 0L, unread = 0)
                publishConversations()
            }
        }
    }

    fun removeConversationLocal(ctx: Context, convId: String) {
        WxLocalCache.clearMessages(ctx, convId)
        worker.execute {
            msgMap.remove(convId)
            loadedHistory.remove(convId)
            convMap.remove(convId)
            _messagesByConv.value = _messagesByConv.value.toMutableMap().apply { remove(convId) }
            publishConversations()
        }
    }

    fun sendText(convId: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastSentConvId = convId
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val mm = alita.messageManager ?: return@execute
            val taskId = allocateTaskId(alita)
            val optKey = appendOptimisticMessage(taskId, convId, msgType = 1, text = clean)
            runCatching {
                WxMessageApi.sendText(mm, convId, clean, taskId = taskId)
            }.onFailure {
                markOptimisticFailed(taskId, convId, optKey)
            }
        }
    }

    fun sendQuote(convId: String, text: String, quoted: UiMessage) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastSentConvId = convId
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val mm = alita.messageManager ?: return@execute
            val taskId = allocateTaskId(alita)

            val freshRaw = if (quoted.msgId > 0L) {
                runCatching { mm.getMessage(quoted.msgId) }.getOrNull()
            } else {
                null
            }
            val rawQuoted = freshRaw ?: rawMsgCache[quoted.key]
            val candidateSvrId = rawQuoted?.msgSvrid?.takeIf { it > 0L } ?: quoted.svrId

            val isGroup = convId.endsWith("@chatroom")
            val selfId = resolveSelfUsername(alita)
            val selfNick = _selfNickname.value.ifBlank { selfId }
            val rawPrefixSpeaker = if (isGroup) {
                extractGroupSenderAndBody(convId, rawQuoted?.content, "").first
            } else ""

            val rawMember = rawQuoted?.chatroomMemberUsername.orEmpty()
            val rawFromUser = rawQuoted?.fromUsername.orEmpty()
            val speakerId = when {
                quoted.mine -> selfId
                rawMember.isNotBlank() &&
                    (!isGroup || (rawMember != convId && !rawMember.endsWith("@chatroom"))) ->
                    rawMember
                quoted.fromUsername.isNotBlank() &&
                    (!isGroup || (quoted.fromUsername != convId && !quoted.fromUsername.endsWith("@chatroom"))) ->
                    quoted.fromUsername
                rawFromUser.isNotBlank() &&
                    (!isGroup || (rawFromUser != convId && !rawFromUser.endsWith("@chatroom"))) ->
                    rawFromUser
                rawPrefixSpeaker.isNotBlank() && rawPrefixSpeaker != convId && !rawPrefixSpeaker.endsWith("@chatroom") ->
                    rawPrefixSpeaker
                !isGroup -> convId
                else -> ""
            }
            val displayName = when {
                quoted.mine -> selfNick
                quoted.senderName.isNotBlank() && quoted.senderName != "我" -> quoted.senderName
                speakerId.isNotBlank() -> resolveName(alita, speakerId)
                else -> ""
            }

            val rawBody = rawQuoted?.content.orEmpty()
            val cleanQuotedContent = when {
                rawBody.isNotBlank() -> if (isGroup) stripGroupSenderPrefix(rawBody) ?: rawBody else rawBody
                else -> quoted.text
            }
            val quotePreviewStr = "$displayName：${quoted.text.take(60)}"

            if (candidateSvrId <= 0L) {
                val fallbackText = "「$displayName：${quoted.text.take(80)}」\n$clean"
                val optKey = appendOptimisticMessage(taskId, convId, msgType = 1, text = fallbackText)
                runCatching {
                    WxMessageApi.sendText(mm, convId, fallbackText, taskId = taskId)
                }.onFailure { markOptimisticFailed(taskId, convId, optKey) }
                return@execute
            }

            val quotedMsgType = rawQuoted?.msgType?.takeIf { it > 0 } ?: quoted.msgType.coerceAtLeast(1)
            val optKey = appendOptimisticMessage(
                taskId = taskId,
                convId = convId,
                msgType = 49,
                text = clean,
                quotePreview = quotePreviewStr,
            )
            runCatching {
                WxMessageApi.sendQuoteStructured(
                    mm = mm,
                    toUser = convId,
                    replyText = clean,
                    quotedServerId = candidateSvrId,
                    quotedMsgType = quotedMsgType,
                    quotedFromUsername = if (isGroup) convId else speakerId,
                    quotedChatUsername = if (isGroup) speakerId else convId,
                    quotedDisplayName = displayName,
                    quotedContent = cleanQuotedContent,
                    quotedByteContent = rawQuoted?.byteContent,
                    quotedMsgSource = rawQuoted?.source.orEmpty(),
                    taskId = taskId,
                )
            }.onFailure {
                markOptimisticFailed(taskId, convId, optKey)
            }
        }
    }

    fun sendEmoji(convId: String, emojiMd5: String) {
        if (emojiMd5.isBlank()) return
        lastSentConvId = convId
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val mm = alita.messageManager ?: return@execute
            val taskId = allocateTaskId(alita)
            val localPath = customEmojiPathCache[emojiMd5].orEmpty()
            val optKey = appendOptimisticMessage(
                taskId = taskId,
                convId = convId,
                msgType = 47,
                text = "[表情]",
                imagePath = localPath,
                emojiMd5 = emojiMd5,
            )
            runCatching {
                WxMessageApi.sendEmoji(mm, convId, emojiMd5, taskId = taskId)
            }.onFailure {
                markOptimisticFailed(taskId, convId, optKey)
            }
        }
    }

    fun recallMessage(convId: String, msg: UiMessage) {
        if (!msg.mine || msg.svrId == 0L) return
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val mm = alita.messageManager ?: return@execute
            WxMessageApi.recall(mm, msg.svrId)
        }
    }

    private fun markMessageRecalled(svrId: Long) {
        for ((convId, bucket) in msgMap) {
            val idx = bucket.indexOfFirst { it.svrId == svrId }
            if (idx >= 0) {
                bucket[idx] = bucket[idx].copy(
                    text = "你撤回了一条消息",
                    quotePreview = null,
                    isRecalled = true,
                )
                publishMessages(convId, bucket)
                if (idx == bucket.lastIndex) {
                    convMap[convId]?.let { cur ->
                        convMap[convId] = cur.copy(lastText = "你撤回了一条消息")
                        publishConversations()
                    }
                }
            }
        }
    }

    fun findMessage(convId: String, msgKey: String): UiMessage? =
        _messagesByConv.value[convId]?.firstOrNull { it.key == msgKey }

    fun conversationName(convId: String): String =
        convMap[convId]?.name ?: nameCache[convId] ?: convId

    private fun trimBucket(bucket: MutableList<UiMessage>) {
        if (bucket.size <= 120) return
        val dropCount = bucket.size - 120
        repeat(dropCount) {
            val removed = bucket.removeAt(0)
            rawMsgCache.remove(removed.key)
        }
    }

    private fun resolveName(alita: com.tencent.wechat.alita.interfaces.Context, username: String): String {
        if (username.isBlank()) return ""
        if (username == "filehelper") return "文件传输助手"
        nameCache[username]?.let { return it }
        val neg = nameNegativeUntil[username]
        if (neg != null && System.currentTimeMillis() < neg) return username
        val contact = runCatching { alita.contactManager?.getContact(username) }.getOrNull()
        val resolved = contact?.remark.orEmpty().ifBlank {
            contact?.nickname.orEmpty().ifBlank {
                contact?.defaultName.orEmpty().ifBlank { username }
            }
        }
        if (resolved != username) {
            nameCache[username] = resolved
            nameNegativeUntil.remove(username)
        } else {
            nameNegativeUntil[username] = System.currentTimeMillis() + 60_000L
        }
        return resolved
    }

    @Suppress("DEPRECATION")
    private fun maybeVibrate() {
        val cfg = _settings.value
        if (cfg.doNotDisturb || !cfg.vibrateOnNewMsg) return
        val ctx = appCtx ?: return
        runCatching {
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                v.vibrate(40L)
            }
        }
    }

    fun getAvatarPathForUser(username: String, allowDownload: Boolean = true): String {
        if (username.isBlank()) return ""
        val cached = avatarPathCache[username]
        if (!cached.isNullOrBlank() && isValidFile(cached)) {
            return cached
        }
        val neg = avatarNegativeUntil[username]
        if (neg != null && System.currentTimeMillis() < neg) {
            return ""
        }
        val alita = KernelSmoke.alitaContext ?: return ""
        if (Thread.currentThread() == mediaWorkerThread) {
            return queryAvatarPath(alita, username, allowDownload)
        }
        val ref = AtomicReference("")
        val latch = CountDownLatch(1)
        mediaWorker.execute {
            try {
                ref.set(queryAvatarPath(alita, username, allowDownload))
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(800L, TimeUnit.MILLISECONDS) }
        return ref.get()
    }

    private fun queryAvatarPath(
        alita: com.tencent.wechat.alita.interfaces.Context,
        username: String,
        allowDownload: Boolean,
    ): String {
        val am = alita.avatarManager ?: return ""
        return try {
            val path = am.getAvatarPath(username, AlitaDefineEntity.AvatarImageType.kAvatarImageTypeSmall)
            if (!path.isNullOrBlank() && isValidFile(path)) {
                avatarNegativeUntil.remove(username)
                cacheAvatarPath(username, path)
                path
            } else {
                if (allowDownload && inFlightAvatarDownloads.add(username)) {
                    val taskId = alita.taskManager?.createTask() ?: System.currentTimeMillis()
                    am.downloadAvatar(taskId, username, AlitaDefineEntity.AvatarImageType.kAvatarImageTypeSmall)
                }
                avatarNegativeUntil[username] = System.currentTimeMillis() + 15_000L
                ""
            }
        } catch (t: Throwable) {
            inFlightAvatarDownloads.remove(username)
            avatarNegativeUntil[username] = System.currentTimeMillis() + 15_000L
            Log.w(TAG, "queryAvatarPath error [$username]: ${t.message}")
            ""
        }
    }

    private fun cacheAvatarPath(username: String, path: String) {
        if (avatarPathCache.size > 800) avatarPathCache.clear()
        avatarPathCache[username] = path
    }

    fun downloadImage(msgId: Long, fullSize: Boolean = true) {
        if (msgId <= 0L) return
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            if (fullSize) {
                clearMediaDownloadRequest(msgId, "image_thumb")
                clearMediaDownloadRequest(msgId, "image_full")
            }
            downloadImageInternal(alita, msgId, fullSize)
        }
    }

    fun retryEmojiDownload(msgId: Long, emojiMd5: String) {
        worker.execute {
            val alita = KernelSmoke.alitaContext ?: return@execute
            val em = alita.emojiManager
            val md5 = emojiMd5.ifBlank {
                if (msgId > 0L) runCatching { em?.getEmojiMd5FromMessage(msgId) }.getOrNull().orEmpty() else ""
            }
            if (md5.isNotBlank()) {
                val found = lookupLocalEmojiPath(alita, md5)
                if (found.isNotBlank()) {
                    patchEmojiPathInActiveChat(md5, found)
                } else if (em != null) {
                    inFlightEmojiInits.remove(md5)
                    val taskId = alita.taskManager?.createTask() ?: System.currentTimeMillis()
                    em.initEmoji(taskId, AlitaDefineEntity.EmojiPanelType.kEmojiPanelTypeCustomNormal, md5)
                }
            } else if (msgId > 0L) {
                val taskId = alita.taskManager?.createTask() ?: System.currentTimeMillis()
                alita.messageManager?.downloadMessageContent(
                    taskId,
                    msgId,
                    AlitaDefineEntity.MessageDownloadType.kMessageDownloadTypeEmojiMessageEmoji,
                )
            }
        }
    }

    private fun downloadImageInternal(
        alita: com.tencent.wechat.alita.interfaces.Context,
        msgId: Long,
        fullSize: Boolean,
    ) {
        val mm = alita.messageManager ?: return
        if (imageDownloadInFlight.putIfAbsent(msgId, true) != null) return
        try {
            val taskId = allocateTaskId(alita)
            val type = if (fullSize) {
                AlitaDefineEntity.MessageDownloadType.kMessageDownloadTypeImageMessageFullSize
            } else {
                AlitaDefineEntity.MessageDownloadType.kMessageDownloadTypeImageMessageThumb
            }
            Log.i(TAG, "request downloadImage msgId=$msgId fullSize=$fullSize")
            mm.downloadMessageContent(taskId, msgId, type)
        } catch (t: Throwable) {
            imageDownloadInFlight.remove(msgId)
            Log.w(TAG, "downloadImage failed: ${t.message}")
        }
    }

    private fun shouldRequestMediaDownload(msgId: Long, kind: String): Boolean {
        if (msgId <= 0L) return false
        val key = "${msgId}_$kind"
        val now = System.currentTimeMillis()
        val prev = mediaDownloadRequestedAt[key] ?: 0L
        if (now - prev < 15_000L) return false
        if (mediaDownloadRequestedAt.size > 500) mediaDownloadRequestedAt.clear()
        mediaDownloadRequestedAt[key] = now
        return true
    }

    private fun clearMediaDownloadRequest(msgId: Long, kind: String) {
        mediaDownloadRequestedAt.remove("${msgId}_$kind")
    }

    private fun patchMessageImagePathByMsgId(msgId: Long, path: String) {
        for ((convId, bucket) in msgMap) {
            var changed = false
            for (i in bucket.indices) {
                if (bucket[i].msgId == msgId && bucket[i].imagePath != path) {
                    bucket[i] = bucket[i].copy(imagePath = path)
                    changed = true
                }
            }
            if (changed) publishMessages(convId, bucket)
        }
    }

    private fun patchEmojiPathInActiveChat(md5: String, path: String) {
        for ((convId, bucket) in msgMap) {
            var changed = false
            for (i in bucket.indices) {
                if (bucket[i].msgType == 47 && bucket[i].emojiMd5 == md5 && bucket[i].imagePath != path) {
                    bucket[i] = bucket[i].copy(imagePath = path)
                    changed = true
                }
            }
            if (changed) publishMessages(convId, bucket)
        }
    }

    private fun resolveEmojiPathForMessage(
        alita: com.tencent.wechat.alita.interfaces.Context,
        msgId: Long,
        contentXml: String?,
        mediaPath: String?,
        thumbPath: String?,
    ): Pair<String, String> {
        val em = alita.emojiManager
        var md5 = if (msgId > 0L) runCatching { em?.getEmojiMd5FromMessage(msgId) }.getOrNull().orEmpty() else ""
        if (md5.isBlank() && !contentXml.isNullOrBlank()) {
            md5 = extractXmlAttr(contentXml, "md5")
        }
        val direct = firstValidPath(mediaPath, thumbPath)
        if (direct.isNotBlank()) return direct to md5
        if (md5.isBlank()) return "" to ""

        val found = lookupLocalEmojiPath(alita, md5)
        if (found.isNotBlank()) return found to md5

        if (em != null && inFlightEmojiInits.add(md5)) {
            runCatching {
                val taskId = alita.taskManager?.createTask() ?: System.currentTimeMillis()
                em.initEmoji(taskId, AlitaDefineEntity.EmojiPanelType.kEmojiPanelTypeCustomNormal, md5)
            }.onFailure { inFlightEmojiInits.remove(md5) }
        }
        return "" to md5
    }

    private fun lookupLocalEmojiPath(
        alita: com.tencent.wechat.alita.interfaces.Context,
        md5: String,
        allowKernelListScan: Boolean = true,
    ): String {
        dynamicEmojiPathMap[md5]?.let { if (isValidFile(it)) return it }
        customEmojiPathCache[md5]?.let { if (isValidFile(it)) return it }

        val customDir = appCtx?.let { File(it.filesDir, "custom_emojis") }
        if (customDir != null) {
            firstValidPath(File(customDir, "$md5.gif").absolutePath, File(customDir, md5).absolutePath)
                .takeIf { it.isNotBlank() }?.let { return it }
        }

        val kernelEmojiDir = appCtx?.let { File(it.filesDir, "wechat/emoji") }
        if (kernelEmojiDir != null) {
            firstValidPath(
                File(kernelEmojiDir, md5).absolutePath,
                File(kernelEmojiDir, "${md5}_thumb").absolutePath,
            ).takeIf { it.isNotBlank() }?.let { return it }
        }

        if (allowKernelListScan) {
            val emList = runCatching { alita.emojiManager?.customEmojiList?.customEmojiList }.getOrNull()
            val match = emList?.firstOrNull { it.md5 == md5 }
            if (match != null) {
                firstValidPath(match.path, match.thumbPath).takeIf { it.isNotBlank() }?.let {
                    customEmojiPathCache[md5] = it
                    return it
                }
            }
        }
        return ""
    }

    fun refreshCustomEmojis() {
        val alita = KernelSmoke.alitaContext ?: return
        val gen = sessionGeneration.get()
        mediaWorker.execute {
            if (gen == sessionGeneration.get()) {
                refreshCustomEmojisFromKernel(alita, triggerDownloads = true)
            }
        }
    }

    private fun refreshCustomEmojisFromKernel(
        alita: com.tencent.wechat.alita.interfaces.Context,
        triggerDownloads: Boolean = false,
    ) {
        if (Thread.currentThread() != mediaWorkerThread) {
            val gen = sessionGeneration.get()
            mediaWorker.execute {
                if (gen == sessionGeneration.get()) {
                    refreshCustomEmojisFromKernel(alita, triggerDownloads)
                }
            }
            return
        }
        if (!LoginFlow.state.loggedIn) return
        val em = alita.emojiManager
        val result = mutableListOf<CustomEmojiItem>()
        val seenMd5 = HashSet<String>()
        var downloadBudget = if (triggerDownloads) 12 else 0

        runCatching {
            val list = em?.customEmojiList?.customEmojiList.orEmpty()
            for (e in list) {
                val md5 = e.md5.orEmpty()
                if (md5.isBlank() || !seenMd5.add(md5)) continue
                var valid = firstValidPath(e.path, e.thumbPath)
                if (valid.isBlank()) {
                    valid = lookupLocalEmojiPath(alita, md5, allowKernelListScan = false)
                }
                if (valid.isNotBlank()) {
                    customEmojiPathCache[md5] = valid
                } else if (downloadBudget > 0 && em != null && inFlightEmojiInits.add(md5)) {
                    downloadBudget--
                    runCatching {
                        val taskId = alita.taskManager?.createTask() ?: System.currentTimeMillis()
                        em.initEmoji(taskId, AlitaDefineEntity.EmojiPanelType.kEmojiPanelTypeCustomNormal, md5)
                    }.onFailure { inFlightEmojiInits.remove(md5) }
                }
                result.add(
                    CustomEmojiItem(
                        md5 = md5,
                        thumbPath = valid.ifBlank { e.thumbPath.orEmpty() },
                        path = valid.ifBlank { e.path.orEmpty() },
                    ),
                )
            }
        }

        runCatching {
            val customDir = appCtx?.let { File(it.filesDir, "custom_emojis") }
            if (customDir != null && customDir.exists()) {
                customDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.length() > 0L) {
                        val md5 = file.nameWithoutExtension
                        customEmojiPathCache[md5] = file.absolutePath
                        if (seenMd5.add(md5)) {
                            result.add(0, CustomEmojiItem(md5 = md5, thumbPath = file.absolutePath, path = file.absolutePath))
                        }
                    }
                }
            }
        }

        if (_customEmojis.value != result) {
            _customEmojis.value = result
            WxLocalCache.saveCustomEmojis(appCtx, result)
        }
    }

    fun saveEmojiToFavorites(
        msg: UiMessage,
        onResult: (Boolean, String) -> Unit,
    ) {
        worker.execute {
            try {
                val alita = KernelSmoke.alitaContext
                val em = alita?.emojiManager
                val rawXml = rawMsgCache[msg.key]?.content.orEmpty()
                var md5 = msg.emojiMd5
                if (md5.isBlank() && msg.msgId > 0L) {
                    md5 = runCatching { em?.getEmojiMd5FromMessage(msg.msgId) }.getOrNull().orEmpty()
                }
                if (md5.isBlank() && rawXml.contains("md5=")) {
                    md5 = extractXmlAttr(rawXml, "md5")
                }
                if (md5.isBlank() && msg.imagePath.isNotBlank()) {
                    val f = File(msg.imagePath)
                    if (f.exists()) md5 = f.nameWithoutExtension
                }
                if (md5.isBlank()) {
                    mainHandler.post { onResult(false, "未获取到表情数据") }
                    return@execute
                }
                if (msg.imagePath.isNotBlank() && isValidFile(msg.imagePath)) {
                    val customDir = appCtx?.let { File(it.filesDir, "custom_emojis").apply { mkdirs() } }
                    if (customDir != null) {
                        File(msg.imagePath).copyTo(File(customDir, "$md5.gif"), overwrite = true)
                    }
                }
                if (alita != null && em != null) {
                    val taskId = allocateTaskId(alita)
                    em.emojiOperation(
                        taskId,
                        AlitaDefineEntity.EmojiPanelType.kEmojiPanelTypeCustomNormal,
                        AlitaEmojiEntity.EmojiOperationCode.kEmojiOperationCodeAddToTop,
                        arrayOf(md5),
                        0L,
                    )
                    em.initEmoji(taskId + 1, AlitaDefineEntity.EmojiPanelType.kEmojiPanelTypeCustomNormal, md5)
                }
                if (alita != null) {
                    val gen = sessionGeneration.get()
                    mediaWorker.execute {
                        if (gen == sessionGeneration.get()) {
                            refreshCustomEmojisFromKernel(alita)
                        }
                    }
                }
                mainHandler.post { onResult(true, "已添加到表情包") }
            } catch (t: Throwable) {
                mainHandler.post { onResult(false, "添加失败：${t.message}") }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun saveMediaToGallery(
        context: Context,
        sourcePath: String,
        isVideo: Boolean,
        onResult: (Boolean, String) -> Unit,
    ) {
        worker.execute {
            try {
                val srcFile = File(sourcePath)
                if (!srcFile.exists() || srcFile.length() <= 0L) {
                    mainHandler.post { onResult(false, "文件尚未下载完成") }
                    return@execute
                }
                val dirType = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                val targetDir = File(Environment.getExternalStoragePublicDirectory(dirType), "WeChat")
                if (!targetDir.exists()) targetDir.mkdirs()
                val ext = if (isVideo) ".mp4" else ".jpg"
                val targetFile = File(targetDir, "wx_${if (isVideo) "video" else "img"}_${System.currentTimeMillis()}$ext")
                srcFile.copyTo(targetFile, overwrite = true)
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    arrayOf(targetFile.absolutePath),
                    arrayOf(if (isVideo) "video/mp4" else "image/jpeg"),
                    null,
                )
                mainHandler.post { onResult(true, if (isVideo) "视频已保存至相册" else "图片已保存至相册") }
            } catch (t: Throwable) {
                mainHandler.post { onResult(false, "保存失败：${t.message}") }
            }
        }
    }

    private fun extractXmlAttr(xml: String, attr: String): String =
        Regex("""$attr="([^"]*)"""").find(xml)?.groupValues?.get(1).orEmpty()

    private fun firstValidPath(vararg paths: String?): String =
        paths.firstOrNull { !it.isNullOrBlank() && isValidFile(it) }.orEmpty()

    private fun isValidFile(path: String): Boolean {
        val f = File(path)
        return f.exists() && f.length() > 0L
    }
}
