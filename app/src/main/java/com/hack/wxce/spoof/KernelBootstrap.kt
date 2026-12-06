package com.hack.wxce.spoof

import android.content.Context
import android.os.Build
import android.util.Log
import com.tencent.wechat.alita.proto.entity.AlitaConfigEntity
import com.tencent.wechat.alita.proto.entity.AlitaDefineEntity
import java.io.File
import java.util.Locale

object KernelBootstrap {

    private const val TAG = "KernelBootstrap"

    private const val CLIENT_VERSION = 3_506_505_477L

    fun start(ctx: Context): com.tencent.wechat.alita.interfaces.Context {
        val alita = com.tencent.wechat.alita.interfaces.Context("1")
        Log.i(TAG, "context created")

        alita.application?.setCallback(a5.c.a)
        alita.userManager?.setCallback(j4.c.a)
        alita.loginManager?.setCallback(j4.a.a)
        alita.emojiManager?.setCallback(a5.u.a)
        alita.conversationManager?.setCallback(a5.o.a)
        alita.contactManager?.setCallback(a5.o.a)
        alita.chatRoomManager?.setCallback(a5.o.a)
        alita.avatarManager?.setCallback(a5.f.a)
        alita.extensionManager?.setCallback(a5.w.a)
        alita.wxcodepayManager?.setCallback(j4.b.a)
        alita.commonUtil?.setCallback(j4.d.a)

        val config = buildConfig(ctx)
        val ret = alita.init(config)
        Log.i(TAG, "init ret=$ret deviceType=${config.deviceType} " +
            "deviceTypeId=${config.deviceTypeId} clientVersion=${config.clientVersion} " +
            "osVersion=${config.environmentConfig?.osVersion}")
        if (ret != 0) {
            throw IllegalStateException("alita.init failed with ret=$ret")
        }

        runCatching { alita.reportManager?.setDebugReport(false) }
        return alita
    }

    private fun buildConfig(ctx: Context): AlitaConfigEntity.StartConfig {
        val sdkDir = File(ctx.filesDir, "wechat").apply { mkdirs() }
        val locale = Locale.getDefault()
        val d = WatchProfile.device
        val deviceId = StableDeviceId.ensure(ctx, allowFallback = true)

        val builder = AlitaConfigEntity.StartConfig.newBuilder()
            .setSdkPath(sdkDir.absolutePath)
            .setDeviceId(deviceId)
            .setDeviceName("${d.brand} ${d.model}")
            .setDeviceType("Android")
            .setDeviceTypeId(AlitaDefineEntity.DeviceTypeId.kDeviceTypeIdKidsWatch_VALUE)
            .setClientVersion(CLIENT_VERSION)
            .setContactConfig(
                AlitaConfigEntity.ContactConfig.newBuilder()
                    .setIsBlocSystemContact(true)
                    .setIsBlocBizContact(true)
                    .build()
            )
            .setEmojiConfig(
                AlitaConfigEntity.EmojiConfig.newBuilder().apply {
                    runCatching {
                        val list = a5.u.d.getValue() as? Iterable<*>
                        val builtin = list?.filterIsInstance<AlitaConfigEntity.BuiltinEmojiConfig>()
                        if (!builtin.isNullOrEmpty()) {
                            addAllBuiltinEomjiConfig(builtin)
                        }
                    }
                    setIsAutoDownloadCustomEmoji(false)
                    setDisableFlag(2)
                }.build()
            )
            .setEnvironmentConfig(
                AlitaConfigEntity.EnvironmentConfig.newBuilder()
                    .setDeviceModel(d.model)
                    .setDeviceBrand(d.brand)
                    .setOsName("Android")
                    .setLanguage(locale.language)
                    .setLocale(locale.country)
                    .setOsVersion(d.sdkInt.toString())
                    .build()
            )
            .setCacheConfig(
                AlitaConfigEntity.CacheConfig.newBuilder()
                    .setAutoClean(true)
                    .setAutoCleanInterval(86400)
                    .setMessageCacheRetentionTime(604800)
                    .setEmojiCacheRetentionTime(604800)
                    .build()
            )

        IlinkStore.credential?.let { c ->
            builder.setIlinkConfig(
                AlitaConfigEntity.ILinkConfig.newBuilder()
                    .setIlinkProductId(c.productId)
                    .setDeviceSn(c.deviceSn)
                    .setDeviceSignature(com.google.protobuf.p.j(c.signature))
                    .setPublicKeyVersion(c.keyVersion)
                    .build()
            )
        }
        return builder.build()
    }
}
