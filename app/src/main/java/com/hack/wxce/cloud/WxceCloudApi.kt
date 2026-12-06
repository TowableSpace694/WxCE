package com.hack.wxce.cloud

import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

@Immutable
data class CloudRelease(
    val id: Long = 0L,
    val versionName: String = "",
    val versionCode: Int = 0,
    val title: String = "",
    val changelog: String = "",
    val apkFilename: String = "",
    val downloadUrl: String = "",
    val fileSize: Long = 0L,
    val sha256: String = "",
    val forceUpdate: Boolean = false,
    val publishedAtSec: Long = 0L,
)

@Immutable
data class CloudAnnouncement(
    val id: Long,
    val title: String,
    val content: String,
    val level: String = "info",
    val pinned: Boolean = false,
    val createdAtSec: Long = 0L,
)

data class LaunchReportResult(
    val ok: Boolean,
    val hasUpdate: Boolean,
    val latestRelease: CloudRelease?,
    val latestAnnouncementId: Long,
    val pinnedAnnouncement: CloudAnnouncement?,
)

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val latest: CloudRelease?,
)

object WxceCloudApi {

    const val BASE_URL = "https://wxce.anyzero.cn"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MAX_REDIRECTS = 5

    fun reportLaunch(
        deviceId: String,
        appVersion: String,
        versionCode: Int,
        brand: String,
        model: String,
        androidSdk: Int,
        isWatch: Boolean,
    ): LaunchReportResult {
        val payload = JSONObject().apply {
            put("device_id", deviceId)
            put("app_version", appVersion)
            put("version_code", versionCode)
            put("brand", brand)
            put("model", model)
            put("android_sdk", androidSdk)
            put("is_watch", isWatch)
        }.toString()
        val resp = postJson("$BASE_URL/api/v1/telemetry/launch", payload)
        return LaunchReportResult(
            ok = resp.optBoolean("ok", false),
            hasUpdate = resp.optBoolean("has_update", false),
            latestRelease = parseRelease(resp.optJSONObject("latest_release")),
            latestAnnouncementId = resp.optLong("latest_announcement_id", 0L),
            pinnedAnnouncement = parseAnnouncement(resp.optJSONObject("pinned_announcement")),
        )
    }

    fun fetchLatestUpdate(currentVersionCode: Int): UpdateCheckResult {
        val resp = getJson("$BASE_URL/api/v1/update/latest?version_code=$currentVersionCode")
        val latest = parseRelease(resp.optJSONObject("latest"))
        val hasUpdate = resp.optBoolean(
            "has_update",
            latest != null && latest.versionCode > currentVersionCode,
        )
        return UpdateCheckResult(hasUpdate = hasUpdate, latest = latest)
    }

    fun fetchAnnouncements(limit: Int = 30): List<CloudAnnouncement> {
        val resp = getJson("$BASE_URL/api/v1/announcements?limit=$limit")
        val arr = resp.optJSONArray("items") ?: return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                parseAnnouncement(arr.optJSONObject(i))?.let { add(it) }
            }
        }
    }

    fun downloadApk(
        urlStr: String,
        destFile: File,
        expectedSha256: String,
        expectedSize: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        destFile.parentFile?.mkdirs()
        val tmpFile = File(destFile.parentFile, "${destFile.name}.part")
        if (tmpFile.exists()) tmpFile.delete()

        val conn = openDownloadConnection(urlStr)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("下载失败 (HTTP $code)")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastNotifyMs = 0L

            BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs >= 120L || (total > 0 && downloaded >= total)) {
                            lastNotifyMs = now
                            onProgress(downloaded, total)
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                throw IllegalStateException("下载文件为空")
            }
            if (expectedSize > 0L && downloaded != expectedSize) {
                throw IllegalStateException("安装包大小不匹配（期望 $expectedSize，实际 $downloaded）")
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha256.isNotBlank() && !actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
                throw IllegalStateException("安装包校验失败，请重试下载")
            }
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(downloaded, if (total > 0) total else downloaded)
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        } finally {
            conn.disconnect()
        }
    }

    private fun openDownloadConnection(urlStr: String): HttpURLConnection {
        var currentUrl = URL(urlStr)
        if (currentUrl.protocol !in setOf("http", "https")) {
            throw IllegalStateException("不支持的下载协议: ${currentUrl.protocol}")
        }
        for (hop in 0..MAX_REDIRECTS) {
            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = false
            }
            val code = try {
                conn.responseCode
            } catch (t: Throwable) {
                conn.disconnect()
                throw t
            }
            if (code == 301 || code == 302 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")?.trim().orEmpty()
                conn.disconnect()
                if (location.isBlank()) {
                    throw IllegalStateException("下载重定向缺少 Location (HTTP $code)")
                }
                if (hop >= MAX_REDIRECTS) {
                    throw IllegalStateException("下载重定向次数过多 (>$MAX_REDIRECTS)")
                }
                val nextUrl = URL(currentUrl, location)
                if (nextUrl.protocol !in setOf("http", "https")) {
                    throw IllegalStateException("不支持的重定向协议: ${nextUrl.protocol}")
                }
                currentUrl = nextUrl
                continue
            }
            return conn
        }
        throw IllegalStateException("下载重定向次数过多 (>$MAX_REDIRECTS)")
    }

    private fun getJson(urlStr: String): JSONObject {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("服务端错误 ($code)")
            }
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(urlStr: String, jsonBody: String): JSONObject {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setFixedLengthStreamingMode(bytes.size)
        }
        return try {
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IllegalStateException("服务端错误 ($code)")
            }
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseRelease(o: JSONObject?): CloudRelease? {
        if (o == null) return null
        val vn = o.optString("version_name", "")
        val vc = o.optInt("version_code", 0)
        if (vn.isBlank() || vc <= 0) return null
        return CloudRelease(
            id = o.optLong("id", 0L),
            versionName = vn,
            versionCode = vc,
            title = o.optString("title", "WXCE $vn"),
            changelog = o.optString("changelog", ""),
            apkFilename = o.optString("apk_filename", ""),
            downloadUrl = o.optString("download_url", ""),
            fileSize = o.optLong("file_size", 0L),
            sha256 = o.optString("sha256", ""),
            forceUpdate = o.optBoolean("force_update", false),
            publishedAtSec = o.optLong("published_at", 0L),
        )
    }

    private fun parseAnnouncement(o: JSONObject?): CloudAnnouncement? {
        if (o == null) return null
        val id = o.optLong("id", 0L)
        val title = o.optString("title", "")
        if (id <= 0L || title.isBlank()) return null
        return CloudAnnouncement(
            id = id,
            title = title,
            content = o.optString("content", ""),
            level = o.optString("level", "info"),
            pinned = o.optBoolean("pinned", false),
            createdAtSec = o.optLong("created_at", 0L),
        )
    }
}
