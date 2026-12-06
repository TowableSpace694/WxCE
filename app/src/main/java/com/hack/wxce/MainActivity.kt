package com.hack.wxce

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.hack.wxce.spoof.BuildSpoofer
import com.hack.wxce.spoof.IlinkStore
import com.hack.wxce.spoof.KernelEnv
import com.hack.wxce.spoof.KernelSmoke
import com.hack.wxce.spoof.SignatureStore
import com.hack.wxce.spoof.StableDeviceId
import com.hack.wxce.spoof.WatchProfile

class MainActivity : ComponentActivity() {

    private lateinit var report: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "WXCE 环境自检"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
        })

        report = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, dp(16), 0, dp(16))
        }
        root.addView(report, LinearLayout.LayoutParams(-1, -2))

        root.addView(button("重新自检") { refresh() })
        root.addView(button("内核 smoke 启动") { runSmoke() })

        setContentView(ScrollView(this).apply { addView(root) })
        refresh()

        importIlinkFromIntent(intent)
        if (intent?.getBooleanExtra("smoke", false) == true) runSmoke()
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }

    private fun refresh() {
        val scene = StringBuilder()

        val fakePm = KernelEnv.fakeContext?.packageManager
        scene.appendLine("== 身份 ==")
        scene.appendLine("宿主包名(系统专用): ${applicationInfo.packageName}")
        scene.appendLine("内核看到包名     : ${KernelEnv.fakeContext?.packageName ?: "未注入"}")
        scene.appendLine("内核看到 opPkg   : ${KernelEnv.fakeContext?.opPackageName ?: "未注入"}")
        scene.appendLine("getPackagesForUid: " + runCatching {
            fakePm?.getPackagesForUid(Process.myUid())?.joinToString() ?: "-"
        }.getOrElse { "失败: ${it.javaClass.simpleName}" })
        scene.appendLine("对外声称版本     : ${WatchProfile.VERSION_NAME} (${WatchProfile.VERSION_CODE})")
        scene.appendLine("签名 SHA-256     : ${SignatureStore.sha256Hex()}")
        scene.appendLine("签名来源         : assets/sig/wechatkids_v175.der")
        scene.appendLine("signingInfo      : " + (if (SignatureStore.signingInfo != null) "已构造 (${SignatureStore.signingInfoSource})" else SignatureStore.signingInfoSource))
        @Suppress("DEPRECATION")
        val pmFlags = PackageManager.GET_SIGNATURES or
            (if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)
        scene.appendLine("内核查包名       : " + runCatching {
            val info = fakePm!!.getPackageInfo(WatchProfile.FAKE_PACKAGE, pmFlags)
            val signingSigners = if (BuildSpoofer.realSdkInt >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners?.size ?: 0
            } else -1
            "${info.packageName} v${info.versionName} sigs=${info.signatures?.size ?: 0} signingInfoSigners=$signingSigners"
        }.getOrElse { "查询失败: ${it.javaClass.simpleName}" })

        scene.appendLine()
        scene.appendLine("== Build ==")
        scene.appendLine("BRAND/MODEL      : ${Build.BRAND} / ${Build.MODEL}")
        scene.appendLine("MANUFACTURER/HW  : ${Build.MANUFACTURER} / ${Build.HARDWARE}")
        scene.appendLine("DEV/PROD/BOARD   : ${Build.DEVICE} / ${Build.PRODUCT} / ${Build.BOARD}")
        scene.appendLine("ID / DISPLAY     : ${Build.ID} / ${Build.DISPLAY}")
        scene.appendLine("SDK_INT/RELEASE  : ${Build.VERSION.SDK_INT} (${Build.VERSION.RELEASE})  [协议上报osVersion=${WatchProfile.device.sdkInt}]")
        scene.appendLine("SECURITY_PATCH   : ${Build.VERSION.SECURITY_PATCH}")
        scene.appendLine("FINGERPRINT      : ${Build.FINGERPRINT}")

        scene.appendLine()
        scene.appendLine("== 指纹与证书 ==")
        scene.appendLine("device_id        : ${StableDeviceId.value.ifEmpty { "(待配置 iLink 后生成)" }}")
        val ilink = IlinkStore.credential
        scene.appendLine("iLink 来源       : ${IlinkStore.source.label}")
        scene.appendLine("iLink            : " + (ilink?.let {
            "productId=${it.productId} sn=${it.deviceSn} keyVersion=${it.keyVersion}"
        } ?: "未配置（登录前必须补齐）"))

        scene.appendLine()
        scene.appendLine("== 内核 ==")
        scene.appendLine("native           : ${WxceApp.nativeStatus}")
        scene.append(KernelEnv.dump())
        scene.appendLine("smoke            : ${KernelSmoke.result}")
        scene.appendLine("原生边界         : __system_property_get(ro.*) 属系统原生层，无 root 不可改")

        report.text = scene.toString()
    }

    private fun importIlinkFromIntent(intent: android.content.Intent?) {
        val sn = intent?.getStringExtra("ilink_sn") ?: return
        val sig = intent.getStringExtra("ilink_sig") ?: return
        val pid = intent.getIntExtra("ilink_pid", 0)
        val kv = intent.getIntExtra("ilink_kv", 0)
        val cred = IlinkStore.Credential(pid, sn, sig, kv)
        if (!cred.isComplete()) {
            android.widget.Toast.makeText(
                this,
                "iLink 参数不完整，需同时提供 ilink_sn / ilink_sig / ilink_pid / ilink_kv",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        IlinkStore.save(this, cred, overrideEnv = true)
        KernelEnv.bindIlink(cred)
        StableDeviceId.ensure(this, allowFallback = false)
        android.widget.Toast.makeText(this, "iLink 证书已保存，重启 App 生效", android.widget.Toast.LENGTH_LONG).show()
        refresh()
    }

    private fun runSmoke() {
        report.text = "内核 smoke 运行中…（首次会在 native 层初始化，约数秒）"
        Thread {
            val result = KernelSmoke.run(this)
            main.post {
                report.text = result
            }
        }.start()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
