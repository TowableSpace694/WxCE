package com.hack.wxce.spoof

import android.content.Context
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import android.util.Log
import java.security.MessageDigest

object SignatureStore {

    private const val TAG = "SignatureStore"
    private const val ASSET = "sig/wechatkids_v175.der"

    @Volatile
    var signatures: Array<Signature> = emptyArray()
        private set

    @Volatile
    var signingInfo: Any? = null
        private set

    @Volatile
    var signingInfoSource: String = "未构造"
        private set

    @Volatile
    var loaded: Boolean = false
        private set

    fun init(ctx: Context) {
        if (loaded) return
        try {
            val der = ctx.assets.open(ASSET).use { it.readBytes() }
            val sig = Signature(der)
            signatures = arrayOf(sig)
            signingInfo = buildSigningInfo(sig)
            loaded = true
            Log.i(TAG, "signature loaded, sha256=${sha256(der)}, signingInfo=$signingInfoSource")
        } catch (t: Throwable) {
            Log.e(TAG, "load signature failed: ${t.message}", t)
        }
    }

    fun sha256Hex(): String = signatures.firstOrNull()?.let { sha256(it.toByteArray()) } ?: "-"

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun buildSigningInfo(sig: Signature): Any? {
        val sdk = BuildSpoofer.realSdkInt
        if (sdk < Build.VERSION_CODES.P) {
            signingInfoSource = "API < 28 无需 SigningInfo"
            return null
        }

        if (sdk >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                @Suppress("NewApi")
                val info = SigningInfo(
                    3,
                    listOf(sig),
                    null,
                    null,
                )
                if (info.apkContentsSigners?.firstOrNull() == sig) {
                    signingInfoSource = "公开 API (v3)"
                    return info
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Public SigningInfo ctor failed: ${t.message}")
            }
        }

        try {
            val detailsCls = Class.forName("android.content.pm.SigningDetails")
            val detailsCtor = detailsCls.getDeclaredConstructor(
                Array<Signature>::class.java,
                Int::class.javaPrimitiveType,
                Array<Signature>::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val details = detailsCtor.newInstance(arrayOf(sig), 3, null, 0)
            val infoCtor = SigningInfo::class.java
                .getDeclaredConstructor(detailsCls)
                .apply { isAccessible = true }
            val info = infoCtor.newInstance(details) as SigningInfo
            if (info.apkContentsSigners?.firstOrNull() == sig) {
                signingInfoSource = "反射构造"
                return info
            }
        } catch (t: Throwable) {
            Log.w(TAG, "SigningDetails reflection failed: ${t.javaClass.simpleName}")
        }

        try {
            val ppDetailsCls = Class.forName("android.content.pm.PackageParser\$SigningDetails")
            val ppCtor = ppDetailsCls.getDeclaredConstructor(
                Array<Signature>::class.java,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val ppDetails = ppCtor.newInstance(arrayOf(sig), 3)
            val infoCtor = SigningInfo::class.java
                .getDeclaredConstructor(ppDetailsCls)
                .apply { isAccessible = true }
            val info = infoCtor.newInstance(ppDetails) as SigningInfo
            if (info.apkContentsSigners?.firstOrNull() == sig) {
                signingInfoSource = "反射构造 (PP)"
                return info
            }
        } catch (t: Throwable) {
            Log.w(TAG, "PackageParser.SigningDetails reflection failed: ${t.javaClass.simpleName}")
        }

        signingInfoSource = "不可用（API $sdk 隐藏 API 限制）"
        return null
    }
}
