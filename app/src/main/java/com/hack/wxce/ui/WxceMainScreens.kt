package com.hack.wxce.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.data.NetworkStatus
import com.hack.wxce.data.UiConversation
import com.hack.wxce.data.formatConvTime
import com.hack.wxce.login.LoginFlow
import java.util.concurrent.atomic.AtomicLong

@Composable
fun RealLoginScreen(
    loginState: LoginFlow.State,
    bootMessage: String,
    onRetryLogin: () -> Unit,
    onRefreshQr: () -> Unit,
    onOpenIlink: () -> Unit,
) {
    val state = rememberTransformingLazyColumnState()
    val qrBitmap = loginState.qrBitmap
    val qrImage = remember(qrBitmap) { qrBitmap?.asImageBitmap() }
    val isLoggedOut = loginState.phase == LoginFlow.AuthPhase.LOGGED_OUT
    val hasError = loginState.phase == LoginFlow.AuthPhase.KICKED_OUT ||
        loginState.phase == LoginFlow.AuthPhase.ERROR ||
        !loginState.errorMessage.isNullOrBlank()

    LaunchedEffect(qrImage != null) {
        if (qrImage != null) state.scrollToItem(1)
    }

    WearListScreen(
        state = state,
        edgeButton = { mod ->
            EdgeButton(
                onClick = if (hasError && !isLoggedOut) onRetryLogin else onRefreshQr,
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
            ) {
                Icon(
                    imageVector = if (isLoggedOut) Icons.Rounded.QrCode2 else Icons.Rounded.Refresh,
                    contentDescription = if (isLoggedOut) "扫码重新登录" else "重试或刷新",
                )
            }
        },
    ) { spec ->
        val headerTitle = when (loginState.phase) {
            LoginFlow.AuthPhase.CHECKING -> "核验账号"
            LoginFlow.AuthPhase.LOGGED_OUT -> "已退出登录"
            LoginFlow.AuthPhase.KICKED_OUT -> "账号已下线"
            LoginFlow.AuthPhase.ERROR -> "登录异常"
            else -> "扫码登录"
        }
        wearHeader("header", spec, headerTitle)

        if (isLoggedOut) {
            item(key = "logged_out_card") {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "当前账号已退出",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = loginState.logoutNotice ?: "已安全退出微信账号，可随时重新扫码登录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item(key = "rescan_after_logout") {
                WearRowButton(
                    spec = spec,
                    label = "扫码重新登录",
                    icon = Icons.Rounded.QrCode2,
                    colors = ButtonDefaults.buttonColors(),
                    onClick = onRefreshQr,
                )
            }
            return@WearListScreen
        }

        if (hasError) {
            item(key = "error_card") {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (loginState.errorCode != 0) "错误码 ${loginState.errorCode}" else "需要重新验证",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = loginState.errorMessage ?: loginState.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (loginState.phase != LoginFlow.AuthPhase.KICKED_OUT) {
                item(key = "retry_btn") {
                    WearRowButton(
                        spec = spec,
                        label = "重试自动登录",
                        icon = Icons.Rounded.Refresh,
                        colors = ButtonDefaults.buttonColors(),
                        onClick = onRetryLogin,
                    )
                }
            }
            item(key = "rescan_btn") {
                WearRowButton(
                    spec = spec,
                    label = "扫码重新登录",
                    icon = Icons.Rounded.QrCode2,
                    colors = if (loginState.phase == LoginFlow.AuthPhase.KICKED_OUT) {
                        ButtonDefaults.buttonColors()
                    } else {
                        ButtonDefaults.filledTonalButtonColors()
                    },
                    onClick = onRefreshQr,
                )
            }
            if (loginState.isIlinkError) {
                item(key = "ilink_fix") {
                    WearRowButton(
                        spec = spec,
                        label = "检查 iLink 证书",
                        icon = Icons.Rounded.Key,
                        onClick = onOpenIlink,
                    )
                }
            }
            return@WearListScreen
        }

        item(key = "qr") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .wearUnitTransform(this, spec),
                contentAlignment = Alignment.Center,
            ) {
                if (qrImage != null && !loginState.qrExpired) {
                    Box(
                        Modifier
                            .size(116.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(Color.White)
                            .padding(6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = qrImage,
                            contentDescription = "微信绑定二维码",
                            modifier = Modifier.size(104.dp),
                            filterQuality = FilterQuality.None,
                        )
                    }
                } else {
                    Box(
                        Modifier
                            .size(88.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (loginState.qrExpired) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "二维码已过期",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                        } else {
                            CircularProgressIndicator()
                        }
                    }
                }
            }
        }
        item(key = "hint") {
            val hint = when {
                loginState.text.isNotBlank() && loginState.text != "未开始" -> loginState.text
                else -> bootMessage
            }
            WearBodyNote(spec, hint)
        }
        if (loginState.qrExpired) {
            item(key = "refresh_expired") {
                WearRowButton(
                    spec = spec,
                    label = "刷新二维码",
                    icon = Icons.Rounded.Refresh,
                    colors = ButtonDefaults.buttonColors(),
                    onClick = onRefreshQr,
                )
            }
        }
    }
}

