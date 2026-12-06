package com.hack.wxce.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.hack.wxce.MainActivity
import com.hack.wxce.cloud.WxceCloudRepo
import com.hack.wxce.data.WxProfileOps
import com.hack.wxce.data.WxRepo
import com.hack.wxce.keepalive.AppForegroundTracker
import com.hack.wxce.keepalive.KeepAliveManager
import com.hack.wxce.login.LoginFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class WxceActivity : ComponentActivity() {

    private var pendingConvId by mutableStateOf<String?>(null)

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {  }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureNotificationIntent(intent)

        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        AppForegroundTracker.setInForeground(true)
                        LoginFlow.verifySessionOnForeground(this)
                    }
                    Lifecycle.Event.ON_STOP -> AppForegroundTracker.setInForeground(false)
                    else -> Unit
                }
            },
        )

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(15_000L)
                    LoginFlow.verifySession(this@WxceActivity)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 && !KeepAliveManager.hasNotificationPermission(this)) {
            runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }

        WxRepo.ensureSettingsLoaded(this)
        WxceCloudRepo.reportLaunchOnce(this)
        val hasIlink = WxRepo.checkIlinkFast(this)
        val cachedLoggedIn = if (hasIlink) WxRepo.hydrateFromCache(this) else false
        if (hasIlink) {
            WxRepo.bootstrap(this)
        }

        setContent {
            val authSnapshot by remember {
                WxRepo.loginState.map {
                    Triple(it.loggedIn, it.phase, it.offlineDeferred)
                }.distinctUntilChanged()
            }.collectAsState(
                initial = Triple(
                    WxRepo.loginState.value.loggedIn || cachedLoggedIn,
                    WxRepo.loginState.value.phase,
                    WxRepo.loginState.value.offlineDeferred,
                ),
            )
            val (loggedIn, authPhase, offlineDeferred) = authSnapshot

            val kickedDialogState by remember {
                WxRepo.loginState.map {
                    it.kickedOut to (it.logoutNotice ?: it.errorMessage ?: "账号已在手机或其他设备退出登录，请重新扫码")
                }.distinctUntilChanged()
            }.collectAsState(initial = false to "")

            val navController = rememberSwipeDismissableNavController()
            val currentRoute by remember(navController) {
                navController.currentBackStackEntryFlow.map { it.destination.route }.distinctUntilChanged()
            }.collectAsState(initial = null)

            LaunchedEffect(loggedIn, authPhase, offlineDeferred, currentRoute, pendingConvId) {
                val current = currentRoute ?: navController.currentDestination?.route
                val onAuthOrSetup = current == null || current == ROUTE_LOGIN || current.startsWith("ilink_setup")
                if (loggedIn && current == ROUTE_LOGIN) {
                    navController.navigate(ROUTE_CONVERSATIONS) {
                        popUpTo(ROUTE_LOGIN) { inclusive = true }
                        launchSingleTop = true
                    }
                    return@LaunchedEffect
                }
                if (
                    !loggedIn &&
                    !offlineDeferred &&
                    authPhase != LoginFlow.AuthPhase.CHECKING &&
                    current != null &&
                    current != ROUTE_LOGIN &&
                    current != ROUTE_ANNOUNCEMENTS &&
                    current != ROUTE_UPDATE &&
                    !current.startsWith("ilink_setup")
                ) {
                    navController.navigate(ROUTE_LOGIN) {
                        popUpTo(0) { inclusive = true }
                        launchSingleTop = true
                    }
                    return@LaunchedEffect
                }
                val targetConv = pendingConvId
                if (loggedIn && !targetConv.isNullOrBlank() && !onAuthOrSetup) {
                    pendingConvId = null
                    navController.navigate("chat/${Uri.encode(targetConv)}") {
                        popUpTo(ROUTE_CONVERSATIONS) { inclusive = false }
                        launchSingleTop = true
                    }
                }
            }

            val initialRoute = remember {
                when {
                    !hasIlink -> ROUTE_ILINK_SETUP
                    cachedLoggedIn || WxRepo.loginState.value.loggedIn -> ROUTE_CONVERSATIONS
                    else -> ROUTE_LOGIN
                }
            }

            val squareScreenMode by remember {
                WxRepo.settings.map { it.squareScreenMode }.distinctUntilChanged()
            }.collectAsState(initial = WxRepo.settings.value.squareScreenMode)

            CompositionLocalProvider(LocalSquareScreenMode provides squareScreenMode) {
                WxTheme {
                    AppScaffold {
                    SwipeDismissableNavHost(
                        navController = navController,
                        startDestination = initialRoute,
                    ) {
                        composable(
                            route = ROUTE_ILINK_SETUP,
                            arguments = listOf(
                                navArgument("fromSettings") {
                                    type = NavType.BoolType
                                    defaultValue = false
                                },
                            ),
                        ) { entry ->
                            val fromSettings = entry.arguments?.getBoolean("fromSettings") ?: false
                            val ilinkCredential by WxRepo.ilinkCredential.collectAsState()
                            val ilinkSource by WxRepo.ilinkSource.collectAsState()
                            WxceIlinkScreen(
                                fromSettings = fromSettings,
                                currentCredential = ilinkCredential,
                                currentSource = ilinkSource,
                                onDetectEnv = { WxRepo.detectEnvironmentIlink(this@WxceActivity) },
                                onUseEnvDirect = {
                                    if (WxRepo.checkIlink(this@WxceActivity)) {
                                        WxRepo.bootstrap(this@WxceActivity)
                                        navController.navigate(ROUTE_LOGIN) {
                                            popUpTo(0) { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onSaveCredential = { cred, overrideEnv ->
                                    WxRepo.saveIlink(this@WxceActivity, cred, overrideEnv)
                                    if (fromSettings) {
                                        Toast.makeText(
                                            this@WxceActivity,
                                            "iLink 证书已保存，重启应用生效",
                                            Toast.LENGTH_LONG,
                                        ).show()
                                        navController.popBackStack()
                                    } else {
                                        WxRepo.bootstrap(this@WxceActivity)
                                        navController.navigate(ROUTE_LOGIN) {
                                            popUpTo(0) { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onClearSaved = {
                                    WxRepo.clearSavedIlink(this@WxceActivity)
                                    Toast.makeText(
                                        this@WxceActivity,
                                        "已清除手动保存的证书",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            )
                        }

                        composable(ROUTE_LOGIN) {
                            val loginState by WxRepo.loginState.collectAsState()
                            val bootMessage by WxRepo.bootMessage.collectAsState()
                            RealLoginScreen(
                                loginState = loginState,
                                bootMessage = bootMessage,
                                onRetryLogin = { LoginFlow.retryLastAction(this@WxceActivity) },
                                onRefreshQr = { WxRepo.refreshQr(this@WxceActivity) },
                                onOpenIlink = { navController.navigate("ilink_setup?fromSettings=true") },
                            )
                        }

                        composable(ROUTE_CONVERSATIONS) {
                            val conversations by WxRepo.conversations.collectAsState()
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            RealConversationListScreen(
                                conversations = conversations,
                                networkStatus = networkStatus,
                                offlineDeferred = offlineDeferred,
                                onOpenChat = { convId ->
                                    if (convId.isNotBlank()) {
                                        navController.navigate("chat/${Uri.encode(convId)}")
                                    }
                                },
                                onOpenMenu = { navController.navigate(ROUTE_MENU) },
                                onPullRefresh = { WxRepo.syncAllAndReconnect() },
                            )
                        }

                        composable(ROUTE_MENU) {
                            val nickname by WxRepo.selfNickname.collectAsState()
                            val username by WxRepo.selfUsername.collectAsState()
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            val unreadReqs by WxProfileOps.unreadFriendRequests.collectAsState()
                            val hasUnreadAnn by WxceCloudRepo.hasUnreadAnnouncement.collectAsState()
                            val hasUpdate by WxceCloudRepo.hasUpdateBadge.collectAsState()
                            QuickMenuScreen(
                                nickname = nickname,
                                username = username,
                                networkStatus = networkStatus,
                                unreadFriendRequests = unreadReqs,
                                hasUnreadAnnouncement = hasUnreadAnn,
                                hasUpdateAvailable = hasUpdate,
                                onOpenAccount = { navController.navigate(ROUTE_ACCOUNT) },
                                onOpenContacts = { navController.navigate(ROUTE_CONTACTS) },
                                onOpenFriendRequests = { navController.navigate(ROUTE_FRIEND_REQUESTS) },
                                onOpenAddFriend = { navController.navigate(ROUTE_ADD_FRIEND) },
                                onOpenMyQr = { navController.navigate(ROUTE_MY_QR) },
                                onOpenMyEmojis = { navController.navigate(ROUTE_MY_EMOJIS) },
                                onOpenAnnouncements = { navController.navigate(ROUTE_ANNOUNCEMENTS) },
                                onOpenUpdate = { navController.navigate(ROUTE_UPDATE) },
                                onOpenSettings = { navController.navigate(ROUTE_SETTINGS) },
                            )
                        }

                        composable(ROUTE_CONTACTS) {
                            ContactsScreen(
                                onOpenChat = { convId ->
                                    if (convId.isNotBlank()) {
                                        navController.navigate("chat/${Uri.encode(convId)}")
                                    }
                                },
                                onOpenFriendRequests = { navController.navigate(ROUTE_FRIEND_REQUESTS) },
                                onOpenAddFriend = { navController.navigate(ROUTE_ADD_FRIEND) },
                            )
                        }

                        composable(ROUTE_FRIEND_REQUESTS) {
                            FriendRequestsScreen()
                        }

                        composable(ROUTE_ADD_FRIEND) {
                            AddFriendScreen()
                        }

                        composable(ROUTE_ACCOUNT) {
                            val nickname by WxRepo.selfNickname.collectAsState()
                            val username by WxRepo.selfUsername.collectAsState()
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            val loggingOut by remember {
                                WxRepo.loginState.map { it.loggingOut }.distinctUntilChanged()
                            }.collectAsState(initial = WxRepo.loginState.value.loggingOut)
                            AccountDetailScreen(
                                nickname = nickname,
                                username = username,
                                networkStatus = networkStatus,
                                loggingOut = loggingOut,
                                onLogout = { WxRepo.logout(this@WxceActivity) },
                            )
                        }

                        composable(ROUTE_MY_QR) {
                            MyQrCodeScreen()
                        }

                        composable(ROUTE_MY_EMOJIS) {
                            WxCloudEmojiScreen(onSelectEmojiMd5 = null)
                        }

                        composable(
                            route = "chat/{convId}",
                            arguments = listOf(navArgument("convId") { type = NavType.StringType }),
                        ) { entry ->
                            val convId = entry.arguments?.getString("convId").orEmpty()
                            val convName by remember(convId) {
                                WxRepo.conversations.map { list ->
                                    list.firstOrNull { it.id == convId }?.name ?: WxRepo.conversationName(convId)
                                }.distinctUntilChanged()
                            }.collectAsState(initial = WxRepo.conversationName(convId))
                            val msgs by remember(convId) {
                                WxRepo.messagesFlowFor(convId)
                            }.collectAsState(initial = WxRepo.messagesByConv.value[convId].orEmpty())

                            RealChatScreen(
                                convId = convId,
                                convName = convName,
                                messages = msgs,
                                onEnterChat = { WxRepo.openConversation(convId) },
                                onLeaveChat = { WxRepo.closeConversation(convId) },
                                onOpenDetail = {
                                    if (convId.isNotBlank()) {
                                        navController.navigate("chat_detail/${Uri.encode(convId)}") {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onReplyClick = {
                                    if (convId.isNotBlank()) {
                                        navController.navigate("reply/${Uri.encode(convId)}")
                                    }
                                },
                                onImageClick = { path ->
                                    if (path.isNotBlank()) {
                                        navController.navigate("image_preview?path=${Uri.encode(path)}")
                                    }
                                },
                                onLongPressMessage = { msg ->
                                    if (convId.isNotBlank() && msg.key.isNotBlank()) {
                                        navController.navigate(
                                            "action/${Uri.encode(convId)}/${Uri.encode(msg.key)}",
                                        )
                                    }
                                },
                            )
                        }

                        composable(
                            route = "chat_detail/{convId}",
                            arguments = listOf(navArgument("convId") { type = NavType.StringType }),
                        ) { entry ->
                            val convId = entry.arguments?.getString("convId").orEmpty()
                            ChatDetailScreen(
                                convId = convId,
                                onOpenChat = { targetId ->
                                    if (targetId.isNotBlank()) {
                                        navController.navigate("chat/${Uri.encode(targetId)}") {
                                            launchSingleTop = true
                                        }
                                    }
                                },
                                onAfterLeaveConversation = {
                                    if (navController.currentDestination?.route == "chat_detail/{convId}") {
                                        navController.navigate(ROUTE_CONVERSATIONS) {
                                            popUpTo(ROUTE_CONVERSATIONS) { inclusive = true }
                                            launchSingleTop = true
                                        }
                                    }
                                },
                            )
                        }

                        composable(
                            route = "reply/{convId}?quoteKey={quoteKey}",
                            arguments = listOf(
                                navArgument("convId") { type = NavType.StringType },
                                navArgument("quoteKey") {
                                    type = NavType.StringType
                                    nullable = true
                                    defaultValue = null
                                },
                            ),
                        ) { entry ->
                            val convId = entry.arguments?.getString("convId").orEmpty()
                            val quoteKey = entry.arguments?.getString("quoteKey")
                            val convName = remember(convId) { WxRepo.conversationName(convId) }
                            val quoteMsg = remember(convId, quoteKey) {
                                quoteKey?.let { WxRepo.findMessage(convId, it) }
                            }
                            RealReplyScreen(
                                convName = convName,
                                quoteMessage = quoteMsg,
                                onOpenCloudEmoji = {
                                    if (convId.isNotBlank()) {
                                        navController.navigate("cloud_emoji/${Uri.encode(convId)}")
                                    }
                                },
                                onSendText = { text ->
                                    if (quoteMsg != null) {
                                        WxRepo.sendQuote(convId, text, quoteMsg)
                                    } else {
                                        WxRepo.sendText(convId, text)
                                    }
                                    navController.popBackStack("chat/{convId}", inclusive = false)
                                },
                                onSendVoice = { path, durationMs ->
                                    WxRepo.sendVoice(convId, path, durationMs) { ok, info ->
                                        Toast.makeText(this@WxceActivity, info, Toast.LENGTH_SHORT).show()
                                        if (ok && navController.currentDestination?.route == "reply/{convId}?quoteKey={quoteKey}") {
                                            navController.popBackStack("chat/{convId}", inclusive = false)
                                        }
                                    }
                                },
                                onSendImageUri = { uri ->
                                    WxRepo.sendImageFromUri(this@WxceActivity, convId, uri) { ok, info ->
                                        Toast.makeText(this@WxceActivity, info, Toast.LENGTH_SHORT).show()
                                        if (ok && navController.currentDestination?.route == "reply/{convId}?quoteKey={quoteKey}") {
                                            navController.popBackStack("chat/{convId}", inclusive = false)
                                        }
                                    }
                                },
                            )
                        }

                        composable(
                            route = "cloud_emoji/{convId}",
                            arguments = listOf(navArgument("convId") { type = NavType.StringType }),
                        ) { entry ->
                            val convId = entry.arguments?.getString("convId").orEmpty()
                            WxCloudEmojiScreen(
                                onSelectEmojiMd5 = { md5 ->
                                    WxRepo.sendEmoji(convId, md5)
                                    navController.popBackStack("chat/{convId}", inclusive = false)
                                },
                            )
                        }

                        composable(
                            route = "image_preview?path={path}",
                            arguments = listOf(
                                navArgument("path") {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                            ),
                        ) { entry ->
                            val path = entry.arguments?.getString("path").orEmpty()
                            WxImagePreviewScreen(
                                imagePath = path,
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = "action/{convId}/{msgKey}",
                            arguments = listOf(
                                navArgument("convId") { type = NavType.StringType },
                                navArgument("msgKey") { type = NavType.StringType },
                            ),
                        ) { entry ->
                            val convId = entry.arguments?.getString("convId").orEmpty()
                            val msgKey = entry.arguments?.getString("msgKey").orEmpty()
                            val msg = remember(convId, msgKey) { WxRepo.findMessage(convId, msgKey) }
                            RealMessageActionScreen(
                                convId = convId,
                                message = msg,
                                onQuoteReply = {
                                    if (convId.isNotBlank() && msgKey.isNotBlank()) {
                                        navController.navigate(
                                            "reply/${Uri.encode(convId)}?quoteKey=${Uri.encode(msgKey)}",
                                        )
                                    }
                                },
                                onCopied = { navController.popBackStack() },
                                onAddEmojiFavorite = { target ->
                                    WxRepo.saveEmojiToFavorites(target) { ok, info ->
                                        Toast.makeText(this@WxceActivity, info, Toast.LENGTH_SHORT).show()
                                        if (ok && navController.currentDestination?.route == "action/{convId}/{msgKey}") {
                                            navController.popBackStack()
                                        }
                                    }
                                },
                                onSaveToGallery = { target ->
                                    WxRepo.saveMediaToGallery(this@WxceActivity, target.imagePath, isVideo = false) { ok, info ->
                                        Toast.makeText(this@WxceActivity, info, Toast.LENGTH_SHORT).show()
                                        if (ok && navController.currentDestination?.route == "action/{convId}/{msgKey}") {
                                            navController.popBackStack()
                                        }
                                    }
                                },
                                onRecall = { target ->
                                    WxRepo.recallMessage(convId, target)
                                },
                                onDone = { navController.popBackStack() },
                            )
                        }

                        composable(ROUTE_SETTINGS) {
                            val selfNickname by WxRepo.selfNickname.collectAsState()
                            val selfUsername by WxRepo.selfUsername.collectAsState()
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            val settings by WxRepo.settings.collectAsState()
                            val ilinkCredential by WxRepo.ilinkCredential.collectAsState()
                            val ilinkSource by WxRepo.ilinkSource.collectAsState()
                            val hasUnreadAnn by WxceCloudRepo.hasUnreadAnnouncement.collectAsState()
                            val hasUpdate by WxceCloudRepo.hasUpdateBadge.collectAsState()
                            val loggingOut by remember {
                                WxRepo.loginState.map { it.loggingOut }.distinctUntilChanged()
                            }.collectAsState(initial = WxRepo.loginState.value.loggingOut)
                            RealSettingsScreen(
                                nickname = selfNickname,
                                username = selfUsername,
                                networkStatus = networkStatus,
                                settings = settings,
                                ilinkCredential = ilinkCredential,
                                ilinkSource = ilinkSource,
                                onOpenAccount = { navController.navigate(ROUTE_ACCOUNT) },
                                onOpenNotify = { navController.navigate(ROUTE_SETTINGS_NOTIFY) },
                                onOpenKeepAlive = { navController.navigate(ROUTE_SETTINGS_KEEPALIVE) },
                                onToggleSquareScreen = { WxRepo.setSquareScreenMode(it) },
                                onOpenStorage = { navController.navigate(ROUTE_SETTINGS_STORAGE) },
                                onOpenIlink = { navController.navigate("ilink_setup?fromSettings=true") },
                                onOpenDebug = { startActivity(Intent(this@WxceActivity, MainActivity::class.java)) },
                                onOpenAnnouncements = { navController.navigate(ROUTE_ANNOUNCEMENTS) },
                                onOpenUpdate = { navController.navigate(ROUTE_UPDATE) },
                                onOpenAbout = { navController.navigate(ROUTE_SETTINGS_ABOUT) },
                                hasUnreadAnnouncement = hasUnreadAnn,
                                hasUpdateAvailable = hasUpdate,
                                loggingOut = loggingOut,
                                onLogout = { WxRepo.logout(this@WxceActivity) },
                            )
                        }

                        composable(ROUTE_ANNOUNCEMENTS) {
                            AnnouncementsScreen()
                        }

                        composable(ROUTE_UPDATE) {
                            UpdateScreen()
                        }

                        composable(ROUTE_SETTINGS_NOTIFY) {
                            val settings by WxRepo.settings.collectAsState()
                            NotificationSettingsScreen(
                                settings = settings,
                                onToggleNotify = { WxRepo.setNotifyEnabled(it) },
                                onToggleSound = { WxRepo.setNotifySound(it) },
                                onToggleVibrate = { WxRepo.setVibrate(it) },
                                onToggleDnd = { WxRepo.setDoNotDisturb(it) },
                            )
                        }

                        composable(ROUTE_SETTINGS_KEEPALIVE) {
                            val settings by WxRepo.settings.collectAsState()
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            KeepAliveSettingsScreen(
                                settings = settings,
                                networkStatus = networkStatus,
                                onToggleKeepAlive = { WxRepo.setKeepAliveEnabled(this@WxceActivity, it) },
                                onSyncReconnect = { WxRepo.syncAllAndReconnect() },
                            )
                        }

                        composable(ROUTE_SETTINGS_STORAGE) {
                            StorageSettingsScreen(onSyncAll = { WxRepo.syncAllAndReconnect() })
                        }

                        composable(ROUTE_SETTINGS_ABOUT) {
                            val networkStatus by WxRepo.networkStatus.collectAsState()
                            AboutScreen(networkStatus = networkStatus)
                        }
                    }

                    RotaryDialogGuard(kickedDialogState.first)
                    AlertDialog(
                        visible = kickedDialogState.first,
                        onDismissRequest = { LoginFlow.dismissKickedOut() },
                        icon = { Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null) },
                        title = { Text("账号已退出登录") },
                        text = { Text(kickedDialogState.second) },
                        confirmButton = {
                            AlertDialogDefaults.ConfirmButton(
                                onClick = { LoginFlow.dismissKickedOut() },
                            )
                        },
                    )
                }
            }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureNotificationIntent(intent)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (handleRotaryMotion(ev)) return true
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL && !RotaryEventCompat.isRotarySource(ev)) {
            val standard = RotaryEventCompat.obtainStandardRotaryEvent(ev)
            if (standard != null) {
                return try {
                    super.dispatchGenericMotionEvent(standard)
                } finally {
                    standard.recycle()
                }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun handleRotaryMotion(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return false
        if (RotaryHub.isSuspended) return false
        val axis = RotaryEventCompat.extractAxisValue(event)
        if (axis == 0f) return false
        val step = (-axis * RotaryEventCompat.PIXELS_PER_STEP * 1.25f).coerceIn(-240f, 240f)
        if (RotaryHub.dispatch(step)) return true
        val state = RotaryHub.current ?: return false
        val atBoundary = (step > 0f && !state.canScrollForward) || (step < 0f && !state.canScrollBackward)
        if (atBoundary) return false
        lifecycleScope.launch {
            runCatching { state.scrollBy(step) }
        }
        return true
    }

    private fun captureNotificationIntent(intent: Intent?) {
        val convId = intent?.getStringExtra(EXTRA_CONVERSATION_ID)?.trim()
        if (!convId.isNullOrEmpty()) {
            pendingConvId = convId
        }
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "extra_conv_id"

        private const val ROUTE_ILINK_SETUP = "ilink_setup?fromSettings={fromSettings}"
        private const val ROUTE_LOGIN = "login"
        private const val ROUTE_CONVERSATIONS = "conversations"
        private const val ROUTE_MENU = "menu"
        private const val ROUTE_CONTACTS = "contacts"
        private const val ROUTE_FRIEND_REQUESTS = "friend_requests"
        private const val ROUTE_ADD_FRIEND = "add_friend"
        private const val ROUTE_ACCOUNT = "account"
        private const val ROUTE_MY_QR = "my_qr"
        private const val ROUTE_MY_EMOJIS = "cloud_emoji_manage"
        private const val ROUTE_SETTINGS = "settings"
        private const val ROUTE_SETTINGS_NOTIFY = "settings_notify"
        private const val ROUTE_SETTINGS_KEEPALIVE = "settings_keepalive"
        private const val ROUTE_SETTINGS_STORAGE = "settings_storage"
        private const val ROUTE_SETTINGS_ABOUT = "settings_about"
        private const val ROUTE_ANNOUNCEMENTS = "announcements"
        private const val ROUTE_UPDATE = "update"
    }
}
