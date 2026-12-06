package com.hack.wxce.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AppScaffold
import com.hack.wxce.data.NetworkStatus
import com.hack.wxce.data.SendState
import com.hack.wxce.data.UiConversation
import com.hack.wxce.data.UiMessage
import com.hack.wxce.spoof.IlinkStore

class DesignGalleryActivity : ComponentActivity() {
    private var currentScreen by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.85f }
        currentScreen = intent.getIntExtra("screen", 0)
        setContent {
            val screen = currentScreen
            val watchConf = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = WATCH_DP; screenHeightDp = WATCH_DP
                smallestScreenWidthDp = WATCH_DP
                screenLayout = (screenLayout and Configuration.SCREENLAYOUT_ROUND_MASK.inv()) or
                    Configuration.SCREENLAYOUT_ROUND_YES
            }
            val storeMode = screen in 10..13
            val outerBg = if (storeMode) Color.Black else Color.Magenta
            val targetDensity = if (storeMode) Density(4.2f, 1f) else Density(LocalDensity.current.density, 1f)
            Box(Modifier.fillMaxSize().background(outerBg), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(
                    LocalConfiguration provides watchConf,
                    LocalDensity provides targetDensity,
                ) {
                    Box(Modifier.size(WATCH_DP.dp).clip(CircleShape).background(Color.Black)) {
                        WxTheme {
                            AppScaffold {
                                when (screen) {
                                    0 -> LoginScreen()
                                    1 -> ConversationListScreen()
                                    2 -> ChatScreen()
                                    3 -> ReplyScreen()
                                    4 -> MessageActionScreen()
                                    5 -> SettingsScreen()
                                    10 -> StoreDemoConversations()
                                    11 -> StoreDemoChat()
                                    12 -> StoreDemoReply()
                                    13 -> StoreDemoQuickMenu()
                                    else -> WxceIlinkScreen(
                                        fromSettings = false,
                                        currentCredential = null,
                                        currentSource = IlinkStore.Source.NONE,
                                        onDetectEnv = { null },
                                        onUseEnvDirect = {},
                                        onSaveCredential = { _, _ -> },
                                        onClearSaved = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentScreen = intent.getIntExtra("screen", currentScreen)
    }

    companion object { const val WATCH_DP = 227 }
}

@androidx.compose.runtime.Composable
private fun StoreDemoConversations() {
    val now = System.currentTimeMillis() / 1000L
    val demoList = listOf(
        UiConversation(
            id = "demo_1",
            name = "1",
            lastText = "你好",
            lastTimeSec = now - 180L,
            unread = 3,
            isTop = true,
            isMute = false,
        ),
        UiConversation(
            id = "demo_2",
            name = "2",
            lastText = "你好呀",
            lastTimeSec = now - 1_500L,
            unread = 5,
            isTop = false,
            isMute = true,
        ),
        UiConversation(
            id = "demo_3",
            name = "3",
            lastText = "[图片]",
            lastTimeSec = now - 5_400L,
            unread = 0,
            isTop = false,
            isMute = false,
        ),
        UiConversation(
            id = "demo_4",
            name = "4",
            lastText = "[语音] 6\"",
            lastTimeSec = now - 90_000L,
            unread = 0,
            isTop = false,
            isMute = false,
        ),
    )
    RealConversationListScreen(
        conversations = demoList,
        networkStatus = NetworkStatus.CONNECTED,
        offlineDeferred = false,
        onOpenChat = {},
        onOpenMenu = {},
        onPullRefresh = {},
    )
}

@androidx.compose.runtime.Composable
private fun StoreDemoChat() {
    val now = System.currentTimeMillis() / 1000L
    val demoMsgs = listOf(
        UiMessage(
            key = "demo_1",
            msgId = 101L,
            svrId = 1000000000000000101L,
            localId = 101L,
            conversationId = "demo_1",
            fromUsername = "demo_1",
            senderName = "1",
            mine = false,
            text = "你好",
            msgType = 1,
            createTimeSec = now - 600L,
        ),
        UiMessage(
            key = "demo_2",
            msgId = 102L,
            svrId = 1000000000000000102L,
            localId = 102L,
            conversationId = "demo_1",
            fromUsername = "demo_self",
            senderName = "我",
            mine = true,
            text = "你好呀",
            quotePreview = "1: 你好",
            msgType = 49,
            createTimeSec = now - 15L,
            sendState = SendState.SENDING,
        ),
    )
    RealChatScreen(
        convId = "demo_1",
        convName = "1",
        messages = demoMsgs,
        onEnterChat = {},
        onLeaveChat = {},
        onOpenDetail = {},
        onReplyClick = {},
        onImageClick = {},
        onLongPressMessage = {},
    )
}

@androidx.compose.runtime.Composable
private fun StoreDemoReply() {
    RealReplyScreen(
        convName = "1",
        quoteMessage = null,
        onOpenCloudEmoji = {},
        onSendText = {},
        onSendVoice = { _, _ -> },
        onSendImageUri = {},
    )
}

@androidx.compose.runtime.Composable
private fun StoreDemoQuickMenu() {
    QuickMenuScreen(
        nickname = "1",
        username = "wxid_1",
        networkStatus = NetworkStatus.CONNECTED,
        unreadFriendRequests = 0,
        hasUnreadAnnouncement = true,
        hasUpdateAvailable = true,
        onOpenAccount = {},
        onOpenContacts = {},
        onOpenFriendRequests = {},
        onOpenAddFriend = {},
        onOpenMyQr = {},
        onOpenMyEmojis = {},
        onOpenAnnouncements = {},
        onOpenUpdate = {},
        onOpenSettings = {},
    )
}