@Composable
fun RealConversationListScreen(
    conversations: List<UiConversation>,
    networkStatus: NetworkStatus,
    offlineDeferred: Boolean = false,
    onOpenChat: (String) -> Unit,
    onOpenMenu: () -> Unit,
    onPullRefresh: () -> Unit,
) {
    val menuEdge: @Composable androidx.compose.foundation.layout.BoxScope.(Modifier) -> Unit = { mod ->
        EdgeButton(onClick = onOpenMenu, modifier = mod, buttonSize = EdgeButtonSize.Small) {
            Icon(Icons.Rounded.Menu, contentDescription = "快捷菜单")
        }
    }

    if (conversations.isEmpty()) {
        WearEmptyScreen(
            icon = Icons.Rounded.ChatBubbleOutline,
            text = "暂无会话，正在同步…",
            edgeButton = menuEdge,
        )
        return
    }

    val state = rememberTransformingLazyColumnState()
    val lastRefreshAtMs = remember { AtomicLong(0L) }
    val pullRefreshConnection = remember(onPullRefresh) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 8f) {
                    val now = System.currentTimeMillis()
                    val prev = lastRefreshAtMs.get()
                    if (now - prev >= 2_500L && lastRefreshAtMs.compareAndSet(prev, now)) {
                        onPullRefresh()
                    }
                }
                return Offset.Zero
            }
        }
    }

    WearListScreen(
        state = state,
        edgeButton = menuEdge,
        modifier = Modifier.nestedScroll(pullRefreshConnection),
    ) { spec ->
        item(key = "header") {
            ListHeader(
                modifier = Modifier
                    .fillMaxWidth()
                    .wearTransformedHeight(this, spec),
                transformation = wearSurfaceTransformation(spec),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("微信")
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(networkDotColor(networkStatus)),
                    )
                }
            }
        }
        if (offlineDeferred) {
            item(key = "offline_banner") {
                Card(
                    onClick = onPullRefresh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.WifiOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "离线缓存浏览中，恢复网络自动重连",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        items(conversations, key = { it.id }) { c ->
            val display = remember(c.name, c.id) { c.name.ifBlank { c.id } }
            val secondaryText = remember(c.unread, c.lastText, c.lastTimeSec, c.isMute) {
                val muteLabel = if (c.isMute) "[免打扰]" else null
                val body = c.lastText.trim().takeIf { it.isNotEmpty() && it != "[消息]" }
                val timeStr = if (body != null || c.unread > 0) {
                    formatConvTime(c.lastTimeSec).takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                listOfNotNull(muteLabel, body, timeStr).joinToString(" · ").ifEmpty { null }
            }
            val badgeBorderColor = if (c.isTop) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
            WearRowButton(
                spec = spec,
                label = display,
                secondary = secondaryText,
                colors = if (c.isTop) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                iconContent = {
                    Box(contentAlignment = Alignment.Center) {
                        WearAvatar(
                            username = c.id,
                            avatarUrl = c.avatarUrl,
                            placeholderText = display,
                            size = ButtonDefaults.LargeIconSize,
                        )
                        if (c.unread > 0) {
                            if (c.isMute) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFA5151))
                                        .border(1.dp, badgeBorderColor, CircleShape),
                                )
                            } else {
                                val badgeText = if (c.unread > 99) "99+" else c.unread.toString()
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFFA5151))
                                        .border(1.dp, badgeBorderColor, CircleShape)
                                        .padding(horizontal = 3.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = badgeText,
                                        color = Color.White,
                                        fontSize = 9.sp,
                                        lineHeight = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                },
                onClick = { onOpenChat(c.id) },
            )
        }
    }
}

