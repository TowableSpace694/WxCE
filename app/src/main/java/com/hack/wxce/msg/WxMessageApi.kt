package com.hack.wxce.msg

import android.util.Log
import com.tencent.wechat.alita.interfaces.MessageManager
import com.tencent.wechat.alita.proto.entity.AlitaAppMessageEntity
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import com.tencent.wechat.alita.proto.entity.AlitaMessageEntity

object WxMessageApi {

    private const val TAG = "WxMessageApi"
    private const val DUMP_APPMSG = false

    data class QuoteInfo(
        val text: String,
        val quotedSvrId: Long,
        val quotedType: Int,
        val quotedFrom: String,
        val quotedDisplayName: String,
        val quotedContent: String,
        val chatUsername: String,
        val quotedSummary: String = quotedContent,
    ) {
        override fun toString(): String =
            "「$quotedDisplayName($quotedFrom) 说：${quotedContent.take(40)}」← 引用回复：$text"
    }

    var onMessage: ((AlitaMessageEntity.Message, QuoteInfo?) -> Unit)? = null
    var onMessageDelete: ((AlitaMessageEntity.Message) -> Unit)? = null
    var onMessageNotify: ((AlitaMessageEntity.MessageNotify) -> Unit)? = null
    var onLog: ((String) -> Unit)? = null

    var onSendTextDone: ((taskId: Long, code: Int, errMsg: String?, msgId: Long) -> Unit)? = null
    var onSendAppDone: ((taskId: Long, code: Int, errMsg: String?, msgId: Long) -> Unit)? = null
    var onSendEmojiDone: ((taskId: Long, code: Int, errMsg: String?, msgId: Long) -> Unit)? = null
    var onSendImageDone: ((taskId: Long, code: Int, errMsg: String?, msgId: Long) -> Unit)? = null
    var onSendVoiceDone: ((taskId: Long, code: Int, errMsg: String?, msgId: Long) -> Unit)? = null
    var onMessageProgress: ((type: AlitaDefineEntity.ProgressType, msgId: Long, current: Long, total: Long) -> Unit)? = null
    var onRecallDone: ((code: Int, svrId: Long) -> Unit)? = null
    var onDownloadMessageDone: ((code: Int, path: String?, msgId: Long) -> Unit)? = null

    @Volatile
    var mmRef: MessageManager? = null

    private fun log(s: String) {
        Log.i(TAG, s)
        onLog?.invoke(s)
    }

    fun sendText(mm: MessageManager, toUser: String, text: String, taskId: Long = System.currentTimeMillis()): Long {
        mm.sendTextMessage(taskId, toUser, text)
        log("sendText → $toUser: $text (task=$taskId)")
        return taskId
    }

    fun sendQuote(
        mm: MessageManager,
        toUser: String,
        text: String,
        quoted: AlitaMessageEntity.Message,
        quotedDisplayName: String = quoted.fromUsername,
    ): Long {
        val isGroup = toUser.endsWith("@chatroom")
        val rawBody = quoted.content.orEmpty()
        val cleanContent = if (isGroup) stripGroupSenderPrefix(rawBody) ?: rawBody else rawBody
        val memberSpeaker = quoted.chatroomMemberUsername.orEmpty()
            .takeIf { it.isNotBlank() && (!isGroup || (it != toUser && !it.endsWith("@chatroom"))) }
            .orEmpty()
        val directSpeaker = quoted.fromUsername.orEmpty()
            .takeIf { it.isNotBlank() && (!isGroup || (it != toUser && !it.endsWith("@chatroom"))) }
            .orEmpty()
        val prefixSpeaker = if (isGroup) extractGroupSenderPrefix(rawBody) else ""
        val speaker = memberSpeaker.ifBlank { directSpeaker }.ifBlank { prefixSpeaker }
        return sendQuoteStructured(
            mm = mm,
            toUser = toUser,
            replyText = text,
            quotedServerId = quoted.msgSvrid,
            quotedMsgType = quoted.msgType,
            quotedFromUsername = if (isGroup) toUser else speaker,
            quotedChatUsername = if (isGroup) speaker else toUser,
            quotedDisplayName = quotedDisplayName,
            quotedContent = cleanContent,
            quotedByteContent = quoted.byteContent,
            quotedMsgSource = quoted.source.orEmpty(),
        )
    }

