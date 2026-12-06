package com.hack.wxce.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.hack.wxce.audio.VoiceEngine
import com.hack.wxce.data.SendState
import com.hack.wxce.data.UiMessage
import com.hack.wxce.data.WxRepo
import com.hack.wxce.data.WxVoiceOps
import com.hack.wxce.data.formatChatTimeDivider
import com.hack.wxce.data.formatMsgTime
import com.hack.wxce.data.shouldShowChatTimeDivider
import com.hack.wxce.media.AsyncAnimatedStickerView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@Composable
fun RealChatScreen(
    convId: String,
    convName: String,
    messages: List<UiMessage>,
    onEnterChat: () -> Unit,
    onLeaveChat: () -> Unit,
    onOpenDetail: () -> Unit,
    onReplyClick: () -> Unit,
    onImageClick: (String) -> Unit,
    onLongPressMessage: (UiMessage) -> Unit,
) {
    val ctx = LocalContext.current
    val playingKey by VoiceEngine.playingKey.collectAsState()
    val alive = remember(convId) { AtomicBoolean(true) }

    DisposableEffect(convId) {
        alive.set(true)
        onEnterChat()
        onDispose {
            alive.set(false)
            VoiceEngine.stopPlaying()
            onLeaveChat()
        }
    }

    val state = rememberTransformingLazyColumnState()
    BindRotaryListState(state)
    val spec = rememberWearTransformationSpec()
    val isGroup = convId.endsWith("@chatroom")
    val cfg = LocalConfiguration.current
    val density = LocalDensity.current
    val leftSwipeThresholdPx = remember(density) { with(density) { 64.dp.toPx() } }
    val bubbleMaxW = remember(cfg.screenWidthDp) {
        (cfg.screenWidthDp * 0.72f).coerceIn(136f, 260f).dp
    }
    val lastMessageKey = messages.lastOrNull()?.key
    var prevLastMessageKey by remember(convId) { mutableStateOf<String?>(null) }

    val isNearBottom by remember { derivedStateOf { !state.canScrollForward } }
    val isScrolling by remember { derivedStateOf { state.isScrollInProgress } }

    LaunchedEffect(lastMessageKey) {
        if (messages.isNotEmpty() && lastMessageKey != prevLastMessageKey &&
            (prevLastMessageKey == null || isNearBottom)
        ) {
            state.scrollToItem(messages.size)
            runCatching { state.scrollBy(state.layoutInfo.viewportSize.height.toFloat()) }
        }
        prevLastMessageKey = lastMessageKey
    }

    val leftSwipeModifier = Modifier.pointerInput(convId, leftSwipeThresholdPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var totalDx = 0f
            var totalDy = 0f
            var triggered = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                totalDx += change.position.x - change.previousPosition.x
                totalDy += change.position.y - change.previousPosition.y
                if (!triggered && totalDx < -leftSwipeThresholdPx && abs(totalDx) > abs(totalDy) * 1.4f) {
                    triggered = true
                    change.consume()
                    onOpenDetail()
                    break
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().then(leftSwipeModifier)) {
        ScreenScaffold(
            scrollState = state,
            edgeButton = {
                EdgeButton(
                    onClick = onReplyClick,
                    modifier = Modifier.wearEdgeButtonScrolls(state),
                    buttonSize = EdgeButtonSize.Medium,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("回复")
                }
            },
        ) { padding ->
            val dir = LocalLayoutDirection.current
            val sideMargin = (cfg.screenWidthDp * 0.052f).dp
            val listPadding = PaddingValues(
                start = padding.calculateStartPadding(dir) + sideMargin,
                end = padding.calculateEndPadding(dir) + sideMargin,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding(),
            )
            TransformingLazyColumn(
                modifier = Modifier.fillMaxSize(),
                state = state,
                contentPadding = listPadding,
            ) {
                item(key = "chat_header") {
                    ListHeader(
                        modifier = Modifier
                            .fillMaxWidth()
                            .wearTransformedHeight(this, spec)
                            .clickable(onClick = onOpenDetail),
                        transformation = wearSurfaceTransformation(spec),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                convName.ifBlank { convId },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "聊天详情",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (messages.isEmpty()) {
                    item(key = "chat_empty") {
                        WearBodyNote(spec, "暂无消息（左滑查看详情）")
                    }
                } else {
                    itemsIndexed(messages, key = { _, m -> m.key }) { index, m ->
                        val prevSec = if (index > 0) messages[index - 1].createTimeSec else null
                        val timeDivider = remember(prevSec, m.createTimeSec) {
                            if (shouldShowChatTimeDivider(prevSec, m.createTimeSec)) {
                                formatChatTimeDivider(m.createTimeSec)
                            } else {
                                ""
                            }
                        }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (timeDivider.isNotEmpty()) {
                                Text(
                                    text = timeDivider,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp, bottom = 4.dp),
                                )
                            }
                            RealBubble(
                                m = m,
                                bubbleMaxW = bubbleMaxW,
                                isGroup = isGroup,
                                isScrolling = isScrolling,
                                isPlayingVoice = playingKey == m.key,
                                onImageClick = onImageClick,
                                onVoiceClick = { msg ->
                                    if (playingKey == msg.key) {
                                        VoiceEngine.stopPlaying()
                                    } else {
                                        WxRepo.ensureVoiceDownloaded(convId, msg) { path ->
                                            if (!alive.get()) return@ensureVoiceDownloaded
                                            if (path.isNullOrBlank()) {
                                                Toast.makeText(ctx, "语音下载失败，请重试", Toast.LENGTH_SHORT).show()
                                            } else {
                                                VoiceEngine.togglePlay(ctx, msg.key, path) { err ->
                                                    if (alive.get()) {
                                                        Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                onLongPressMessage = onLongPressMessage,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RealBubble(
    m: UiMessage,
    bubbleMaxW: Dp,
    isGroup: Boolean,
    isScrolling: Boolean,
    isPlayingVoice: Boolean,
    onImageClick: (String) -> Unit,
    onVoiceClick: (UiMessage) -> Unit,
    onLongPressMessage: (UiMessage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    if (m.isRecalled) {
        Text(
            text = m.text,
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = modifier.padding(vertical = 4.dp),
        )
        return
    }

    val hasMediaPath = m.imagePath.isNotBlank()
    val roundShape = MaterialTheme.shapes.large
    val tightCorner = MaterialTheme.shapes.extraSmall.topStart
    val bubbleShape = if (m.mine) {
        roundShape.copy(topEnd = tightCorner, bottomEnd = tightCorner)
    } else {
        roundShape.copy(topStart = tightCorner, bottomStart = tightCorner)
    }

    Row(
        modifier = modifier.padding(vertical = 2.dp),
        horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = if (m.mine) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (m.mine && m.sendState != SendState.SENT) {
            SendStatusIndicator(
                state = m.sendState,
                progress = m.uploadProgress,
                showInlineProgress = m.msgType != 3,
            )
            Spacer(Modifier.width(6.dp))
        }

        if (!m.mine) {
            WearAvatar(
                username = m.fromUsername,
                avatarUrl = m.avatarUrl,
                placeholderText = m.senderName.ifBlank { m.fromUsername },
                size = 26.dp,
            )
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }

        Column(horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
            if (isGroup && !m.mine && m.senderName.isNotBlank()) {
                Text(
                    text = m.senderName,
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }

            if (m.msgType == 3) {
                Box(contentAlignment = Alignment.Center) {
                    AsyncMediaImage(
                        filePath = m.imagePath,
                        maxSize = 148.dp,
                        onClick = {
                            if (hasMediaPath) {
                                onImageClick(m.imagePath)
                            } else if (m.msgId > 0L) {
                                WxRepo.downloadImage(m.msgId, fullSize = true)
                                Toast.makeText(ctx, "正在下载原图…", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onLongPress = { onLongPressMessage(m) },
                    )
                    if (m.sendState == SendState.SENDING) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clip(MaterialTheme.shapes.medium)
                                .background(Color.Black.copy(alpha = 0.48f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (m.uploadProgress >= 0f) {
                                CircularProgressIndicator(
                                    progress = { m.uploadProgress.coerceIn(0f, 1f) },
                                    modifier = Modifier.size(38.dp),
                                    strokeWidth = 3.dp,
                                )
                                Text(
                                    text = "${(m.uploadProgress * 100f).toInt().coerceIn(1, 99)}%",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(34.dp),
                                    strokeWidth = 3.dp,
                                )
                            }
                        }
                    }
                }
                return@Column
            }

            if (m.msgType == 47 && hasMediaPath) {
                Box(
                    Modifier
                        .clip(MaterialTheme.shapes.medium)
                        .background(cs.surfaceContainer)
                        .combinedClickable(
                            onClick = { onImageClick(m.imagePath) },
                            onLongClick = { onLongPressMessage(m) },
                        )
                        .padding(4.dp),
                ) {
                    AsyncAnimatedStickerView(
                        filePath = m.imagePath,
                        isScrolling = isScrolling,
                        modifier = Modifier.sizeIn(maxWidth = 104.dp, maxHeight = 104.dp),
                    )
                }
                return@Column
            }

            if (m.msgType == 34) {
                val contentColor = if (m.mine) cs.onPrimaryContainer else cs.onSurface
                val durText = "${m.voiceDurationSec.coerceAtLeast(1)}\""
                Column(
                    Modifier
                        .widthIn(min = 76.dp, max = bubbleMaxW)
                        .clip(bubbleShape)
                        .background(if (m.mine) cs.primaryContainer else cs.surfaceContainer)
                        .combinedClickable(
                            onClick = { onVoiceClick(m) },
                            onLongClick = { onLongPressMessage(m) },
                        )
                        .padding(ButtonDefaults.ContentPadding),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlayingVoice) Icons.Rounded.GraphicEq else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "播放语音",
                            tint = if (isPlayingVoice) cs.primary else contentColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (isPlayingVoice) "播放中 $durText" else durText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = contentColor,
                        )
                    }
                    if (m.voiceTransText.isNotBlank()) {
                        Spacer(Modifier.size(4.dp))
                        Text(
                            text = m.voiceTransText,
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor.copy(alpha = 0.86f),
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .background(Color.Black.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
                return@Column
            }

            Column(
                Modifier
                    .widthIn(max = bubbleMaxW)
                    .clip(bubbleShape)
                    .background(if (m.mine) cs.primaryContainer else cs.surfaceContainer)
                    .combinedClickable(
                        onClick = {
                            if (m.msgType == 47 && (m.msgId > 0L || m.emojiMd5.isNotBlank())) {
                                WxRepo.retryEmojiDownload(m.msgId, m.emojiMd5)
                                Toast.makeText(ctx, "正在加载表情…", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onLongClick = { onLongPressMessage(m) },
                    )
                    .padding(ButtonDefaults.ContentPadding),
            ) {
                m.quotePreview?.let { q ->
                    Text(
                        q,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = (if (m.mine) cs.onPrimaryContainer else cs.onSurface).copy(alpha = 0.72f),
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .background(Color.Black.copy(alpha = 0.22f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    Spacer(Modifier.size(3.dp))
                }
                val displayText = if (m.msgType == 47) "[表情加载中…]" else m.text
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontStyle = if (m.isPlaceholder) FontStyle.Italic else FontStyle.Normal,
                    color = when {
                        m.isPlaceholder -> cs.onSurfaceVariant
                        m.mine -> cs.onPrimaryContainer
                        else -> cs.onSurface
                    },
                )
            }
        }
    }
}

@Composable
private fun SendStatusIndicator(
    state: SendState,
    progress: Float,
    showInlineProgress: Boolean,
) {
    when (state) {
        SendState.SENDING -> {
            if (!showInlineProgress) return
            if (progress >= 0f) {
                CircularProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
        SendState.FAILED -> {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = "发送失败",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
        }
        SendState.SENT -> Unit
    }
}

@Composable
fun RealMessageActionScreen(
    convId: String,
    message: UiMessage?,
    onQuoteReply: () -> Unit,
    onCopied: () -> Unit,
    onAddEmojiFavorite: (UiMessage) -> Unit,
    onSaveToGallery: (UiMessage) -> Unit,
    onRecall: (UiMessage) -> Unit,
    onDone: () -> Unit,
) {
    val ctx = LocalContext.current
    var confirmRecall by remember { mutableStateOf(false) }
    var transcribing by remember { mutableStateOf(false) }
    var transResult by remember(message?.key) { mutableStateOf(message?.voiceTransText.orEmpty()) }
    val alive = remember(convId, message?.key) { AtomicBoolean(true) }

    DisposableEffect(convId, message?.key) {
        alive.set(true)
        onDispose {
            alive.set(false)
            VoiceEngine.stopPlaying()
        }
    }

    WearListScreen { spec ->
        wearHeader("action_header", spec, "消息操作")

        if (message == null) {
            item(key = "msg_missing") { WearBodyNote(spec, "消息不存在") }
            return@WearListScreen
        }

        item(key = "msg_preview") {
            Card(
                onClick = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .wearTransformedHeight(this, spec),
                transformation = wearSurfaceTransformation(spec),
            ) {
                Text(
                    if (message.msgType == 34) {
                        val base = "[语音 ${message.voiceDurationSec.coerceAtLeast(1)}\"]"
                        if (transResult.isNotBlank()) "$base\n$transResult" else base
                    } else {
                        message.text
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildString {
                    append(message.senderName.ifBlank { message.fromUsername })
                    val t = formatMsgTime(message.createTimeSec)
                    if (t.isNotEmpty()) append(" · $t")
                }
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (message.msgType == 34) {
            item(key = "play_voice") {
                WearRowButton(
                    spec = spec,
                    label = "播放语音",
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    onClick = {
                        WxRepo.ensureVoiceDownloaded(convId, message) { path ->
                            if (!alive.get()) return@ensureVoiceDownloaded
                            if (path.isNullOrBlank()) {
                                Toast.makeText(ctx, "语音下载失败", Toast.LENGTH_SHORT).show()
                            } else {
                                VoiceEngine.togglePlay(ctx, message.key, path) { err ->
                                    if (alive.get()) {
                                        Toast.makeText(ctx, err, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                    },
                )
            }
            item(key = "voice_to_text") {
                WearRowButton(
                    spec = spec,
                    label = if (transcribing) "正在转文字…" else "语音转文字",
                    secondary = if (transResult.isNotBlank()) "已转写，点击查看或复制" else "调用微信语音识别",
                    icon = Icons.Rounded.RecordVoiceOver,
                    enabled = !transcribing,
                    onClick = {
                        transcribing = true
                        WxVoiceOps.transcribeVoiceMessage(ctx, convId, message) { ok, res ->
                            if (!alive.get()) return@transcribeVoiceMessage
                            transcribing = false
                            if (ok) {
                                transResult = res
                                Toast.makeText(ctx, "转文字成功", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(ctx, res, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                )
            }
        }

        if (message.msgType == 3 && message.imagePath.isNotBlank()) {
            item(key = "save_img") {
                WearRowButton(
                    spec = spec,
                    label = "保存到相册",
                    icon = Icons.Rounded.Download,
                    onClick = { onSaveToGallery(message) },
                )
            }
        }

        if (message.msgType == 47 && (message.imagePath.isNotBlank() || message.emojiMd5.isNotBlank())) {
            item(key = "fav_emoji") {
                WearRowButton(
                    spec = spec,
                    label = "添加到表情包",
                    icon = Icons.Rounded.BookmarkAdd,
                    onClick = { onAddEmojiFavorite(message) },
                )
            }
        }

        if (!message.isRecalled && message.svrId != 0L) {
            item(key = "quote_reply") {
                WearRowButton(
                    spec = spec,
                    label = "引用回复",
                    icon = Icons.Rounded.FormatQuote,
                    onClick = onQuoteReply,
                )
            }
        }

        item(key = "copy_msg") {
            val copyText = if (message.msgType == 34 && transResult.isNotBlank()) transResult else message.text
            WearRowButton(
                spec = spec,
                label = if (message.msgType == 34 && transResult.isNotBlank()) "复制转写文字" else "复制",
                icon = Icons.Rounded.ContentCopy,
                onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("wxce_msg", copyText))
                    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
                    onCopied()
                },
            )
        }

        if (message.mine && !message.isRecalled && message.svrId != 0L) {
            item(key = "recall_msg") {
                WearRowButton(
                    spec = spec,
                    label = "撤回",
                    icon = Icons.AutoMirrored.Rounded.Undo,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        iconColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    onClick = { confirmRecall = true },
                )
            }
        }
    }

    if (message != null) {
        RotaryDialogGuard(confirmRecall)
        AlertDialog(
            visible = confirmRecall,
            onDismissRequest = { confirmRecall = false },
            title = { Text("撤回这条消息？") },
            confirmButton = {
                AlertDialogDefaults.ConfirmButton(
                    onClick = {
                        confirmRecall = false
                        onRecall(message)
                        onDone()
                    },
                )
            },
            dismissButton = {
                AlertDialogDefaults.DismissButton(onClick = { confirmRecall = false })
            },
        )
    }
}
