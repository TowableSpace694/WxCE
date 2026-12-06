package com.hack.wxce.spoof

import android.os.Build
import android.util.Log

object BuildSpoofer {

    private const val TAG = "BuildSpoofer"

    @Volatile
    private var capturedReal = false

    @Volatile
    var realSdkInt: Int = Build.VERSION.SDK_INT
        private set

    @Volatile
    var realRelease: String = Build.VERSION.RELEASE
        private set

    @Volatile
    var realFingerprint: String = Build.FINGERPRINT
        private set

    @Volatile
    var realBrand: String = Build.BRAND.orEmpty()
        private set

    @Volatile
    var realModel: String = Build.MODEL.orEmpty()
        private set

    @Volatile
    var sdkIntSpoofed: Boolean = false
        private set

    @Synchronized
    fun apply(d: WatchProfile.Device) {
        if (!capturedReal) {
            realSdkInt = Build.VERSION.SDK_INT
            realRelease = Build.VERSION.RELEASE
            realFingerprint = Build.FINGERPRINT
            realBrand = Build.BRAND.orEmpty()
            realModel = Build.MODEL.orEmpty()
            capturedReal = true
        }

        setString("android.os.Build", "BRAND", d.brand)
        setString("android.os.Build", "MANUFACTURER", d.manufacturer)
        setString("android.os.Build", "MODEL", d.model)
        setString("android.os.Build", "DEVICE", d.device)
        setString("android.os.Build", "PRODUCT", d.product)
        setString("android.os.Build", "HARDWARE", d.hardware)
        setString("android.os.Build", "BOARD", d.board)
        setString("android.os.Build", "BOOTLOADER", d.bootloader)
        setString("android.os.Build", "ID", d.buildId)
        setString("android.os.Build", "DISPLAY", d.display)
        setString("android.os.Build", "HOST", d.host)
        setString("android.os.Build", "USER", d.user)
        setString("android.os.Build", "TAGS", d.tags)
        setString("android.os.Build", "TYPE", d.type)
        setString("android.os.Build", "FINGERPRINT", d.fingerprint)
        setString("android.os.Build", "SERIAL", "unknown")
        setString("android.os.Build", "RADIO", "unknown")

        setOptionalString("android.os.Build", "SOC_MANUFACTURER", d.socManufacturer)
        setOptionalString("android.os.Build", "SOC_MODEL", d.socModel)
        setOptionalString("android.os.Build", "SKU", d.sku)
        setOptionalString("android.os.Build", "ODM_SKU", d.odmSku)

        setString("android.os.Build\$VERSION", "RELEASE", d.release)
        setString("android.os.Build\$VERSION", "INCREMENTAL", d.incremental)
        setString("android.os.Build\$VERSION", "SECURITY_PATCH", d.securityPatch)
        setString("android.os.Build\$VERSION", "CODENAME", "REL")
        setString("android.os.Build\$VERSION", "BASE_OS", "")
        setString("android.os.Build\$VERSION", "SDK", d.sdkInt.toString())
        setOptionalString("android.os.Build\$VERSION", "RELEASE_OR_CODENAME", d.release)
        setOptionalString("android.os.Build\$VERSION", "RELEASE_OR_PREVIEW_DISPLAY", d.release)

        sdkIntSpoofed = false

        Log.i(
            TAG,
            "Build spoofed: ${d.brand}/${d.model} sdkInt=${Build.VERSION.SDK_INT}(proto=${d.sdkInt}) " +
                "rel=${Build.VERSION.RELEASE} fp=${d.fingerprint}"
        )
    }

    private fun setString(className: String, field: String, value: String) {
        try {
            val f = Class.forName(className).getDeclaredField(field)
            f.isAccessible = true
            f.set(null, value)
        } catch (t: Throwable) {
            Log.w(TAG, "spoof $className.$field failed: ${t.message}")
        }
    }

    private fun setOptionalString(className: String, field: String, value: String) {
        try {
            val f = Class.forName(className).getDeclaredField(field)
            f.isAccessible = true
            f.set(null, value)
        } catch (_: NoSuchFieldException) {
        } catch (t: Throwable) {
            Log.w(TAG, "spoof optional $className.$field failed: ${t.message}")
        }
    }

    private fun setInt(className: String, field: String, value: Int) {
        try {
            val f = Class.forName(className).getDeclaredField(field)
            f.isAccessible = true
            f.setInt(null, value)
        } catch (t: Throwable) {
            Log.w(TAG, "spoof int $className.$field failed: ${t.message}")
        }
    }
}