    fun sendQuoteStructured(
        mm: MessageManager,
        toUser: String,
        replyText: String,
        quotedServerId: Long,
        quotedMsgType: Int,
        quotedFromUsername: String,
        quotedChatUsername: String,
        quotedDisplayName: String,
        quotedContent: String,
        quotedByteContent: com.google.protobuf.p? = null,
        quotedMsgSource: String = "",
        taskId: Long = System.currentTimeMillis(),
    ): Long {
        val builder = AlitaAppMessageEntity.QuoteMessage.newBuilder()
            .setTitle(replyText)
            .setMessageType(quotedMsgType)
            .setServerId(quotedServerId)
            .setFromUsername(quotedFromUsername)
            .setChatUsername(quotedChatUsername)
            .setDisplayName(quotedDisplayName)
            .setContent(quotedContent)
        if (quotedByteContent != null && quotedByteContent.size() > 0) {
            builder.setByteContent(quotedByteContent)
        }
        if (quotedMsgSource.isNotBlank()) {
            builder.setMessageSource(quotedMsgSource)
        }
        val payload = builder.build().toByteArray()

        mm.sendAppMessage(
            taskId, toUser,
            AlitaDefineEntity.AppMessageType.kAppMessageTypeMsgQuote,
            payload,
        )
        log(
            "sendQuote → $toUser: 「$replyText」引用 svrId=$quotedServerId type=$quotedMsgType " +
                "from=$quotedFromUsername chat=$quotedChatUsername name=$quotedDisplayName (task=$taskId)",
        )
        return taskId
    }

    fun sendEmoji(mm: MessageManager, toUser: String, emojiMd5: String, taskId: Long = System.currentTimeMillis()): Long {
        mm.sendEmojiMessage(taskId, toUser, emojiMd5)
        log("sendEmoji → $toUser: md5=$emojiMd5 (task=$taskId)")
        return taskId
    }

    fun sendVoice(
        mm: MessageManager,
        toUser: String,
        filePath: String,
        durationMs: Int,
        taskId: Long = System.currentTimeMillis(),
    ): Long {
        mm.sendVoiceMessage(
            taskId,
            toUser,
            filePath,
            AlitaDefineEntity.VoiceMessageMediaFormat.kVoiceMessageMediaFormatAmr,
            durationMs.coerceIn(500, 60_000),
        )
        log("sendVoice → $toUser: path=$filePath durationMs=$durationMs (task=$taskId)")
        return taskId
    }

    fun recall(mm: MessageManager, msgSvrId: Long): Long {
        val taskId = System.currentTimeMillis()
        mm.recallMessage(taskId, msgSvrId)
        log("recall → svrId=$msgSvrId (task=$taskId)")
        return taskId
    }

    fun parseQuote(msg: AlitaMessageEntity.Message): QuoteInfo? {
        val q = msg.parseQuotedMessage() ?: return null
        return QuoteInfo(
            text = q.replyText,
            quotedSvrId = q.quotedServerId,
            quotedType = q.quotedMsgType,
            quotedFrom = q.quotedFromUsername,
            quotedDisplayName = q.quotedFrom,
            quotedContent = q.quotedText,
            chatUsername = msg.conversationName.orEmpty(),
            quotedSummary = q.quotedText,
        )
    }

    private fun probePlaceholder(msg: AlitaMessageEntity.Message) {
        val bytes = msg.byteContent.toBytes()
        log("PLACEHOLDER type=${msg.msgType} svrId=${msg.msgSvrid} " +
            "byteContent=${bytes.size}B hex=${bytes.take(24).joinToString(" ") { "%02x".format(it) }}")

        val mm = mmRef ?: return
        runCatching { mm.getMessage(msg.msgSvrid) }.onSuccess { full ->
            if (full == null) {
                log("  getMessage -> null")
                return@onSuccess
            }
            val fullBytes = full.byteContent.toBytes()
            log("  getMessage type=${full.msgType} content=${full.content?.take(120)} " +
                "byteContent=${fullBytes.size}B")
            val q = parseQuote(full)
            log("  recheck QUOTE = ${q ?: "无引用结构"}")
        }.onFailure { log("  getMessage failed: ${it.message}") }
    }

