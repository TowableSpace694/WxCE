package com.hack.wxce.msg

import com.tencent.wechat.alita.proto.entity.AlitaAppMessageEntity
import com.tencent.wechat.alita.proto.entity.AlitaMessageEntity

internal const val APP_MSG_TYPE_QUOTE = 57
private const val MSG_TYPE_APP = 49
internal const val QUOTE_PREVIEW_MAX = 120

data class QuotedMessage(
    val replyText: String,
    val quotedText: String,
    val quotedFrom: String,
    val quotedFromUsername: String,
    val quotedMsgType: Int,
    val quotedServerId: Long,
)

internal data class QuoteXml(
    val title: String,
    val referType: Int,
    val referServerId: Long,
    val referFromUsername: String,
    val referDisplayName: String,
    val referContent: String,
)

internal fun com.google.protobuf.p.toBytes(): ByteArray {
    val n = size()
    if (n <= 0) return ByteArray(0)
    return ByteArray(n).also { k(it, 0) }
}

internal fun isAppMessageType(msgType: Int): Boolean =
    msgType == MSG_TYPE_APP || (msgType > 0xFFFF && (msgType and 0xFFFF) == MSG_TYPE_APP)

internal fun extractGroupSenderPrefix(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    val crlf = raw.indexOf(":\r\n")
    if (crlf in 1..79) {
        val sender = raw.substring(0, crlf).trim()
        if (sender.isNotEmpty() && !sender.contains(' ') && !sender.contains('<')) return sender
    }
    val lf = raw.indexOf(":\n")
    if (lf in 1..79) {
        val sender = raw.substring(0, lf).trim()
        if (sender.isNotEmpty() && !sender.contains(' ') && !sender.contains('<')) return sender
    }
    return ""
}

internal fun stripGroupSenderPrefix(raw: String?): String? {
    if (raw.isNullOrEmpty()) return null
    val crlf = raw.indexOf(":\r\n")
    if (crlf > 0) {
        val body = raw.substring(crlf + 3).trim()
        if (body.isNotEmpty()) return body
    }
    val lf = raw.indexOf(":\n")
    if (lf > 0) {
        val body = raw.substring(lf + 2).trim()
        if (body.isNotEmpty()) return body
    }
    return raw
}

fun AlitaMessageEntity.Message.parseQuotedMessage(
    senderResolver: (String) -> String = { it },
): QuotedMessage? {
    val rawContent = content.orEmpty()
    val body = stripGroupSenderPrefix(rawContent) ?: rawContent
    val xml = parseQuoteXml(body) ?: parseQuoteXml(rawContent)

    if (isAppMessageType(msgType)) {
        val app = runCatching {
            AlitaAppMessageEntity.AppMessageContent.parseFrom(byteContent.toBytes())
        }.getOrNull()
        if (app != null && (app.hasQuoteMessage() || app.appMsgType == APP_MSG_TYPE_QUOTE)) {
            val q = app.quoteMessage
            val reply = q.title.ifEmpty {
                when {
                    app.hasCommInfo() && app.commInfo.title.isNotEmpty() -> app.commInfo.title
                    app.hasTextMessage() && app.textMessage.title.isNotEmpty() -> app.textMessage.title
                    else -> xml?.title.orEmpty()
                }
            }
            val referType = if (q.messageType != 0) q.messageType else xml?.referType ?: 0
            val referContent = q.content.ifEmpty { xml?.referContent.orEmpty() }
            val qFrom = q.fromUsername.trim()
            val qChat = q.chatUsername.trim()
            val protoSpeaker = when {
                qFrom.endsWith("@chatroom") && qChat.isNotEmpty() -> qChat
                qFrom.isNotEmpty() -> qFrom
                else -> qChat
            }
            val xmlFrom = xml?.referFromUsername.orEmpty()
            val referFrom = when {
                protoSpeaker.isNotEmpty() && !protoSpeaker.endsWith("@chatroom") -> protoSpeaker
                xmlFrom.isNotEmpty() && !xmlFrom.endsWith("@chatroom") -> xmlFrom
                protoSpeaker.isNotEmpty() -> protoSpeaker
                else -> xmlFrom
            }
            return QuotedMessage(
                replyText = reply.ifEmpty { "[引用]" },
                quotedText = quotedSummary(referType, referContent),
                quotedFrom = quotedSenderName(
                    q.displayName.ifEmpty { xml?.referDisplayName.orEmpty() },
                    referFrom,
                    senderResolver,
                ),
                quotedFromUsername = referFrom,
                quotedMsgType = referType,
                quotedServerId = if (q.serverId != 0L) q.serverId else xml?.referServerId ?: 0L,
            )
        }
    }

    val x = xml ?: return null
    return QuotedMessage(
        replyText = x.title.ifEmpty { "[引用]" },
        quotedText = quotedSummary(x.referType, x.referContent),
        quotedFrom = quotedSenderName(x.referDisplayName, x.referFromUsername, senderResolver),
        quotedFromUsername = x.referFromUsername,
        quotedMsgType = x.referType,
        quotedServerId = x.referServerId,
    )
}

