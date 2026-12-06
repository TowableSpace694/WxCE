package com.hack.wxce.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

class QuoteNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "notification listener connected")
        NotificationLog.add("系统已连接通知监听")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(TAG, "notification listener disconnected")
        NotificationLog.add("通知监听已断开")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg !in TARGET_PACKAGES) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = extras.getCharSequence("android.text")?.toString().orEmpty()
        val bigText = extras.getCharSequence("android.bigText")?.toString().orEmpty()
        val lines = extras.getCharSequenceArray("android.textLines")
            ?.joinToString(" | ") { it.toString() }.orEmpty()

        Log.i(TAG, "notify title=$title")
        Log.i(TAG, "notify text=$text")
        if (bigText.isNotEmpty()) Log.i(TAG, "notify bigText=$bigText")
        if (lines.isNotEmpty()) Log.i(TAG, "notify lines=$lines")

        val event = QuoteParser.parse(title, text, bigText, lines, sbn.postTime)
        NotificationLog.add(event)
    }

    companion object {
        private const val TAG = "QuoteNotify"
        val TARGET_PACKAGES = setOf(
            "com.tencent.mm",
            "com.user64.wechat",
        )
    }
}
