package com.hack.wxce.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Reply
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.hack.wxce.login.QrBitmap

@Composable
fun LoginScreen() {
    val state = rememberTransformingLazyColumnState()
    LaunchedEffect(Unit) { state.scrollToItem(2) }
    val qr = remember {
        QrBitmap.encodeToPng("https://login.weixin.qq.com/l/WXCE-design-preview", 256)
            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }
    ScreenScaffold(
        scrollState = state,
        edgeButton = {
            EdgeButton(onClick = {}, buttonSize = EdgeButtonSize.Small) {
                Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
            }
        },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("扫码登录") } }
            item {
                Box(
                    Modifier.size(104.dp).clip(RoundedCornerShape(16.dp))
                        .background(Color.White).padding(6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    qr?.let {
                        Image(it, null, Modifier.size(92.dp), filterQuality = FilterQuality.None)
                    }
                }
            }
            item {
                Text(
                    "用手机微信扫一扫",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

private data class Conv(val name: String, val last: String, val time: String, val unread: Int)

private val convs = listOf(
    Conv("家庭群", "妈妈：晚上回来吃饭吗", "21:08", 3),
    Conv("张三", "[语音] 12\"", "20:41", 1),
    Conv("项目组", "李四：方案已发群文件", "19:15", 0),
    Conv("王五", "好的，明天见", "昨天", 0),
)

@Composable
fun ConversationListScreen() {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("微信") } }
            convs.forEach { c ->
                item {
                    val tonal = c.unread > 0
                    Button(
                        onClick = {},
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (tonal) ButtonDefaults.filledTonalButtonColors()
                        else ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        icon = {
                            Box {
                                Avatar(c.name, 30.dp)
                                if (tonal) Box(Modifier.align(Alignment.TopEnd).padding(start = 18.dp)) {
                                    UnreadBadge(c.unread)
                                }
                            }
                        },
                        secondaryLabel = {
                            Text(c.last, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                    ) {
                        Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Text(c.time, fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private data class Msg(val mine: Boolean, val text: String, val quote: String? = null, val placeholder: Boolean = false)

private val msgs = listOf(
    Msg(false, "晚上回来吃饭吗"),
    Msg(true, "回，大概七点", quote = "妈妈：晚上回来吃饭吗"),
    Msg(false, "[无法显示此消息]", placeholder = true),
    Msg(false, "路上注意安全"),
)

@Composable
private fun Bubble(m: Msg) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!m.mine) { Avatar("妈", 20.dp); Spacer(Modifier.width(4.dp)) }
        Column(
            Modifier.widthIn(max = 130.dp)
                .clip(RoundedCornerShape(
                    topStart = if (m.mine) 16.dp else 4.dp, topEnd = if (m.mine) 4.dp else 16.dp,
                    bottomStart = 16.dp, bottomEnd = 16.dp,
                ))
                .background(if (m.mine) cs.primaryContainer else cs.surfaceContainer)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            m.quote?.let {
                Text(
                    it, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 10.sp,
                    color = cs.onPrimaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.25f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.size(3.dp))
            }
            Text(
                m.text,
                style = MaterialTheme.typography.bodyMedium,
                fontStyle = if (m.placeholder) FontStyle.Italic else FontStyle.Normal,
                color = when {
                    m.placeholder -> cs.onSurfaceVariant
                    m.mine -> cs.onPrimaryContainer
                    else -> cs.onSurface
                },
            )
        }
    }
}

@Composable
fun ChatScreen() {
    val state = rememberTransformingLazyColumnState()
    LaunchedEffect(Unit) { state.scrollToItem(msgs.size) }
    ScreenScaffold(
        scrollState = state,
        edgeButton = {
            EdgeButton(onClick = {}, buttonSize = EdgeButtonSize.Medium) {
                Icon(Icons.Rounded.Reply, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("回复")
            }
        },
    ) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("家庭群") } }
            msgs.forEach { m -> item { Bubble(m) } }
        }
    }
}

@Composable
fun ReplyScreen() {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("回复 家庭群") } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(Icons.Rounded.Mic, Icons.Rounded.Keyboard, Icons.Rounded.EmojiEmotions).forEach {
                        FilledTonalIconButton(onClick = {}, modifier = Modifier.size(48.dp)) {
                            Icon(it, null, Modifier.size(24.dp))
                        }
                    }
                }
            }
            listOf("好的", "马上到", "在忙，稍后回你").forEach { t ->
                item {
                    Button(onClick = {}, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Text(t)
                    }
                }
            }
        }
    }
}

@Composable
fun MessageActionScreen() {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item {
                Card(onClick = {}, modifier = Modifier.fillMaxWidth()) {
                    Text("回，大概七点", style = MaterialTheme.typography.bodyMedium)
                    Text("我 · 21:09", fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                FilledTonalButton(onClick = {}, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.FormatQuote, null) }) { Text("引用回复") }
            }
            item {
                FilledTonalButton(onClick = {}, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.ContentCopy, null) }) { Text("复制") }
            }
            item {
                Button(onClick = {}, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                        iconColor = MaterialTheme.colorScheme.onError,
                    ),
                    icon = { Icon(Icons.Rounded.Undo, null) }) { Text("撤回") }
            }
        }
    }
}

@Composable
fun SettingsScreen() {
    val state = rememberTransformingLazyColumnState()
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding) {
            item { ListHeader { Text("WXCE") } }
            item {
                Card(onClick = {}, modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar("K", 32.dp)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("KMnO4", style = MaterialTheme.typography.titleSmall)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp))
                                    .background(MaterialTheme.colorScheme.primary))
                                Spacer(Modifier.width(4.dp))
                                Text("长连接已连接", fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            item {
                SwitchButton(checked = true, onCheckedChange = {}, modifier = Modifier.fillMaxWidth(),
                    label = { Text("新消息震动") })
            }
            item {
                SwitchButton(checked = false, onCheckedChange = {}, modifier = Modifier.fillMaxWidth(),
                    label = { Text("免打扰") })
            }
            item {
                FilledTonalButton(onClick = {}, modifier = Modifier.fillMaxWidth(),
                    icon = { Icon(Icons.Rounded.Logout, null) }) { Text("退出登录") }
            }
        }
    }
}
