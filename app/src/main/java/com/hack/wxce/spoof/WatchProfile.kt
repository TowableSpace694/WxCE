package com.hack.wxce.spoof

import android.content.Context

object WatchProfile {

    const val FAKE_PACKAGE = "com.tencent.wechatkids"

    const val VERSION_NAME = "1.7.5"
    const val VERSION_CODE = 10705

    data class Device(
        val brand: String,
        val manufacturer: String,
        val model: String,
        val device: String,
        val product: String,
        val hardware: String,
        val board: String = "xunwatch",
        val bootloader: String = "unknown",
        val buildId: String = "RP1A.200720.011",
        val incremental: String = "V1.7.5.20230816",
        val display: String = "RP1A.200720.011 release-keys",
        val release: String = "11",
        val sdkInt: Int = 30,
        val securityPatch: String = "2023-08-05",
        val host: String = "build-server",
        val user: String = "android-build",
        val tags: String = "release-keys",
        val type: String = "user",
        val socManufacturer: String = "MediaTek",
        val socModel: String = "MT6580",
        val sku: String = "xunwatch",
        val odmSku: String = "xunwatch",
    ) {
        val fingerprint: String
            get() = "$brand/$product/$device:$release/$buildId/$incremental:$type/$tags"
    }

    private val DEFAULT = Device(
        brand = "Xiaoxun",
        manufacturer = "Xiaoxun",
        model = "XunWatch",
        device = "xunwatch",
        product = "xunwatch",
        hardware = "mt6580",
        board = "xunwatch",
        bootloader = "unknown",
        buildId = "RP1A.200720.011",
        incremental = "V1.7.5.20230816",
        display = "RP1A.200720.011 release-keys",
        release = "11",
        sdkInt = 30,
        securityPatch = "2023-08-05",
        host = "build-server",
        user = "android-build",
        tags = "release-keys",
        type = "user",
        socManufacturer = "MediaTek",
        socModel = "MT6580",
        sku = "xunwatch",
        odmSku = "xunwatch",
    )

    @Volatile
    var device: Device = DEFAULT
        private set

    fun load(ctx: Context) {
        val sp = ctx.getSharedPreferences("wxce_profile", Context.MODE_PRIVATE)
        device = Device(
            brand = sp.getString("brand", DEFAULT.brand).orEmpty().ifBlank { DEFAULT.brand },
            manufacturer = sp.getString("manufacturer", DEFAULT.manufacturer).orEmpty().ifBlank { DEFAULT.manufacturer },
            model = sp.getString("model", DEFAULT.model).orEmpty().ifBlank { DEFAULT.model },
            device = sp.getString("device", DEFAULT.device).orEmpty().ifBlank { DEFAULT.device },
            product = sp.getString("product", DEFAULT.product).orEmpty().ifBlank { DEFAULT.product },
            hardware = sp.getString("hardware", DEFAULT.hardware).orEmpty().ifBlank { DEFAULT.hardware },
            board = sp.getString("board", DEFAULT.board).orEmpty().ifBlank { DEFAULT.board },
            bootloader = sp.getString("bootloader", DEFAULT.bootloader).orEmpty().ifBlank { DEFAULT.bootloader },
            buildId = sp.getString("build_id", DEFAULT.buildId).orEmpty().ifBlank { DEFAULT.buildId },
            incremental = sp.getString("incremental", DEFAULT.incremental).orEmpty().ifBlank { DEFAULT.incremental },
            display = sp.getString("display", DEFAULT.display).orEmpty().ifBlank { DEFAULT.display },
            release = sp.getString("release", DEFAULT.release).orEmpty().ifBlank { DEFAULT.release },
            sdkInt = sp.getInt("sdk_int", DEFAULT.sdkInt).takeIf { it > 0 } ?: DEFAULT.sdkInt,
            securityPatch = sp.getString("security_patch", DEFAULT.securityPatch).orEmpty().ifBlank { DEFAULT.securityPatch },
            host = sp.getString("host", DEFAULT.host).orEmpty().ifBlank { DEFAULT.host },
            user = sp.getString("user", DEFAULT.user).orEmpty().ifBlank { DEFAULT.user },
            tags = sp.getString("tags", DEFAULT.tags).orEmpty().ifBlank { DEFAULT.tags },
            type = sp.getString("type", DEFAULT.type).orEmpty().ifBlank { DEFAULT.type },
            socManufacturer = sp.getString("soc_manufacturer", DEFAULT.socManufacturer).orEmpty().ifBlank { DEFAULT.socManufacturer },
            socModel = sp.getString("soc_model", DEFAULT.socModel).orEmpty().ifBlank { DEFAULT.socModel },
            sku = sp.getString("sku", DEFAULT.sku).orEmpty().ifBlank { DEFAULT.sku },
            odmSku = sp.getString("odm_sku", DEFAULT.odmSku).orEmpty().ifBlank { DEFAULT.odmSku },
        )
    }

    fun save(ctx: Context, d: Device) {
        ctx.getSharedPreferences("wxce_profile", Context.MODE_PRIVATE).edit()
            .putString("brand", d.brand)
            .putString("manufacturer", d.manufacturer)
            .putString("model", d.model)
            .putString("device", d.device)
            .putString("product", d.product)
            .putString("hardware", d.hardware)
            .putString("board", d.board)
            .putString("bootloader", d.bootloader)
            .putString("build_id", d.buildId)
            .putString("incremental", d.incremental)
            .putString("display", d.display)
            .putString("release", d.release)
            .putInt("sdk_int", d.sdkInt)
            .putString("security_patch", d.securityPatch)
            .putString("host", d.host)
            .putString("user", d.user)
            .putString("tags", d.tags)
            .putString("type", d.type)
            .putString("soc_manufacturer", d.socManufacturer)
            .putString("soc_model", d.socModel)
            .putString("sku", d.sku)
            .putString("odm_sku", d.odmSku)
            .apply()
        device = d
    }
}
