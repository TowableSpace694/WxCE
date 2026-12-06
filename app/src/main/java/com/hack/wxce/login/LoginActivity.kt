package com.hack.wxce.login

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.hack.wxce.spoof.KernelSmoke

class LoginActivity : ComponentActivity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var qrView: ImageView
    private lateinit var stateView: TextView
    private lateinit var hintView: TextView
    private var shownBitmap: Bitmap? = null

    private val ticker = object : Runnable {
        override fun run() {
            val st = LoginFlow.state
            stateView.text = buildString {
                appendLine("状态：${st.text}")
                if (st.nickname != null) appendLine("用户：${st.nickname}")
                appendLine("登录：${st.loginState}")
            }
            if (st.qrBitmap !== shownBitmap) {
                shownBitmap = st.qrBitmap
                qrView.setImageBitmap(shownBitmap)
            }
            ui.postDelayed(this, 600)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(32), dp(16), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "手表绑定二维码"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))

        stateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(stateView, LinearLayout.LayoutParams(-1, -2))

        qrView = ImageView(this).apply {
            setBackgroundColor(0xFFFFFFFF.toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(qrView, LinearLayout.LayoutParams(dp(320), dp(320)))

        hintView = TextView(this).apply {
            text = "用手机微信扫一扫 → 添加设备 → 确认绑定"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(hintView, LinearLayout.LayoutParams(-1, -2))

        root.addView(button("刷新二维码") { startQr() })
        root.addView(button("取消") { LoginFlow.cancel() })

        setContentView(ScrollView(this).apply { addView(root) })

        LoginFlow.cacheDir = cacheDir

        if (intent?.getBooleanExtra("listen", false) == true) {
            LoginFlow.onLoggedIn = { alita ->
                alita.messageManager.let { mm ->
                    com.hack.wxce.msg.WxMessageApi.mmRef = mm
                    mm.setCallback(com.hack.wxce.msg.WxMessageApi.callback())
                }
                android.util.Log.i("LoginUI", "message listener attached")

                Thread {
                    Thread.sleep(1500)
                    if (intent?.getBooleanExtra("dump", false) == true) {
                        com.hack.wxce.msg.MessageDump.run(alita)
                    }
                    runCatching {
                        val taskId = System.currentTimeMillis()
                        alita.contactManager?.initContacts(taskId)
                        alita.conversationManager?.syncConversationSequence(taskId + 1)
                        alita.application?.triggerSync(7)
                        alita.application?.triggerHeartbeat()
                        android.util.Log.i("LoginUI", "full sync triggered (contacts + conversations + sync7)")
                    }.onFailure { android.util.Log.w("LoginUI", "sync failed: ${it.message}") }
                }.start()
            }
        }

        if (intent?.getBooleanExtra("selftest", false) == true) {
            LoginFlow.onLoggedIn = { alita ->
                Thread {
                    Thread.sleep(3000)
                    com.hack.wxce.msg.ApiSelfTest.run(alita)
                }.start()
            }
        }

        ui.post(ticker)
        startQr()
    }

    override fun onDestroy() {
        ui.removeCallbacks(ticker)
        super.onDestroy()
    }

    private fun startQr() {
        qrView.setImageDrawable(null)
        shownBitmap = null
        Thread {
            try {
                if (KernelSmoke.alitaContext == null) KernelSmoke.run(this)
                if (!LoginFlow.tryAutoLogin(this)) {
                    LoginFlow.start(this, LoginFlow.Mode.WATCH_BIND)
                }
            } catch (t: Throwable) {
                Log.e("LoginUI", "startQr failed: ${t.message}", t)
            }
        }.start()
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
