package com.hack.wxce.notify

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity

class NotifyActivity : ComponentActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var statusView: TextView
    private lateinit var logView: TextView

    private val ticker = object : Runnable {
        override fun run() {
            logView.text = NotificationLog.format().ifEmpty { "（暂无通知，等别人发消息/引用）" }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }

        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        root.addView(statusView, LinearLayout.LayoutParams(-1, -2))

        root.addView(Button(this).apply {
            text = "开启通知使用权（必须授权）"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "刷新状态"
            setOnClickListener { refreshStatus() }
        })

        logView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(logView, LinearLayout.LayoutParams(-1, -2))

        setContentView(ScrollView(this).apply { addView(root) })
        refreshStatus()
        ui.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        ui.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun refreshStatus() {
        val enabled = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners",
        ).orEmpty()
        val mine = ComponentName(this, QuoteNotificationService::class.java).flattenToString()
        val granted = enabled.contains(mine)
        statusView.text = buildString {
            appendLine("通知使用权：${if (granted) "已授权" else "未授权（点上面按钮去开启）"}")
            appendLine("监听目标：${QuoteNotificationService.TARGET_PACKAGES.joinToString("、")}")
            appendLine("事件数：${NotificationLog.events.size}")
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