@Composable
fun QuickMenuScreen(
    nickname: String,
    username: String,
    networkStatus: NetworkStatus,
    unreadFriendRequests: Int,
    hasUnreadAnnouncement: Boolean = false,
    hasUpdateAvailable: Boolean = false,
    onOpenAccount: () -> Unit,
    onOpenContacts: () -> Unit,
    onOpenFriendRequests: () -> Unit,
    onOpenAddFriend: () -> Unit,
    onOpenMyQr: () -> Unit,
    onOpenMyEmojis: () -> Unit,
    onOpenAnnouncements: () -> Unit,
    onOpenUpdate: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val displayName = nickname.ifBlank { username.ifBlank { "我的账号" } }
    val friendSub = when {
        unreadFriendRequests > 99 -> "99+ 条新申请"
        unreadFriendRequests > 0 -> "$unreadFriendRequests 条新申请"
        else -> null
    }

    WearListScreen { spec ->
        wearHeader("header", spec, "我的")

        item(key = "account") {
            WearRowButton(
                spec = spec,
                label = displayName,
                secondary = networkStatus.label,
                iconContent = {
                    WearAvatar(
                        username = username,
                        placeholderText = displayName,
                        size = ButtonDefaults.LargeIconSize,
                    )
                },
                onClick = onOpenAccount,
            )
        }

        item(key = "contacts") {
            WearRowButton(
                spec = spec,
                label = "通讯录",
                icon = Icons.Rounded.Contacts,
                onClick = onOpenContacts,
            )
        }

        item(key = "friend_requests") {
            WearRowButton(
                spec = spec,
                label = "新的朋友",
                secondary = friendSub,
                icon = Icons.Rounded.PersonAdd,
                colors = if (unreadFriendRequests > 0) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                onClick = onOpenFriendRequests,
            )
        }

        item(key = "add_friend") {
            WearRowButton(
                spec = spec,
                label = "添加好友",
                icon = Icons.Rounded.PersonAdd,
                onClick = onOpenAddFriend,
            )
        }

        item(key = "my_qr") {
            WearRowButton(
                spec = spec,
                label = "我的二维码",
                icon = Icons.Rounded.QrCode2,
                onClick = onOpenMyQr,
            )
        }

        item(key = "my_emojis") {
            WearRowButton(
                spec = spec,
                label = "我的表情包",
                icon = Icons.Rounded.EmojiEmotions,
                onClick = onOpenMyEmojis,
            )
        }

        item(key = "announcements") {
            WearRowButton(
                spec = spec,
                label = "公告中心",
                secondary = if (hasUnreadAnnouncement) "有新公告" else null,
                icon = Icons.Rounded.Campaign,
                colors = if (hasUnreadAnnouncement) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                onClick = onOpenAnnouncements,
            )
        }

        item(key = "check_update") {
            WearRowButton(
                spec = spec,
                label = "检查更新",
                secondary = if (hasUpdateAvailable) "发现新版本" else null,
                icon = Icons.Rounded.SystemUpdate,
                colors = if (hasUpdateAvailable) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.filledTonalButtonColors()
                },
                onClick = onOpenUpdate,
            )
        }

        item(key = "settings") {
            WearRowButton(
                spec = spec,
                label = "设置",
                icon = Icons.Rounded.Settings,
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
internal fun networkDotColor(status: NetworkStatus): Color = when (status) {
    NetworkStatus.CONNECTED -> MaterialTheme.colorScheme.primary
    NetworkStatus.CONNECTING -> MaterialTheme.colorScheme.tertiary
    NetworkStatus.DISCONNECTED -> MaterialTheme.colorScheme.error
}
