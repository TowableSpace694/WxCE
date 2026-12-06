package com.hack.wxce.spoof

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream

object KernelSmoke {

    private const val TAG = "KernelSmoke"
    private val initLock = Any()

    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var alitaContext: com.tencent.wechat.alita.interfaces.Context? = null
        private set

    @Volatile
    var result: String = "未运行"
        private set

    fun run(ctx: Context): String {
        alitaContext?.let { return result }
        synchronized(initLock) {
            alitaContext?.let { return result }
            running = true
            result = "运行中…"
            return try {
                releaseAssets(ctx)

                m3.j.h(m4.s())
                enableKernelLog(ctx)

                val fakePmInfo = runCatching {
                    KernelEnv.fakeContext?.packageManager
                        ?.getPackageInfo(WatchProfile.FAKE_PACKAGE, 0)
                }.getOrNull()
                Log.i(
                    TAG,
                    "fake package lookup: pkg=${fakePmInfo?.packageName} v=${fakePmInfo?.versionName} " +
                        "sigs=${fakePmInfo?.signatures?.size ?: 0}"
                )

                val alitaCtx = KernelBootstrap.start(ctx)
                a5.a.a = alitaCtx
                a5.a.c = true

                runCatching {
                    alitaCtx.application?.setForeground(true)
                    alitaCtx.application?.triggerHeartbeat()
                    Log.i(TAG, "application foreground + heartbeat triggered")
                }.onFailure { Log.w(TAG, "application setup failed: ${it.message}") }

                result = "OK  内核 Context 已创建\n" +
                    "context = ${alitaCtx.javaClass.name}\n" +
                    "taskManager = ${runCatching { alitaCtx.taskManager }.getOrNull()}"
                this.alitaContext = alitaCtx
                Log.i(TAG, result)
                result
            } catch (t: Throwable) {
                this.alitaContext = null
                result = "FAILED  ${t.javaClass.name}: ${t.message}\n${t.stackTraceToString().take(1200)}"
                Log.e(TAG, "smoke failed", t)
                result
            } finally {
                running = false
            }
        }
    }

    private fun probeAlarm() {
        runCatching {
            val c2j = Class.forName("com.tencent.mars.comm.PlatformComm\$C2Java")
            val m = c2j.getMethod("startAlarm", Int::class.java, Int::class.java, Int::class.java)
            for (type in intArrayOf(100, 105, 110, 119, 120)) {
                val ret = runCatching { m.invoke(null, type, 900000 + type, 3000) }
                Log.i(TAG, "startAlarm(type=$type) -> $ret")
            }
        }.onFailure { Log.w(TAG, "probeAlarm failed: ${it.message}") }
    }

    private fun enableKernelLog(ctx: Context) {
        runCatching {
            val dir = java.io.File(ctx.filesDir, "wxce-log").apply { if (!exists()) mkdirs() }
            val cfg = com.tencent.wechat.alita.proto.entity.AlitaLogEntity.LogConfig.newBuilder()
                .setLevel(4)
                .setIsEnableConsole(false)
                .setIsUseAlitaLog(true)
                .setLogDir(dir.absolutePath)
                .setMaxLogFileSize(4 * 1024 * 1024)
                .setMaxAliveDays(1)
                .build()
            val ret = com.tencent.wechat.alita.interfaces.Log().start(cfg)
            runCatching { com.tencent.mars.xlog.c.h(com.tencent.mars.xlog.Xlog()) }
            Log.i(TAG, "kernel log started ret=$ret dir=${dir.absolutePath}")
        }.onFailure { Log.w(TAG, "enableKernelLog failed: ${it.message}") }
    }

    private fun releaseAssets(ctx: Context) {
        val sdkDir = File(ctx.filesDir, "wechat").apply { if (!exists()) mkdirs() }
        listOf("wbaes_key.dat", "natives_sec_blob.dat").forEach { name ->
            val dest = File(sdkDir, name)
            if (dest.exists() && dest.length() > 0) return@forEach
            runCatching {
                ctx.assets.open(name).use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
            }.onFailure { Log.w(TAG, "release $name failed: ${it.message}") }
        }
    }
}
