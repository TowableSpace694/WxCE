package com.hack.wxce.msg

import android.util.Log
import com.tencent.wechat.alita.interfaces.MessageManager

object ApiSelfTest {

    private const val TAG = "ApiSelfTest"

    @Volatile
    var running = false
        private set

    fun run(alita: com.tencent.wechat.alita.interfaces.Context) {
        if (running) {
            Log.i(TAG, "already running")
            return
        }
        running = true

        val mm = alita.messageManager
        val self = runCatching {
            alita.userManager.userList.getUser(0).username
        }.getOrDefault("")

        val conversations = runCatching { alita.conversationManager.conversationList }.getOrNull()
        val targets = mutableListOf<String>()
        if (conversations != null) {
            for (i in 0 until conversations.conversationCount) {
                val c = conversations.getConversation(i)
                targets += c.conversationName
                Log.i(TAG, "conversation[$i] ${c.conversationName} nick=${c.nickname} unread=${c.unreadCount}")
            }
        }
        val toUser = targets.firstOrNull { it == "filehelper" }
            ?: targets.firstOrNull { !it.endsWith("@chatroom") }
            ?: run {
                Log.e(TAG, "no usable conversation, abort")
                running = false
                return
            }
        Log.i(TAG, "selftest target = $toUser, self = $self")

        val text = "WXCE 自测 ${System.currentTimeMillis() % 100000}"

        WxMessageApi.onSendTextDone = { _, code, _, msgId ->
            val realMsg = runCatching { mm.getMessage(msgId) }.getOrNull()
            val svrId = realMsg?.msgSvrid?.takeIf { it > 0L } ?: msgId
            Log.i(TAG, "[1/3] sendText done code=$code msgId=$msgId svrId=$svrId")
            if (code == 0 && svrId != 0L) {
                val quoted = realMsg ?: com.tencent.wechat.alita.proto.entity.AlitaMessageEntity.Message.newBuilder()
                    .setMsgSvrid(svrId)
                    .setMsgType(1)
                    .setFromUsername(self)
                    .setContent(text)
                    .build()
                WxMessageApi.sendQuote(mm, toUser, "引用自测：$text", quoted, quotedDisplayName = self)
            } else {
                Log.e(TAG, "sendText failed, stop selftest")
                running = false
            }
        }
        WxMessageApi.onSendAppDone = { _, code, _, msgId ->
            val svrId = runCatching { mm.getMessage(msgId)?.msgSvrid }.getOrNull()?.takeIf { it > 0L } ?: msgId
            Log.i(TAG, "[2/3] sendQuote done code=$code msgId=$msgId svrId=$svrId")
            if (code == 0 && svrId != 0L) {
                Thread {
                    Thread.sleep(1500)
                    WxMessageApi.recall(mm, svrId)
                }.start()
            } else {
                Log.e(TAG, "sendQuote failed, stop selftest")
                running = false
            }
        }
        WxMessageApi.onRecallDone = { code, svrId ->
            Log.i(TAG, "[3/3] recall done code=$code svrId=$svrId —— 自测结束")
            running = false
        }

        mm.setCallback(WxMessageApi.callback())
        WxMessageApi.sendText(mm, toUser, text)
    }
}
