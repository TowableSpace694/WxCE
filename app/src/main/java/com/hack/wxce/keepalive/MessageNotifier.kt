package com.hack.wxce.keepalive

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.hack.wxce.R
import com.hack.wxce.spoof.BuildSpoofer
import com.hack.wxce.ui.WxceActivity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object MessageNotifier {
    private const val TAG = "MessageNotifier"

    const val CHANNEL_ID_SOUND_VIBRATE = "WeChat-Ch-01-SV"
    const val CHANNEL_ID_VIBRATE_ONLY = "WeChat-Ch-01-V"
    const val CHANNEL_ID_SOUND_ONLY = "WeChat-Ch-01-S"
    const val CHANNEL_ID_SILENT = "WeChat-Ch-01-Silent"
    const val CHANNEL_ID = CHANNEL_ID_SOUND_VIBRATE

    private val VIBRATION_PATTERN = longArrayOf(0, 150, 120, 180)

    private val idCounter = AtomicInteger(300)
    private val convIdMap = ConcurrentHashMap<String, Int>()

    fun notifyMessage(
        context: Context,
        conversationId: String,
        title: String,
        body: String,
        playSound: Boolean,
        vibrate: Boolean,
    ) {
        if (conversationId.isBlank() || conversationId == "fmessage") return
        val inFg = AppForegroundTracker.inForeground.value
        val activeConv = AppForegroundTracker.currentConversationId.value
        if (inFg && activeConv == conversationId) return

        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted, skip notify")
            return
        }

        val channelId = resolveChannelId(playSound, vibrate)
        ensureChannel(appCtx, channelId, playSound, vibrate)

        val notifId = notificationIdFor(conversationId)
        val intent = Intent(appCtx, WxceActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(WxceActivity.EXTRA_CONVERSATION_ID, conversationId)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(appCtx, notifId, intent, piFlags)

        val safeTitle = title.trim().ifBlank { conversationId }.take(16)
        val safeBody = body.trim().ifBlank { "[新消息]" }
        val person = Person.Builder().setName(safeTitle).build()
        val style = NotificationCompat.MessagingStyle(person)
            .addMessage(safeBody, System.currentTimeMillis(), person)

        val priority = if (playSound || vibrate) {
            NotificationCompat.PRIORITY_HIGH
        } else {
            NotificationCompat.PRIORITY_LOW
        }

        val builder = NotificationCompat.Builder(appCtx, channelId)
            .setSmallIcon(R.drawable.ic_stat_wxce)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setStyle(style)
            .setPriority(priority)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setLights(Color.GREEN, 0, 2000)

        if (vibrate) {
            builder.setVibrate(VIBRATION_PATTERN)
        } else {
            builder.setVibrate(longArrayOf(0L))
        }
        if (playSound) {
            builder.setSound(Settings.System.DEFAULT_NOTIFICATION_URI)
        } else {
            builder.setSound(null)
            builder.setSilent(!vibrate)
        }

        val isWatch = appCtx.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)
        if (isWatch) {
            builder.extend(
                NotificationCompat.WearableExtender()
                    .setHintContentIntentLaunchesActivity(true),
            )
            if (BuildSpoofer.realBrand.equals("Xiaoxun", ignoreCase = true)) {
                builder.setGroup("消息通知")
            }
        }

        runCatching {
            NotificationManagerCompat.from(appCtx).notify(notifId, builder.build())
        }.onFailure {
            Log.w(TAG, "notify failed: ${it.message}")
        }
    }

    fun cancelConversation(context: Context, conversationId: String) {
        val id = convIdMap[conversationId] ?: return
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(id) }
    }

    fun notifyLoggedOut(context: Context, reason: String) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(appCtx, CHANNEL_ID_SOUND_VIBRATE, playSound = true, vibrate = true)
        val intent = Intent(appCtx, WxceActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(appCtx, LOGOUT_NOTIF_ID, intent, piFlags)

        val builder = NotificationCompat.Builder(appCtx, CHANNEL_ID_SOUND_VIBRATE)
            .setSmallIcon(R.drawable.ic_stat_wxce)
            .setContentTitle("微信已退出登录")
            .setContentText(reason.ifBlank { "账号已在其他设备退出，请重新扫码登录" })
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        runCatching {
            NotificationManagerCompat.from(appCtx).notify(LOGOUT_NOTIF_ID, builder.build())
        }.onFailure {
            Log.w(TAG, "notifyLoggedOut failed: ${it.message}")
        }
    }

    private const val LOGOUT_NOTIF_ID = 299

    fun cancelAll(context: Context) {
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancelAll() }
    }

    private fun notificationIdFor(convId: String): Int =
        convIdMap.getOrPut(convId) { idCounter.getAndIncrement() }

    private fun resolveChannelId(playSound: Boolean, vibrate: Boolean): String = when {
        playSound && vibrate -> CHANNEL_ID_SOUND_VIBRATE
        !playSound && vibrate -> CHANNEL_ID_VIBRATE_ONLY
        playSound && !vibrate -> CHANNEL_ID_SOUND_ONLY
        else -> CHANNEL_ID_SILENT
    }

    private fun ensureChannel(
        context: Context,
        channelId: String,
        playSound: Boolean,
        vibrate: Boolean,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(channelId) != null) return

        val (name, desc, importance) = when (channelId) {
            CHANNEL_ID_SOUND_VIBRATE -> Triple(
                "微信消息（声音与震动）",
                "WXCE 实时新消息提醒（开启声音与震动）",
                NotificationManager.IMPORTANCE_HIGH,
            )
            CHANNEL_ID_VIBRATE_ONLY -> Triple(
                "微信消息（仅震动）",
                "WXCE 实时新消息提醒（仅震动提醒）",
                NotificationManager.IMPORTANCE_HIGH,
            )
            CHANNEL_ID_SOUND_ONLY -> Triple(
                "微信消息（仅声音）",
                "WXCE 实时新消息提醒（仅提示音提醒）",
                NotificationManager.IMPORTANCE_HIGH,
            )
            else -> Triple(
                "微信消息（静默）",
                "WXCE 静默新消息提醒（无声音无震动）",
                NotificationManager.IMPORTANCE_LOW,
            )
        }

        val ch = NotificationChannel(channelId, name, importance).apply {
            description = desc
            enableVibration(vibrate)
            if (vibrate) {
                vibrationPattern = VIBRATION_PATTERN
            } else {
                vibrationPattern = longArrayOf(0L)
            }
            if (playSound) {
                setSound(Settings.System.DEFAULT_NOTIFICATION_URI, Notification.AUDIO_ATTRIBUTES_DEFAULT)
            } else {
                setSound(null, null)
            }
        }
        nm.createNotificationChannel(ch)
    }
}
