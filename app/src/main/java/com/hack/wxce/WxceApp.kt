package com.hack.wxce

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.multidex.MultiDex
import com.hack.wxce.data.WxLocalCache
import com.hack.wxce.media.AvatarLoader
import com.hack.wxce.media.MediaBitmapLoader
import com.hack.wxce.media.StickerLoader
import com.hack.wxce.spoof.BuildSpoofer
import com.hack.wxce.spoof.KernelEnv
import com.hack.wxce.spoof.SignatureStore
import com.hack.wxce.spoof.WatchProfile

class WxceApp : Application() {

    override fun attachBaseContext(base: Context) {
        WatchProfile.load(base)
        SignatureStore.init(base)
        BuildSpoofer.apply(WatchProfile.device)

        super.attachBaseContext(base)
        MultiDex.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        WxLocalCache.init(this)
        MediaBitmapLoader.init(this)
        KernelEnv.install(this)
        loadNative()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        MediaBitmapLoader.trimMemory(level)
        AvatarLoader.trimMemory(level)
        StickerLoader.trimMemory(level)
    }

    private fun loadNative() {
        nativeStatus = try {
            System.loadLibrary("c++_shared")
            System.loadLibrary("wechat_alita")
            System.loadLibrary("wechatxlog")
            "loaded"
        } catch (t: Throwable) {
            Log.e(TAG, "load native failed: ${t.message}", t)
            "FAILED ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    companion object {
        private const val TAG = "WxceApp"

        @Volatile
        var nativeStatus: String = "not-loaded"
            private set
    }
}
