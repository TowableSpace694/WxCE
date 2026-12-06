package com.hack.wxce.spoof

import android.content.Context
import android.provider.Settings
import android.util.Log

object IlinkStore {

    private const val TAG = "IlinkStore"
    private const val SP = "wxce_ilink"
    private const val KEY_PRODUCT_ID = "product_id"
    private const val KEY_DEVICE_SN = "device_sn"
    private const val KEY_SIGNATURE = "device_signature"
    private const val KEY_VERSION = "key_version"
    private const val KEY_OVERRIDE_ENV = "override_env"

    enum class Source(val label: String) {
        SYSTEM_ENV("系统环境"),
        MANUAL("手动保存"),
        NONE("未配置"),
    }

    data class Credential(
        val productId: Int,
        val deviceSn: String,
        val signature: String,
        val keyVersion: Int,
    ) {
        fun isComplete(): Boolean =
            productId > 0 && keyVersion > 0 && deviceSn.isNotBlank() && signature.isNotBlank()

        fun maskedSignature(): String {
            val sig = signature.trim()
            return if (sig.length <= 8) "****" else "${sig.take(4)}...${sig.takeLast(4)}"
        }
    }

    @Volatile
    var credential: Credential? = null
        private set

    @Volatile
    var source: Source = Source.NONE
        private set

    fun load(ctx: Context): Credential? {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val overrideEnv = sp.getBoolean(KEY_OVERRIDE_ENV, false)
        val saved = loadSaved(ctx)
        val env = detectFromEnvironment(ctx)

        val (picked, pickedSource) = when {
            overrideEnv && saved != null -> saved to Source.MANUAL
            env != null -> env to Source.SYSTEM_ENV
            saved != null -> saved to Source.MANUAL
            else -> null to Source.NONE
        }

        credential = picked
        source = pickedSource
        Log.i(
            TAG,
            "credential loaded: source=${pickedSource.name} productId=${picked?.productId} " +
                "sn=${picked?.deviceSn?.take(8)} sigLen=${picked?.signature?.length ?: 0}",
        )
        return picked
    }

    fun detectFromEnvironment(ctx: Context): Credential? = runCatching {
        val resolver = ctx.contentResolver ?: return@runCatching null
        val sn = Settings.Global.getString(resolver, "ilink_device_id").orEmpty().trim()
        val sig = Settings.Global.getString(resolver, "ilink_device_signature").orEmpty().trim()
        val pid = Settings.Global.getInt(resolver, "ilink_product_id", 0)
        val kv = Settings.Global.getInt(resolver, "ilink_key_version", 0)
        Credential(pid, sn, sig, kv).takeIf { it.isComplete() }
    }.getOrNull()

    fun loadSaved(ctx: Context): Credential? {
        val sp = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
        return Credential(
            productId = sp.getInt(KEY_PRODUCT_ID, 0),
            deviceSn = sp.getString(KEY_DEVICE_SN, "").orEmpty().trim(),
            signature = sp.getString(KEY_SIGNATURE, "").orEmpty().trim(),
            keyVersion = sp.getInt(KEY_VERSION, 0),
        ).takeIf { it.isComplete() }
    }

    fun save(ctx: Context, c: Credential, overrideEnv: Boolean = false) {
        val normalized = c.copy(
            deviceSn = c.deviceSn.trim(),
            signature = c.signature.trim(),
        )
        require(normalized.isComplete()) { "iLink 证书字段不完整" }
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
            .putInt(KEY_PRODUCT_ID, normalized.productId)
            .putString(KEY_DEVICE_SN, normalized.deviceSn)
            .putString(KEY_SIGNATURE, normalized.signature)
            .putInt(KEY_VERSION, normalized.keyVersion)
            .putBoolean(KEY_OVERRIDE_ENV, overrideEnv)
            .commit()
        credential = normalized
        source = Source.MANUAL
        Log.i(TAG, "saved manual credential: productId=${normalized.productId} overrideEnv=$overrideEnv")
    }

    fun clearSaved(ctx: Context): Credential? {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().clear().commit()
        return load(ctx)
    }

    private val JSON_PAIR_REGEX = Regex(""""([A-Za-z0-9_]+)"\s*:\s*(?:"([^"]*)"|(\d+))""")

    fun parseText(raw: String): Credential? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val kvMap = LinkedHashMap<String, String>()

        for (m in JSON_PAIR_REGEX.findAll(trimmed)) {
            val k = m.groupValues[1].trim().lowercase()
            val v = (m.groupValues[2].ifEmpty { m.groupValues[3] })
                .replace("\\/", "/")
                .trim()
            if (k.isNotEmpty() && v.isNotEmpty()) {
                kvMap[k] = v
            }
        }

        if (extractCredential(kvMap) == null) {
            for (line in trimmed.lineSequence()) {
                val cleanLine = line.trim()
                if (cleanLine.isEmpty() || cleanLine.startsWith("#") || cleanLine == "{" || cleanLine == "}") {
                    continue
                }
                val eqIdx = cleanLine.indexOf('=')
                val colonIdx = cleanLine.indexOf(':')
                val sepIdx = when {
                    eqIdx >= 0 && colonIdx >= 0 -> minOf(eqIdx, colonIdx)
                    eqIdx >= 0 -> eqIdx
                    else -> colonIdx
                }
                if (sepIdx <= 0) continue

                val k = cleanLine.substring(0, sepIdx)
                    .trim()
                    .trim('"', '\'')
                    .lowercase()
                var v = cleanLine.substring(sepIdx + 1).trim()
                if (v.endsWith(",")) v = v.dropLast(1).trim()
                if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith('\'') && v.endsWith('\''))) {
                    if (v.length >= 2) v = v.substring(1, v.length - 1).trim()
                }
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    kvMap[k] = v
                }
            }
        }

        return extractCredential(kvMap)
    }

    private fun extractCredential(map: Map<String, String>): Credential? {
        val pid = firstValue(map, "ilink_product_id", "product_id", "productid", "pid")
            ?.toIntOrNull() ?: 0
        val kv = firstValue(
            map,
            "ilink_key_version",
            "public_key_version",
            "key_version",
            "keyversion",
            "publickeyversion",
            "kv",
        )?.toIntOrNull() ?: 0
        val sn = firstValue(map, "ilink_device_id", "device_sn", "devicesn", "device_id", "deviceid", "sn")
            .orEmpty().trim()
        val sig = firstValue(
            map,
            "ilink_device_signature",
            "device_signature",
            "devicesignature",
            "signature",
            "sig",
        ).orEmpty().trim()
        return Credential(pid, sn, sig, kv).takeIf { it.isComplete() }
    }

    private fun firstValue(map: Map<String, String>, vararg keys: String): String? {
        for (k in keys) {
            val v = map[k]
            if (!v.isNullOrBlank()) return v
        }
        return null
    }
}
