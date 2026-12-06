package com.hack.wxce.data

import androidx.compose.runtime.Immutable
import com.hack.wxce.msg.WxMessageApi
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val FMT_HH_MM = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
private val FMT_MM_DD = ThreadLocal.withInitial { SimpleDateFormat("MM-dd", Locale.getDefault()) }
private val FMT_MM_DD_HH_MM = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
private val FMT_YYYY_MM_DD_HH_MM = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

private const val MIN_VALID_EPOCH_MS = 946_684_800_000L

private fun toValidEpochMillis(sec: Long): Long? {
    if (sec <= 0L) return null
    val millis = if (sec > 1_000_000_000_000L) sec else sec * 1000L
    return if (millis >= MIN_VALID_EPOCH_MS) millis else null
}

@Immutable
data class UiConversation(
    val id: String,
    val name: String,
    val lastText: String,
    val lastTimeSec: Long,
    val unread: Int,
    val avatarUrl: String = "",
    val isTop: Boolean = false,
    val isMute: Boolean = false,
)

enum class SendState {
    SENT,
    SENDING,
    FAILED,
}

@Immutable
data class UiMessage(
    val key: String,
    val msgId: Long = 0L,
    val svrId: Long,
    val localId: Long,
    val conversationId: String,
    val fromUsername: String,
    val senderName: String,
    val mine: Boolean,
    val text: String,
    val quotePreview: String? = null,
    val isPlaceholder: Boolean = false,
    val isRecalled: Boolean = false,
    val msgType: Int = 1,
    val createTimeSec: Long = 0L,
    val imagePath: String = "",
    val emojiMd5: String = "",
    val avatarUrl: String = "",
    val voicePath: String = "",
    val voiceDurationSec: Int = 0,
    val voiceTransText: String = "",
    val sendState: SendState = SendState.SENT,
    val uploadProgress: Float = -1f,
)

@Immutable
data class CustomEmojiItem(
    val md5: String,
    val thumbPath: String = "",
    val path: String = "",
)

enum class NetworkStatus(val label: String) {
    CONNECTED("长连接已连接"),
    CONNECTING("长连接连接中…"),
    DISCONNECTED("长连接未连接"),
}

@Immutable
data class UiSettings(
    val notifyEnabled: Boolean = true,
    val notifySound: Boolean = true,
    val vibrateOnNewMsg: Boolean = true,
    val doNotDisturb: Boolean = false,
    val keepAliveEnabled: Boolean = true,
    val squareScreenMode: Boolean = false,
)

@Immutable
data class UiContact(
    val username: String,
    val displayName: String,
    val avatarUrl: String = "",
    val isGroup: Boolean = username.endsWith("@chatroom"),
)

@Immutable
data class UiFriendRequest(
    val username: String,
    val nickname: String,
    val content: String = "",
    val avatarUrl: String = "",
    val state: Int = 0,
)

@Immutable
data class UiSearchContact(
    val username: String,
    val nickname: String,
    val alias: String = "",
    val signature: String = "",
    val region: String = "",
    val avatarUrl: String = "",
)

@Immutable
data class UiFriendSearchState(
    val loading: Boolean = false,
    val adding: Boolean = false,
    val results: List<UiSearchContact> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
)

@Immutable
data class UiMyQrState(
    val loading: Boolean = false,
    val path: String = "",
    val error: String? = null,
)

@Immutable
data class UiStorageStats(
    val kernelBytes: Long = 0L,
    val avatarBytes: Long = 0L,
    val emojiBytes: Long = 0L,
    val logBytes: Long = 0L,
) {
    val totalBytes: Long get() = kernelBytes + avatarBytes + emojiBytes + logBytes
}

@Immutable
data class UiChatMember(
    val username: String,
    val displayName: String,
    val avatarUrl: String = "",
    val isOwner: Boolean = false,
)

@Immutable
data class UiChatDetail(
    val id: String,
    val isGroup: Boolean = id.endsWith("@chatroom"),
    val displayName: String = "",
    val nickname: String = "",
    val remark: String = "",
    val alias: String = "",
    val signature: String = "",
    val region: String = "",
    val avatarUrl: String = "",
    val isTop: Boolean = false,
    val isMute: Boolean = false,
    val announcement: String = "",
    val ownerUsername: String = "",
    val memberCount: Int = 0,
    val members: List<UiChatMember> = emptyList(),
    val loading: Boolean = false,
)

fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.getDefault(), "%.1f MB", mb)
    return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
}

