package com.hack.wxce.spoof

import android.content.Context
import android.util.Log
import java.security.MessageDigest

object StableDeviceId {

    private const val TAG = "StableDeviceId"
    private const val SP = "user"
    private const val KEY = "device_id_key"
    private const val KEY_SOURCE_SN = "device_id_source_sn"
    private const val KEY_IS_FALLBACK = "device_id_is_fallback"

    @Volatile
    var value: String = ""
        private set

    @Synchronized
    fun ensure(ctx: Context, allowFallback: Boolean = false): String {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val existing = sp.getString(KEY, null)
        val savedSn = sp.getString(KEY_SOURCE_SN, null)
        val savedFallback = sp.getBoolean(KEY_IS_FALLBACK, false)
        val ilinkSn = IlinkStore.credential?.deviceSn?.trim()?.takeIf { it.isNotEmpty() }

        if (!existing.isNullOrBlank() && existing.length >= 10) {
            val canReuse = when {
                ilinkSn != null -> !savedFallback && savedSn == ilinkSn
                allowFallback -> savedFallback && savedSn.isNullOrEmpty()
                else -> false
            }
            if (canReuse) {
                value = existing
                Log.i(TAG, "reuse device_id=$existing (fallback=$savedFallback)")
                return existing
            }
        }

        val (seed, isFallback) = when {
            ilinkSn != null -> ilinkSn to false
            allowFallback -> "wxce:${WatchProfile.device.brand}:${WatchProfile.device.model}:${WatchProfile.FAKE_PACKAGE}" to true
            else -> {
                value = ""
                return ""
            }
        }
        val id = md5Hex(seed).take(15)
        sp.edit()
            .putString(KEY, id)
            .putString(KEY_SOURCE_SN, ilinkSn.orEmpty())
            .putBoolean(KEY_IS_FALLBACK, isFallback)
            .commit()
        value = id
        Log.i(TAG, "generated device_id=$id from seed=${seed.take(12)}… fallback=$isFallback")
        return id
    }

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
