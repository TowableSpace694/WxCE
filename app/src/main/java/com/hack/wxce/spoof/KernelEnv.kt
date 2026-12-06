package com.hack.wxce.spoof

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.tencent.wechatkids.application.BaseApplication

object KernelEnv {

    private const val TAG = "KernelEnv"

    @Volatile
    var installed: Boolean = false
        private set

    @Volatile
    var fakeContext: IdentityContext? = null
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var ilinkBound: Boolean = false
        private set

    fun install(app: Application) {
        val notes = StringBuilder()
        try {
            IlinkStore.load(app)
            StableDeviceId.ensure(app, allowFallback = false)

            val fakeCtx = IdentityContext(app, WatchProfile.device)
            fakeContext = fakeCtx
            notes.append("fakePkg=${fakeCtx.packageName}; ")

            val cred = IlinkStore.credential
            if (cred != null) {
                val ok = bindIlink(cred)
                notes.append("ilink=${cred.productId}/${cred.deviceSn.take(8)}… ok=$ok; ")
            } else {
                bindIlink(null)
                notes.append("ilink=MISSING(未配置证书，登录前必须补齐); ")
            }

            g3.i.e(WatchProfile.VERSION_NAME)
            g3.i.g("app")
            g3.i.o(true)

            val baseApp = allocateBaseApplication(fakeCtx)
            BaseApplication.d = baseApp
            BaseApplication.e = fakeCtx

            t0.a.o(fakeCtx)
            t0.a.c = app
            t0.a.b = app
            t0.a.a(app)

            installed = true
            Log.i(TAG, "installed: $notes")
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, "install failed: $notes", t)
        }
    }

    private fun allocateBaseApplication(fakeCtx: Context): BaseApplication {
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeCls.getMethod("allocateInstance", Class::class.java)
        val instance = allocate.invoke(theUnsafe, BaseApplication::class.java) as BaseApplication

        val attach = ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
        attach.invoke(instance, fakeCtx)
        return instance
    }

    fun bindIlink(cred: IlinkStore.Credential?): Boolean {
        if (cred == null) {
            ilinkBound = false
            return false
        }
        val ok = setStatic("g5.a", "a", cred.productId) &&
            setStatic("g5.a", "b", cred.deviceSn) &&
            setStatic("g5.a", "c", cred.signature) &&
            setStatic("g5.a", "d", cred.keyVersion)
        ilinkBound = ok
        return ok
    }

    private fun setStatic(className: String, field: String, value: Any): Boolean {
        return try {
            val f = Class.forName(className).getDeclaredField(field)
            f.isAccessible = true
            f.set(null, value)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "set $className.$field failed: ${t.message}")
            false
        }
    }

    fun dump(): String = buildString {
        appendLine("KernelEnv.installed = $installed")
        appendLine("KernelEnv.fakeContext = ${fakeContext ?: "-"}")
        appendLine("KernelEnv.ilinkBound = $ilinkBound")
        error?.let { appendLine("KernelEnv.error = $it") }
        appendLine("g5.a = ${readStatics()}")
    }

    private fun readStatics(): String = try {
        val c = Class.forName("g5.a")
        val a = c.getDeclaredField("a").apply { isAccessible = true }.getInt(null)
        val b = c.getDeclaredField("b").apply { isAccessible = true }.get(null) as? String
        val d = c.getDeclaredField("d").apply { isAccessible = true }.getInt(null)
        "productId=$a sn=${b?.take(8)}… keyVersion=$d"
    } catch (t: Throwable) {
        "read failed: ${t.message}"
    }
}