internal fun isPlaceholderContent(content: String?, msgType: Int = 0): Boolean {
    if (content.isNullOrBlank()) return false
    val trimmed = content.trim()
    val isSystemNotice = trimmed == "无法显示此消息" ||
        trimmed.startsWith("无法显示此消息，") ||
        trimmed.startsWith("无法显示此消息,") ||
        trimmed.contains("微信版本暂时不支持") ||
        trimmed.contains("当前版本暂不支持") ||
        trimmed.contains("当前微信版本不支持") ||
        trimmed.contains("暂不支持查看此类型") ||
        trimmed.contains("暂不支持此消息") ||
        trimmed.contains("暂不支持该消息") ||
        (trimmed.contains("无法显示此消息") && trimmed.contains("暂不支持"))
    if (isSystemNotice) return true
    if (msgType != 1) {
        return trimmed.contains("无法显示此消息") || trimmed.contains("暂不支持")
    }
    return false
}

internal fun extractGroupSenderAndBody(
    conversationId: String,
    rawContent: String?,
    fallbackSender: String,
): Pair<String, String> {
    val content = rawContent.orEmpty()
    if (!conversationId.endsWith("@chatroom")) {
        return fallbackSender to content
    }
    val crlf = content.indexOf(":\r\n")
    if (crlf > 0 && crlf < 80) {
        val sender = content.substring(0, crlf).trim()
        val body = content.substring(crlf + 3)
        if (sender.isNotEmpty() && !sender.contains(' ') && !sender.contains('<')) {
            return sender to body
        }
    }
    val lf = content.indexOf(":\n")
    if (lf > 0 && lf < 80) {
        val sender = content.substring(0, lf).trim()
        val body = content.substring(lf + 2)
        if (sender.isNotEmpty() && !sender.contains(' ') && !sender.contains('<')) {
            return sender to body
        }
    }
    return fallbackSender to content
}

internal fun summarizeBody(
    msgType: Int,
    body: String,
    quote: WxMessageApi.QuoteInfo? = null,
): String {
    if (quote != null && quote.text.isNotBlank()) return quote.text
    com.hack.wxce.msg.quotePreviewText(body)?.let { return it }
    if (isPlaceholderContent(body, msgType)) return "[无法显示此消息]"
    return when (msgType) {
        0 -> body.trim().takeIf { it.isNotBlank() && !it.startsWith("<") }.orEmpty()
        1 -> body.ifBlank { "" }
        3 -> "[图片]"
        34 -> "[语音]"
        42 -> "[名片]"
        43, 62 -> "[视频]"
        47 -> "[表情]"
        48 -> "[位置]"
        49 -> "[链接/应用消息]"
        10000, 10002 -> body.replace(Regex("<[^>]+>"), "").trim().ifBlank { "[系统消息]" }
        else -> body.trim().takeIf { it.isNotBlank() && !it.startsWith("<") } ?: "[消息]"
    }
}

fun formatConvTime(sec: Long): String {
    val millis = toValidEpochMillis(sec) ?: return ""
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply { timeInMillis = millis }
    return when {
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR) ->
            FMT_HH_MM.get()!!.format(Date(millis))
        now.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - target.get(Calendar.DAY_OF_YEAR) == 1 -> "昨天"
        else -> FMT_MM_DD.get()!!.format(Date(millis))
    }
}

fun formatMsgTime(sec: Long): String {
    val millis = toValidEpochMillis(sec) ?: return ""
    return FMT_HH_MM.get()!!.format(Date(millis))
}

fun formatChatTimeDivider(sec: Long, nowMillis: Long = System.currentTimeMillis()): String {
    val millis = toValidEpochMillis(sec) ?: return ""
    val now = Calendar.getInstance().apply { timeInMillis = nowMillis }
    val target = Calendar.getInstance().apply { timeInMillis = millis }
    val hhmm = FMT_HH_MM.get()!!.format(Date(millis))
    val sameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
    val dayDiff = now.get(Calendar.DAY_OF_YEAR) - target.get(Calendar.DAY_OF_YEAR)
    return when {
        sameYear && dayDiff == 0 -> hhmm
        sameYear && dayDiff == 1 -> "昨天 $hhmm"
        sameYear -> FMT_MM_DD_HH_MM.get()!!.format(Date(millis))
        else -> FMT_YYYY_MM_DD_HH_MM.get()!!.format(Date(millis))
    }
}

fun shouldShowChatTimeDivider(prevSec: Long?, curSec: Long): Boolean {
    val curMs = toValidEpochMillis(curSec) ?: return false
    if (prevSec == null) return true
    val prevMs = toValidEpochMillis(prevSec) ?: return true
    return kotlin.math.abs(curMs - prevMs) >= 5 * 60 * 1000L
}
