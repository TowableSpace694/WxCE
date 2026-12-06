package com.hack.wxce.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.data.WxChatDetailOps
import com.hack.wxce.data.WxRepo
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun ChatDetailScreen(
    convId: String,
    onOpenChat: (String) -> Unit,
    onAfterLeaveConversation: () -> Unit,
) {
    val ctx = LocalContext.current
    val detail by WxChatDetailOps.detail.collectAsState()
    val selfUsername by WxRepo.selfUsername.collectAsState()

    var showAllMembers by remember(convId) { mutableStateOf(false) }
    var editingRemark by remember(convId) { mutableStateOf(false) }
    var remarkDraft by remember(convId) { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmQuitOrDelete by remember { mutableStateOf(false) }
    val alive = remember(convId) { AtomicBoolean(true) }

    DisposableEffect(convId) {
        alive.set(true)
        onDispose { alive.set(false) }
    }

    LaunchedEffect(convId) {
        WxChatDetailOps.loadDetail(convId, triggerRemote = true)
    }

    val info = detail?.takeIf { it.id == convId }
    val isGroup = info?.isGroup ?: convId.endsWith("@chatroom")
    val displayName = info?.displayName?.ifBlank { convId } ?: convId

    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = { WxChatDetailOps.loadDetail(convId, triggerRemote = true) },
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新资料")
            }
        },
    ) { spec ->
        wearHeader("detail_header", spec, if (isGroup) "群聊信息" else "聊天详情")

        item(key = "profile_card") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .wearUnitTransform(this, spec),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WearAvatar(
                    username = convId,
                    avatarUrl = info?.avatarUrl.orEmpty(),
                    placeholderText = displayName,
                    size = 54.dp,
                )
                Spacer(Modifier.size(6.dp))
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when {
                    isGroup && (info?.memberCount ?: 0) > 0 -> "群聊 · ${info?.memberCount} 人"
                    isGroup -> "群聊"
                    !info?.alias.isNullOrBlank() -> "微信号：${info?.alias}"
                    else -> convId
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isGroup) {
            val announcement = info?.announcement.orEmpty().trim()
            if (announcement.isNotBlank()) {
                item(key = "announcement") {
                    Card(
                        onClick = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .wearTransformedHeight(this, spec),
                        transformation = wearSurfaceTransformation(spec),
                    ) {
                        Text(
                            text = "群公告",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = announcement,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            val members = info?.members.orEmpty()
            if (members.isNotEmpty()) {
                wearSubHeader("members_sub", spec, "群成员 (${members.size})")
                val visibleMembers = if (showAllMembers) members else members.take(8)
                itemsIndexed(visibleMembers, key = { idx, m -> "m_${m.username}_$idx" }) { _, member ->
                    val roleHint = when {
                        member.isOwner -> "群主"
                        member.username == selfUsername -> "我"
                        else -> null
                    }
                    WearRowButton(
                        spec = spec,
                        label = member.displayName,
                        secondary = roleHint,
                        iconContent = {
                            WearAvatar(
                                username = member.username,
                                avatarUrl = member.avatarUrl,
                                placeholderText = member.displayName,
                                size = ButtonDefaults.LargeIconSize,
                            )
                        },
                        onClick = {
                            if (member.username != selfUsername) {
                                onOpenChat(member.username)
                            }
                        },
                    )
                }
                if (!showAllMembers && members.size > 8) {
                    item(key = "expand_members") {
                        WearRowButton(
                            spec = spec,
                            label = "查看全部 ${members.size} 位成员",
                            icon = Icons.Rounded.ExpandMore,
                            onClick = { showAllMembers = true },
                        )
                    }
                }
            }
        } else {
            if (!info?.nickname.isNullOrBlank() && info?.nickname != displayName) {
                item(key = "nick_info") {
                    WearInfoRow(spec, "微信昵称", info?.nickname.orEmpty(), Icons.Rounded.Person)
                }
            }
            if (!info?.region.isNullOrBlank()) {
                item(key = "region_info") {
                    WearInfoRow(spec, "地区", info?.region.orEmpty(), Icons.Rounded.LocationOn)
                }
            }
            if (!info?.signature.isNullOrBlank()) {
                item(key = "sig_info") {
                    WearInfoRow(spec, "个性签名", info?.signature.orEmpty(), Icons.Rounded.Info)
                }
            }

            item(key = "remark_btn") {
                WearRowButton(
                    spec = spec,
                    label = "修改备注",
                    secondary = info?.remark?.ifBlank { "未设置" } ?: "未设置",
                    icon = Icons.Rounded.Edit,
                    onClick = {
                        remarkDraft = info?.remark.orEmpty()
                        editingRemark = !editingRemark
                    },
                )
            }

            if (editingRemark) {
                item(key = "remark_editor") {
                    Card(
                        onClick = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .wearTransformedHeight(this, spec),
                        transformation = wearSurfaceTransformation(spec),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            if (remarkDraft.isEmpty()) {
                                Text(
                                    "输入备注名（留空可清除）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            BasicTextField(
                                value = remarkDraft,
                                onValueChange = { remarkDraft = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 13.sp,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.size(8.dp))
                        Button(
                            onClick = {
                                WxChatDetailOps.setRemark(convId, remarkDraft) { ok, msg ->
                                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    if (ok) editingRemark = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("保存备注")
                        }
                    }
                }
            }
        }

        wearSubHeader("settings_sub", spec, "会话设置")

        item(key = "switch_top") {
            WearRowSwitch(
                spec = spec,
                label = "置顶聊天",
                checked = info?.isTop == true,
                onCheckedChange = { WxChatDetailOps.setTop(convId, it) },
            )
        }

        item(key = "switch_mute") {
            WearRowSwitch(
                spec = spec,
                label = "消息免打扰",
                secondary = if (info?.isMute == true) "新消息不弹窗提醒" else null,
                checked = info?.isMute == true,
                onCheckedChange = { WxChatDetailOps.setMute(convId, it) },
            )
        }

        wearSubHeader("danger_sub", spec, "管理")

        item(key = "clear_history") {
            WearRowButton(
                spec = spec,
                label = "清空聊天记录",
                icon = Icons.Rounded.DeleteSweep,
                onClick = { confirmClear = true },
            )
        }

        item(key = "quit_or_delete") {
            WearRowButton(
                spec = spec,
                label = if (isGroup) "退出群聊" else "删除联系人",
                icon = if (isGroup) Icons.AutoMirrored.Rounded.ExitToApp else Icons.Rounded.DeleteForever,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    iconColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                onClick = { confirmQuitOrDelete = true },
            )
        }
    }

    RotaryDialogGuard(confirmClear)
    AlertDialog(
        visible = confirmClear,
        onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null) },
        title = { Text("清空聊天记录？") },
        text = { Text("将清除本地与内核中的该会话记录") },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmClear = false
                    WxChatDetailOps.clearHistory(ctx, convId) { _, msg ->
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        },
        dismissButton = {
            AlertDialogDefaults.DismissButton(onClick = { confirmClear = false })
        },
    )

    RotaryDialogGuard(confirmQuitOrDelete)
    AlertDialog(
        visible = confirmQuitOrDelete,
        onDismissRequest = { confirmQuitOrDelete = false },
        icon = {
            Icon(
                if (isGroup) Icons.AutoMirrored.Rounded.ExitToApp else Icons.Rounded.DeleteForever,
                contentDescription = null,
            )
        },
        title = { Text(if (isGroup) "退出群聊？" else "删除联系人？") },
        text = { Text(if (isGroup) "退出后将不再接收该群消息" else "删除后将同时清空聊天记录") },
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = {
                    confirmQuitOrDelete = false
                    if (isGroup) {
                        WxChatDetailOps.quitGroup(ctx, convId) { ok, msg ->
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            if (ok && alive.get()) onAfterLeaveConversation()
                        }
                    } else {
                        WxChatDetailOps.deleteFriend(ctx, convId) { ok, msg ->
                            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                            if (ok && alive.get()) onAfterLeaveConversation()
                        }
                    }
                },
            )
        },
        dismissButton = {
            AlertDialogDefaults.DismissButton(onClick = { confirmQuitOrDelete = false })
        },
    )
}