    fun callback(): MessageManager.Callback = object : MessageManager.Callback {

        override fun onMessageUpdateEvent(
            op: AlitaDefineEntity.CommonOperation?,
            taskId: Long,
            msg: AlitaMessageEntity.Message?,
        ) {
            if (msg == null) return
            if (op == AlitaDefineEntity.CommonOperation.kCommonOperationDelete) {
                log("msg DELETE type=${msg.msgType} from=${msg.fromUsername} svrId=${msg.msgSvrid} id=${msg.id} msgId=${msg.msgid}")
                onMessageDelete?.invoke(msg)
                return
            }
            val quote = parseQuote(msg)
            log("msg op=$op type=${msg.msgType} from=${msg.fromUsername} " +
                "svrId=${msg.msgSvrid} content=${msg.content?.take(40)}" +
                (quote?.let { " | QUOTE: $it" } ?: ""))
            onMessage?.invoke(msg, quote)
        }

        override fun onSendTextMessageComplete(t: Long, code: Int, msg: String?, msgId: Long) {
            log("onSendTextMessageComplete task=$t code=$code msgId=$msgId msg=$msg")
            onSendTextDone?.invoke(t, code, msg, msgId)
        }

        override fun onSendAppMessageComplete(t: Long, code: Int, msg: String?, msgId: Long) {
            log("onSendAppMessageComplete task=$t code=$code msgId=$msgId msg=$msg")
            onSendAppDone?.invoke(t, code, msg, msgId)
        }

        override fun onRecallMessageComplete(t: Long, code: Int, msg: String?, svrId: Long) {
            log("onRecallMessageComplete code=$code svrId=$svrId msg=$msg")
            onRecallDone?.invoke(code, svrId)
        }

        override fun onResendMessageComplete(t: Long, code: Int, msg: String?, svrId: Long) =
            log("onResendMessageComplete code=$code svrId=$svrId")

        override fun onForwardMessageComplete(t: Long, code: Int, msg: String?) = Unit
        override fun onTransMessageComplete(t: Long, code: Int, msg: String?, svrId: Long) = Unit
        override fun onReloadMessageComplete(t: Long, code: Int, msg: String?, svrId: Long) = Unit
        override fun onDownloadMessageContentComplete(t: Long, code: Int, path: String?, msgId: Long) {
            log("onDownloadMessageContentComplete code=$code msgId=$msgId path=$path")
            onDownloadMessageDone?.invoke(code, path, msgId)
        }
        override fun onDownloadSubMessageContentComplete(t: Long, code: Int, msg: String?, a: Long, b: String?) = Unit
        override fun onDownloadSubMessageContentProgress(
            t: Long, p: AlitaDefineEntity.ProgressType?, a: Long, b: String?, c: Long, d: Long,
        ) = Unit
        override fun onMessageNotifyEvent(n: AlitaMessageEntity.MessageNotify?) {
            if (n != null) onMessageNotify?.invoke(n)
        }
        override fun onMessageProgressEvent(
            p: AlitaDefineEntity.ProgressType?,
            msgId: Long,
            current: Long,
            total: Long,
        ) {
            if (p != null) {
                onMessageProgress?.invoke(p, msgId, current, total)
            }
        }
        override fun onSendEmojiMessageComplete(t: Long, code: Int, msg: String?, msgId: Long) {
            log("onSendEmojiMessageComplete task=$t code=$code msgId=$msgId msg=$msg")
            onSendEmojiDone?.invoke(t, code, msg, msgId)
        }
        override fun onSendImageMessageComplete(t: Long, code: Int, msg: String?, msgId: Long) {
            log("onSendImageMessageComplete task=$t code=$code msgId=$msgId msg=$msg")
            onSendImageDone?.invoke(t, code, msg, msgId)
        }
        override fun onSendTextMessageExtenComplete(t: Long, code: Int, msg: String?, svrId: Long) = Unit
        override fun onSendVideoMessageComplete(t: Long, code: Int, msg: String?, svrId: Long) = Unit
        override fun onSendVoiceMessageComplete(t: Long, code: Int, msg: String?, msgId: Long) {
            log("onSendVoiceMessageComplete task=$t code=$code msgId=$msgId msg=$msg")
            onSendVoiceDone?.invoke(t, code, msg, msgId)
        }
    }
}
