package com.hack.wxce.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.transformedHeight
import com.hack.wxce.data.WxProfileOps
import com.hack.wxce.data.WxRepo

@Composable
fun ContactsScreen(
    onOpenChat: (String) -> Unit,
    onOpenFriendRequests: () -> Unit,
    onOpenAddFriend: () -> Unit,
) {
    val contacts by WxProfileOps.contacts.collectAsState()
    val loading by WxProfileOps.contactsLoading.collectAsState()
    val unreadReq by WxProfileOps.unreadFriendRequests.collectAsState()

    LaunchedEffect(Unit) {
        WxProfileOps.refreshContacts()
        WxProfileOps.refreshFriendRequests()
    }

    val refreshEdge: @Composable androidx.compose.foundation.layout.BoxScope.(Modifier) -> Unit = { mod ->
        EdgeButton(
            onClick = { WxProfileOps.refreshContacts() },
            modifier = mod,
            buttonSize = EdgeButtonSize.Small,
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "刷新通讯录")
        }
    }

    if (contacts.isEmpty() && loading) {
        WearLoadingScreen("正在同步联系人…", edgeButton = refreshEdge)
        return
    }

    val (groups, people) = remember(contacts) { contacts.partition { it.isGroup } }

    WearListScreen(edgeButton = refreshEdge) { spec ->
        wearHeader("header", spec, "通讯录")

        item(key = "new_friends") {
            WearRowButton(
                spec = spec,
                label = "新的朋友",
                secondary = if (unreadReq > 0) "$unreadReq 条待处理" else null,
                icon = Icons.Rounded.GroupAdd,
                colors = if (unreadReq > 0) {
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

        if (contacts.isEmpty()) {
            item(key = "empty") { WearBodyNote(spec, "暂无联系人，点击下方刷新") }
        } else {
            if (groups.isNotEmpty()) {
                wearSubHeader("sec_groups", spec, "群聊 (${groups.size})")
                itemsIndexed(groups, key = { idx, c -> "g_${c.username}_$idx" }) { _, c ->
                    WearRowButton(
                        spec = spec,
                        label = c.displayName,
                        iconContent = {
                            WearAvatar(
                                username = c.username,
                                avatarUrl = c.avatarUrl,
                                placeholderText = c.displayName,
                                size = ButtonDefaults.LargeIconSize,
                            )
                        },
                        onClick = { onOpenChat(c.username) },
                    )
                }
            }
            if (people.isNotEmpty()) {
                wearSubHeader("sec_people", spec, "联系人 (${people.size})")
                itemsIndexed(people, key = { idx, c -> "p_${c.username}_$idx" }) { _, c ->
                    WearRowButton(
                        spec = spec,
                        label = c.displayName,
                        iconContent = {
                            WearAvatar(
                                username = c.username,
                                avatarUrl = c.avatarUrl,
                                placeholderText = c.displayName,
                                size = ButtonDefaults.LargeIconSize,
                            )
                        },
                        onClick = { onOpenChat(c.username) },
                    )
                }
            }
        }
    }
}

@Composable
fun FriendRequestsScreen() {
    val ctx = LocalContext.current
    val requests by WxProfileOps.friendRequests.collectAsState()
    var handled by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(Unit) {
        WxProfileOps.refreshFriendRequests()
    }

    val refreshEdge: @Composable androidx.compose.foundation.layout.BoxScope.(Modifier) -> Unit = { mod ->
        EdgeButton(
            onClick = { WxProfileOps.refreshFriendRequests() },
            modifier = mod,
            buttonSize = EdgeButtonSize.Small,
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
        }
    }

    if (requests.isEmpty()) {
        WearEmptyScreen(
            icon = Icons.Rounded.Contacts,
            text = "暂无好友申请",
            edgeButton = refreshEdge,
        )
        return
    }

    WearListScreen(edgeButton = refreshEdge) { spec ->
        wearHeader("header", spec, "新的朋友")

        itemsIndexed(requests, key = { idx, req -> "req_${req.username}_$idx" }) { _, req ->
            val done = req.username in handled
            Card(
                onClick = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .wearTransformedHeight(this, spec),
                transformation = wearSurfaceTransformation(spec),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WearAvatar(
                        username = req.username,
                        avatarUrl = req.avatarUrl,
                        placeholderText = req.nickname,
                        size = 34.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            req.nickname,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (req.content.isNotBlank()) {
                            Text(
                                req.content,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.size(8.dp))
                if (done) {
                    Text(
                        "已处理",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        FilledTonalButton(
                            onClick = {
                                WxProfileOps.handleFriendRequest(req.username, accept = false)
                                handled = handled + req.username
                                Toast.makeText(ctx, "已标为已读", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("忽略")
                        }
                        Button(
                            onClick = {
                                WxProfileOps.handleFriendRequest(req.username, accept = true)
                                handled = handled + req.username
                                Toast.makeText(ctx, "已通过申请", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("通过")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddFriendScreen() {
    val ctx = LocalContext.current
    val searchState by WxProfileOps.searchState.collectAsState()
    val selfNickname by WxRepo.selfNickname.collectAsState()
    var keyword by remember { mutableStateOf("") }
    var verifyMsg by remember(selfNickname) {
        mutableStateOf("我是${selfNickname.ifBlank { "微信用户" }}")
    }

    LaunchedEffect(Unit) {
        WxProfileOps.clearFriendSearch()
    }

    LaunchedEffect(searchState.notice) {
        searchState.notice?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
    }

    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = { WxProfileOps.searchFriend(keyword) },
                enabled = keyword.isNotBlank() && !searchState.loading,
                modifier = mod,
                buttonSize = EdgeButtonSize.Medium,
            ) {
                if (searchState.loading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                } else {
                    Icon(Icons.Rounded.Search, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("搜索")
                }
            }
        },
    ) { spec ->
        wearHeader("header", spec, "添加好友")

        item(key = "input") {
            Card(
                onClick = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .wearTransformedHeight(this, spec),
                transformation = wearSurfaceTransformation(spec),
            ) {
                Text(
                    "微信号 / 手机号",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(4.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    if (keyword.isEmpty()) {
                        Text(
                            "输入微信号或手机号…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { WxProfileOps.searchFriend(keyword) }),
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 13.sp,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        searchState.error?.let { err ->
            item(key = "error") {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearUnitTransform(this, spec),
                )
            }
        }

        if (searchState.results.isNotEmpty()) {
            item(key = "verify_input") {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Text(
                        "打招呼验证语",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(4.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        BasicTextField(
                            value = verifyMsg,
                            onValueChange = { verifyMsg = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 12.sp,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            itemsIndexed(searchState.results, key = { idx, user -> "sr_${user.username}_$idx" }) { _, user ->
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WearAvatar(
                            username = user.username,
                            avatarUrl = user.avatarUrl,
                            placeholderText = user.nickname,
                            size = 38.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                user.nickname,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOf(user.alias, user.region).filter { it.isNotBlank() }.joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (user.signature.isNotBlank()) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            user.signature,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.size(8.dp))
                    Button(
                        onClick = { WxProfileOps.addFriend(user, verifyMsg) },
                        enabled = !searchState.adding,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (searchState.adding) "发送中…" else "添加到通讯录")
                    }
                }
            }
        }
    }
}