private fun quotedSenderName(
    displayName: String,
    username: String,
    senderResolver: (String) -> String,
): String = displayName.trim().ifEmpty {
    if (username.isEmpty()) "" else
        runCatching { senderResolver(username) }.getOrNull().orEmpty().ifEmpty { username }
}

internal fun quotedSummary(referType: Int, referContent: String): String {
    val summary = when (referType) {
        1, 0 -> plainQuotedText(referContent)
        3 -> "[图片]"
        34 -> "[语音]"
        43, 62 -> "[视频]"
        47 -> "[表情]"
        48 -> "[位置]"
        42 -> "[名片]"
        MSG_TYPE_APP -> appTitleOf(referContent) ?: "[链接]"
        10000, 10002 -> plainQuotedText(referContent)
        else -> if (isAppMessageType(referType)) {
            appTitleOf(referContent) ?: "[链接]"
        } else {
            msgTypePlaceholder(referType) ?: "[消息]"
        }
    }
    return summary.take(QUOTE_PREVIEW_MAX)
}

private val GROUP_SENDER_PREFIX = Regex("^[A-Za-z0-9_\\-.@]+:\\r?\\n")

private fun plainQuotedText(raw: String): String {
    val decoded = decodeXmlText(raw).replace(GROUP_SENDER_PREFIX, "")
    if (decoded.trimStart().startsWith("<")) return appTitleOf(decoded) ?: "[消息]"
    return decoded.replace(Regex("\\s+"), " ").trim().ifEmpty { "[消息]" }
}

private fun appTitleOf(raw: String): String? {
    val xml = decodeXmlText(raw).replace(GROUP_SENDER_PREFIX, "")
    val start = xml.indexOf("<appmsg").takeIf { it >= 0 } ?: return null
    val appmsg = xml.substring(start)
    val head = appmsg.substringBefore("<refermsg")
    return xmlTag(head, "title")?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun parseQuoteXml(raw: String?): QuoteXml? {
    if (raw.isNullOrEmpty()) return null
    val appStart = raw.indexOf("<appmsg")
    if (appStart < 0) return null
    val referStart = raw.indexOf("<refermsg", appStart)
    if (referStart < 0) return null
    val referEnd = raw.indexOf("</refermsg>", referStart).takeIf { it >= 0 } ?: raw.length
    val head = raw.substring(appStart, referStart)
    val refer = raw.substring(referStart, referEnd)
    val type = xmlTag(head, "type")?.trim()?.toIntOrNull()
    if (type != null && type != APP_MSG_TYPE_QUOTE) return null
    val rawFromUsr = xmlTag(refer, "fromusr")?.trim().orEmpty()
    val rawChatUsr = xmlTag(refer, "chatusr")?.trim().orEmpty()
    val resolvedFrom = when {
        rawFromUsr.endsWith("@chatroom") && rawChatUsr.isNotEmpty() -> rawChatUsr
        rawFromUsr.isNotEmpty() -> rawFromUsr
        else -> rawChatUsr
    }
    return QuoteXml(
        title = xmlTag(head, "title").orEmpty().trim(),
        referType = xmlTag(refer, "type")?.trim()?.toIntOrNull() ?: 0,
        referServerId = xmlTag(refer, "svrid")?.trim()?.toLongOrNull() ?: 0L,
        referFromUsername = resolvedFrom,
        referDisplayName = xmlTag(refer, "displayname")?.trim().orEmpty(),
        referContent = xmlTag(refer, "content").orEmpty(),
    )
}

internal fun quotePreviewText(raw: String?): String? =
    parseQuoteXml(raw)?.title?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

internal fun xmlTag(xml: String, name: String): String? {
    val match = Regex("<$name(?:\\s[^>]*)?(?:/>|>(.*?)</$name>)", RegexOption.DOT_MATCHES_ALL)
        .find(xml) ?: return null
    return decodeXmlText(match.groupValues[1])
}

internal fun decodeXmlText(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.startsWith("<![CDATA[") && trimmed.endsWith("]]>")) {
        return trimmed.substring(9, trimmed.length - 3)
    }
    return raw.replace(Regex("&(#x[0-9a-fA-F]+|#[0-9]+|lt|gt|amp|quot|apos);")) { m ->
        when (val e = m.groupValues[1]) {
            "lt" -> "<"
            "gt" -> ">"
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16)
                else e.substring(1).toIntOrNull()
                code?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
    }
}

internal fun msgTypePlaceholder(msgType: Int): String? = when (msgType) {
    3 -> "[图片]"
    34 -> "[语音]"
    43, 62 -> "[视频]"
    47 -> "[表情]"
    48 -> "[位置]"
    42 -> "[名片]"
    49 -> "[链接]"
    10000 -> "[系统消息]"
    else -> null
}
