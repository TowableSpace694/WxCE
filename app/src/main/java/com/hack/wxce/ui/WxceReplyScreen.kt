package com.hack.wxce.ui

import android.Manifest
import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.hack.wxce.audio.VoiceEngine
import com.hack.wxce.data.UiMessage
import com.hack.wxce.data.WxRepo
import com.hack.wxce.data.WxVoiceOps
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private const val ACTION_REMOTE_INPUT = "android.support.wearable.input.action.REMOTE_INPUT"
private const val EXTRA_REMOTE_INPUTS = "android.support.wearable.input.extra.REMOTE_INPUTS"
private const val KEY_REPLY_TEXT = "wxce_reply_text"
private const val MAX_RECORD_MS = 60_000L

private enum class ReplyMode { MENU, RECORDING, CONFIRM }

private enum class RecordPurpose { SEND_VOICE, VOICE_TO_TEXT }

@Composable
fun RealReplyScreen(
    convName: String,
    quoteMessage: UiMessage?,
    onOpenCloudEmoji: () -> Unit,
    onSendText: (String) -> Unit,
    onSendVoice: (filePath: String, durationMs: Int) -> Unit,
    onSendImageUri: (Uri) -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val customEmojis by WxRepo.customEmojis.collectAsState()
    val isQuote = quoteMessage != null
    val alive = remember { AtomicBoolean(true) }

    var mode by remember { mutableStateOf(ReplyMode.MENU) }
    var purpose by remember { mutableStateOf(RecordPurpose.SEND_VOICE) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var draft by remember { mutableStateOf("") }
    var confirmTitle by remember { mutableStateOf("语音转文字") }
    var transcribing by remember { mutableStateOf(false) }
    var pendingPermPurpose by remember { mutableStateOf<RecordPurpose?>(null) }

    fun backToIdle() {
        mode = if (draft.isNotBlank()) ReplyMode.CONFIRM else ReplyMode.MENU
    }

    fun transcribe(rec: VoiceEngine.RecordedVoice) {
        confirmTitle = "语音转文字"
        mode = ReplyMode.CONFIRM
        transcribing = true
        WxVoiceOps.transcribeAudioFile(ctx, rec.filePath) { ok, res ->
            runCatching { File(rec.filePath).delete() }
            if (!alive.get()) return@transcribeAudioFile
            transcribing = false
            if (ok) {
                draft = if (draft.isBlank()) res else "$draft$res"
            } else {
                Toast.makeText(ctx, res, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun finishRecording(asText: Boolean) {
        val rec = VoiceEngine.stopRecording()
        if (rec == null) {
            Toast.makeText(ctx, "说话时间太短", Toast.LENGTH_SHORT).show()
            backToIdle()
            return
        }
        if (asText || isQuote) {
            transcribe(rec)
        } else {
            mode = ReplyMode.MENU
            onSendVoice(rec.filePath, rec.durationMs)
        }
    }

    fun cancelRecording() {
        VoiceEngine.cancelRecording()
        backToIdle()
    }

    fun startRecordInternal(p: RecordPurpose) {
        purpose = p
        elapsedMs = 0L
        if (VoiceEngine.startRecording(ctx)) {
            mode = ReplyMode.RECORDING
        } else {
            Toast.makeText(ctx, "麦克风启动失败，请检查录音权限", Toast.LENGTH_SHORT).show()
        }
    }

    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val next = pendingPermPurpose
        pendingPermPurpose = null
        if (granted && next != null) {
            startRecordInternal(next)
        } else if (!granted) {
            Toast.makeText(ctx, "需要麦克风权限才能录音", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestRecord(p: RecordPurpose) {
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startRecordInternal(p)
        } else {
            pendingPermPurpose = p
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val remoteInputLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val text = RemoteInput.getResultsFromIntent(res.data)
                ?.getCharSequence(KEY_REPLY_TEXT)?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                if (mode == ReplyMode.MENU) confirmTitle = "文字消息"
                draft = if (draft.isBlank()) text else "$draft$text"
                mode = ReplyMode.CONFIRM
            }
        }
    }

    fun launchKeyboard() {
        val ri = RemoteInput.Builder(KEY_REPLY_TEXT).setLabel("输入回复").build()
        val intent = Intent(ACTION_REMOTE_INPUT).putExtra(EXTRA_REMOTE_INPUTS, arrayOf(ri))
        runCatching { remoteInputLauncher.launch(intent) }.onFailure {
            confirmTitle = "文字消息"
            mode = ReplyMode.CONFIRM
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onSendImageUri(uri)
    }

    LaunchedEffect(mode) {
        if (mode != ReplyMode.RECORDING) return@LaunchedEffect
        val startMs = System.currentTimeMillis()
        while (VoiceEngine.isRecording.value) {
            elapsedMs = System.currentTimeMillis() - startMs
            if (elapsedMs >= MAX_RECORD_MS) {
                finishRecording(asText = purpose == RecordPurpose.VOICE_TO_TEXT)
                break
            }
            delay(100L)
        }
    }

    DisposableEffect(lifecycleOwner) {
        alive.set(true)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && VoiceEngine.isRecording.value) {
                cancelRecording()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            alive.set(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (VoiceEngine.isRecording.value) VoiceEngine.cancelRecording()
        }
    }

    BackHandler(enabled = mode != ReplyMode.MENU) {
        if (mode == ReplyMode.RECORDING) cancelRecording() else mode = ReplyMode.MENU
    }

    when (mode) {
        ReplyMode.MENU -> ReplyMenu(
            title = if (isQuote) "引用回复" else "回复 · ${convName.take(8)}",
            quoteMessage = quoteMessage,
            emojiCount = customEmojis.size,
            onVoice = { requestRecord(RecordPurpose.SEND_VOICE) },
            onVoiceToText = { requestRecord(RecordPurpose.VOICE_TO_TEXT) },
            onKeyboard = ::launchKeyboard,
            onOpenEmoji = onOpenCloudEmoji,
            onPickImage = {
                runCatching { imagePicker.launch("image/*") }.onFailure {
                    Toast.makeText(ctx, "当前设备不支持选择相册图片", Toast.LENGTH_SHORT).show()
                }
            },
        )

        ReplyMode.RECORDING -> ReplyRecording(
            elapsedMs = elapsedMs,
            sendAsVoice = purpose == RecordPurpose.SEND_VOICE && !isQuote,
            onCancel = ::cancelRecording,
            onToText = { finishRecording(asText = true) },
            onSendVoice = { finishRecording(asText = false) },
        )

        ReplyMode.CONFIRM -> ReplyConfirm(
            title = confirmTitle,
            draft = draft,
            transcribing = transcribing,
            onDraftChange = { draft = it },
            onSend = {
                val t = draft.trim()
                if (t.isNotEmpty()) {
                    draft = ""
                    onSendText(t)
                }
            },
            onRetake = { requestRecord(RecordPurpose.VOICE_TO_TEXT) },
            onKeyboard = ::launchKeyboard,
        )
    }
}

@Composable
private fun ReplyMenu(
    title: String,
    quoteMessage: UiMessage?,
    emojiCount: Int,
    onVoice: () -> Unit,
    onVoiceToText: () -> Unit,
    onKeyboard: () -> Unit,
    onOpenEmoji: () -> Unit,
    onPickImage: () -> Unit,
) {
    val isQuote = quoteMessage != null
    WearListScreen(
        edgeButton = { mod ->
            EdgeButton(
                onClick = if (isQuote) onVoiceToText else onVoice,
                modifier = mod,
                buttonSize = EdgeButtonSize.Small,
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = if (isQuote) "语音转文字" else "语音消息")
            }
        },
    ) { spec ->
        wearHeader("reply_header", spec, title)

        quoteMessage?.let { q ->
            item(key = "quote_card") {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .wearTransformedHeight(this, spec),
                    transformation = wearSurfaceTransformation(spec),
                ) {
                    Text(
                        text = q.senderName.ifBlank { q.fromUsername },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = q.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (!isQuote) {
            item(key = "voice_msg") {
                WearRowButton(
                    spec = spec,
                    label = "语音消息",
                    icon = Icons.Rounded.Mic,
                    secondary = "点按开始录音",
                    colors = ButtonDefaults.buttonColors(),
                    onClick = onVoice,
                )
            }
        }

        item(key = "voice_to_text") {
            WearRowButton(
                spec = spec,
                label = "语音转文字",
                icon = Icons.Rounded.TextFields,
                secondary = "说完自动填入",
                colors = if (isQuote) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                onClick = onVoiceToText,
            )
        }

        item(key = "keyboard") {
            WearRowButton(
                spec = spec,
                label = "键盘输入",
                icon = Icons.Rounded.Keyboard,
                secondary = "拼音 / 手写",
                onClick = onKeyboard,
            )
        }

        if (!isQuote) {
            wearSubHeader("more_sub", spec, "更多")
            item(key = "my_emoji") {
                WearRowButton(
                    spec = spec,
                    label = "我的表情包",
                    icon = Icons.Rounded.EmojiEmotions,
                    secondary = if (emojiCount > 0) "$emojiCount 个" else null,
                    onClick = onOpenEmoji,
                )
            }
            item(key = "album") {
                WearRowButton(
                    spec = spec,
                    label = "相册图片",
                    icon = Icons.Rounded.Image,
                    secondary = "选一张发送",
                    onClick = onPickImage,
                )
            }
        }
    }
}

@Composable
private fun ReplyRecording(
    elapsedMs: Long,
    sendAsVoice: Boolean,
    onCancel: () -> Unit,
    onToText: () -> Unit,
    onSendVoice: () -> Unit,
) {
    val sec = (elapsedMs / 1000L).toInt()
    Box(Modifier.fillMaxSize()) {
        CircularProgressIndicator(
            progress = { (elapsedMs.toFloat() / MAX_RECORD_MS).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 56.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = if (sendAsVoice) "正在录音" else "正在听写",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = "%d:%02d".format(sec / 60, sec % 60),
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(onClick = onCancel) {
                    Icon(Icons.Rounded.Close, contentDescription = "取消")
                }
                if (sendAsVoice) {
                    FilledTonalIconButton(onClick = onToText) {
                        Icon(Icons.Rounded.TextFields, contentDescription = "转文字")
                    }
                }
            }
        }

        EdgeButton(
            onClick = if (sendAsVoice) onSendVoice else onToText,
            modifier = Modifier.align(Alignment.BottomCenter),
            buttonSize = EdgeButtonSize.Medium,
        ) {
            Icon(
                imageVector = if (sendAsVoice) Icons.AutoMirrored.Rounded.Send else Icons.Rounded.Check,
                contentDescription = null,
            )
            Spacer(Modifier.width(6.dp))
            Text(if (sendAsVoice) "发送" else "完成")
        }
    }
}

@Composable
private fun ReplyConfirm(
    title: String,
    draft: String,
    transcribing: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onRetake: () -> Unit,
    onKeyboard: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    WearListScreen { spec ->
        wearHeader("confirm_header", spec, title)

        item(key = "draft_card") {
            Card(
                onClick = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .wearTransformedHeight(this, spec),
                transformation = wearSurfaceTransformation(spec),
            ) {
                if (transcribing) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("正在识别…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(
                        text = "点按可编辑",
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                    )
                    Spacer(Modifier.size(4.dp))
                    Box(Modifier.fillMaxWidth()) {
                        if (draft.isEmpty()) {
                            Text(
                                text = "没有内容，可重新说或用键盘输入",
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = onDraftChange,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item(key = "send") {
            WearRowButton(
                spec = spec,
                label = "发送",
                icon = Icons.AutoMirrored.Rounded.Send,
                colors = ButtonDefaults.buttonColors(),
                enabled = draft.isNotBlank() && !transcribing,
                onClick = onSend,
            )
        }

        item(key = "retake") {
            WearRowButton(spec = spec, label = "重新说", icon = Icons.Rounded.Mic, onClick = onRetake)
        }

        item(key = "keyboard_edit") {
            WearRowButton(spec = spec, label = "键盘修改", icon = Icons.Rounded.Keyboard, onClick = onKeyboard)
        }
    }
}
