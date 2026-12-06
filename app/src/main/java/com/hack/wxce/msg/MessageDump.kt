package com.hack.wxce.msg

import android.util.Log
import com.tencent.wechat.alita.interfaces.Context
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity

object MessageDump {

    private const val TAG = "MessageDump"

    fun run(alita: Context, limit: Int = 40) {
        val mm = alita.messageManager ?: run {
            Log.e(TAG, "no messageManager")
            return
        }
        val convs = alita.conversationManager?.conversationList ?: return

        for (i in 0 until convs.conversationCount) {
            val name = convs.getConversation(i).conversationName ?: continue
            val list = runCatching {
                mm.getMessageList(name, Long.MAX_VALUE, -limit, Long.MAX_VALUE,
                    AlitaDefineEntity.OrderType.kOrderTypeAsc)
            }.getOrNull() ?: continue

            val total = runCatching { list.msgCount }.getOrDefault(0)
            if (total == 0) continue

            var quoteCount = 0
            Log.i(TAG, "===== $name ($total 条) =====")
            for (j in 0 until total) {
                val m = runCatching { list.getMsg(j) }.getOrNull() ?: continue
                val content = m.content.orEmpty()
                val bytes = runCatching { m.byteContent.toBytes() }.getOrDefault(ByteArray(0))
                val hasXml = content.contains("<refermsg")
                val isPlaceholder = content.contains("无法显示此消息") || content.contains("暂不支持")
                val q = runCatching { m.parseQuotedMessage() }.getOrNull()
                if (q != null) quoteCount++

                if (isPlaceholder || hasXml) {
                    val src = runCatching { m.source.orEmpty() }.getOrDefault("")
                    val bsrc = runCatching { m.byteSource.toBytes() }.getOrDefault(ByteArray(0))
                    Log.i(TAG, "  ALLFIELDS svrId=${m.msgSvrid} type=${m.msgType} subType=${m.subType} " +
                        "subId=${m.subId} flag=${m.flag} status=${m.status} msgid=${m.msgid} newMsgid=${m.newMsgid}")
                    val flat = src.replace("\n", " ").replace("\r", " ")
                    Log.i(TAG, "    source(${src.length}B)=${flat.take(600)}")
                    if (bsrc.isNotEmpty()) {
                        Log.i(TAG, "    byteSource(${bsrc.size}B)=${String(bsrc, Charsets.UTF_8).take(400)}")
                    }
                }

                if (hasXml || isPlaceholder || m.msgType == 49 || q != null) {
                    Log.i(TAG, "  type=${m.msgType} svrId=${m.msgSvrid} bytes=${bytes.size}B " +
                        "xml=$hasXml placeholder=$isPlaceholder")
                    Log.i(TAG, "    content=${content.take(200)}")
                    if (q != null) Log.i(TAG, "    QUOTE: 引用「${q.quotedFrom}」${q.quotedText} ← ${q.replyText}")
                    if (bytes.isNotEmpty()) {
                        Log.i(TAG, "    hex=${bytes.take(32).joinToString(" ") { "%02x".format(it) }}")
                    }
                }
            }
            Log.i(TAG, "===== $name 引用消息数: $quoteCount =====")
        }
    }
}
